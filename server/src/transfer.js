// Transfers G-code files to the printer – exactly like Elegoo's web interface:
// POST http://<printer>:80/uploadFile/upload, 1 MB chunks, fields
// TotalSize, Uuid (same for all chunks), Offset (byte position), Check "1", S-File-MD5 (whole file), File.

import { EventEmitter } from "node:events";
import { createHash, randomUUID } from "node:crypto";
import { createReadStream } from "node:fs";
import { open, stat, unlink } from "node:fs/promises";
import { ControlError } from "./controls.js";

export const CHUNK_BYTES = 1024 * 1024;
const CHUNK_TIMEOUT_MS = 60_000;

export async function md5OfFile(path) {
  const hash = createHash("md5");
  for await (const chunk of createReadStream(path)) hash.update(chunk);
  return hash.digest("hex");
}

/** Success reply of the web interface: code "000000" or success true. */
export function uploadAccepted(body) {
  if (!body || typeof body !== "object") return false;
  if (body.success === false) return false;
  return body.code === "000000" || body.success === true;
}

/** Builds the form fields of one chunk (separate function so it can be tested). */
export function chunkForm({ name, totalSize, uuid, offset, md5, bytes }) {
  const form = new FormData();
  form.append("TotalSize", String(totalSize));
  form.append("Uuid", uuid);
  form.append("Offset", String(offset));
  form.append("Check", "1");
  form.append("S-File-MD5", md5);
  form.append("File", new Blob([bytes], { type: "application/octet-stream" }), name);
  return form;
}

/**
 * Only one transfer at a time. Emits "change" with the current state.
 * State: { id, name, source, phase: receiving|sending|done|error, sentBytes, totalBytes, error, startedAt, finishedAt }
 */
export class TransferManager extends EventEmitter {
  constructor(getPrinterIp, { fetchImpl = fetch, chunkBytes = CHUNK_BYTES } = {}) {
    super();
    this.getPrinterIp = getPrinterIp;
    this.fetch = fetchImpl;
    this.chunkBytes = chunkBytes;
    this.current = null;
    this.lastEmit = 0;
  }

  get busy() {
    return this.current?.phase === "receiving" || this.current?.phase === "sending";
  }

  /** Reserves the transfer before any data flows. */
  begin(name, source, totalBytes = null) {
    if (this.busy) throw new ControlError(409, `A transfer is already running (${this.current.name})`);
    this.current = {
      id: randomUUID(),
      name,
      source,
      phase: source === "phone" ? "receiving" : "sending",
      sentBytes: 0,
      totalBytes,
      error: null,
      startedAt: Date.now(),
      finishedAt: null,
    };
    this.#emit(true);
    return this.current;
  }

  /** Drops the current transfer without an error (e.g. an upload held for confirmation). */
  cancel() {
    if (!this.current) return;
    this.current = null;
    this.#emit(true);
  }

  fail(error) {
    if (!this.current) return;
    Object.assign(this.current, { phase: "error", error: error.message, finishedAt: Date.now() });
    this.#emit(true);
  }

  /**
   * Sends a file from the PC to the printer. Resolves once the printer has confirmed every chunk.
   * deleteAfter: delete the temporary file afterwards (uploads from the phone).
   */
  async send(path, { deleteAfter = false } = {}) {
    const job = this.current;
    try {
      const ip = this.getPrinterIp();
      if (!ip) throw new Error("Printer address unknown");
      const totalSize = (await stat(path)).size;
      const md5 = await md5OfFile(path);
      const uuid = randomUUID().replaceAll("-", "");
      Object.assign(job, { phase: "sending", totalBytes: totalSize, sentBytes: 0 });
      this.#emit(true);
      console.log(`[upload] ${job.name} → printer (${totalSize} bytes, MD5 ${md5})`);

      const handle = await open(path, "r");
      try {
        let offset = 0;
        do {
          const length = Math.min(this.chunkBytes, totalSize - offset);
          const bytes = Buffer.alloc(length);
          await handle.read(bytes, 0, length, offset);
          const res = await this.fetch(`http://${ip}:80/uploadFile/upload`, {
            method: "POST",
            body: chunkForm({ name: job.name, totalSize, uuid, offset, md5, bytes }),
            signal: AbortSignal.timeout(CHUNK_TIMEOUT_MS),
          });
          const text = await res.text();
          let body = null;
          try { body = JSON.parse(text); } catch { /* stays null */ }
          if (!res.ok || !uploadAccepted(body)) {
            throw new Error(`Printer rejected the chunk at byte ${offset}: ${text.slice(0, 200)}`);
          }
          offset += length;
          job.sentBytes = offset;
          this.#emit(offset >= totalSize);
        } while (offset < totalSize);
      } finally {
        await handle.close();
      }
      Object.assign(job, { phase: "done", finishedAt: Date.now() });
      this.#emit(true);
      console.log(`[upload] ${job.name} done`);
      return job;
    } catch (err) {
      console.warn(`[upload] ${job.name} failed:`, err.message);
      this.fail(err);
      throw err;
    } finally {
      if (deleteAfter) await unlink(path).catch(() => {});
    }
  }

  /** Report progress at most twice per second. */
  #emit(force) {
    const now = Date.now();
    if (!force && now - this.lastEmit < 500) return;
    this.lastEmit = now;
    this.emit("change", { ...this.current });
  }
}
