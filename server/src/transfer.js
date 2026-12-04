// Überträgt G-Code-Dateien an den Drucker – genau wie Elegoos Weboberfläche:
// POST http://<drucker>:80/uploadFile/upload, Teile zu 1 MB, Felder
// TotalSize, Uuid (gleich für alle Teile), Offset (Byte-Position), Check "1", S-File-MD5 (ganze Datei), File.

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

/** Erfolgsantwort der Weboberfläche: code "000000" bzw. success true. */
export function uploadAccepted(body) {
  if (!body || typeof body !== "object") return false;
  if (body.success === false) return false;
  return body.code === "000000" || body.success === true;
}

/** Baut die Formularfelder eines Teils (eigene Funktion, damit sie testbar ist). */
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
 * Immer nur eine Übertragung gleichzeitig. Event "change" mit dem aktuellen Stand.
 * Stand: { id, name, source, phase: receiving|sending|done|error, sentBytes, totalBytes, error, startedAt, finishedAt }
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

  /** Reserviert die Übertragung, bevor Daten fließen. */
  begin(name, source, totalBytes = null) {
    if (this.busy) throw new ControlError(409, `Es läuft schon eine Übertragung (${this.current.name})`);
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

  fail(error) {
    if (!this.current) return;
    Object.assign(this.current, { phase: "error", error: error.message, finishedAt: Date.now() });
    this.#emit(true);
  }

  /**
   * Schickt eine Datei vom PC an den Drucker. Löst auf, wenn der Drucker alle Teile bestätigt hat.
   * deleteAfter: Zwischendatei danach löschen (Uploads vom Handy).
   */
  async send(path, { deleteAfter = false } = {}) {
    const job = this.current;
    try {
      const ip = this.getPrinterIp();
      if (!ip) throw new Error("Drucker-Adresse unbekannt");
      const totalSize = (await stat(path)).size;
      const md5 = await md5OfFile(path);
      const uuid = randomUUID().replaceAll("-", "");
      Object.assign(job, { phase: "sending", totalBytes: totalSize, sentBytes: 0 });
      this.#emit(true);
      console.log(`[upload] ${job.name} → Drucker (${totalSize} Bytes, MD5 ${md5})`);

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
          try { body = JSON.parse(text); } catch { /* bleibt null */ }
          if (!res.ok || !uploadAccepted(body)) {
            throw new Error(`Drucker hat Teil bei Byte ${offset} abgelehnt: ${text.slice(0, 200)}`);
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
      console.log(`[upload] ${job.name} fertig`);
      return job;
    } catch (err) {
      console.warn(`[upload] ${job.name} fehlgeschlagen:`, err.message);
      this.fail(err);
      throw err;
    } finally {
      if (deleteAfter) await unlink(path).catch(() => {});
    }
  }

  /** Fortschritt höchstens 2× pro Sekunde melden. */
  #emit(force) {
    const now = Date.now();
    if (!force && now - this.lastEmit < 500) return;
    this.lastEmit = now;
    this.emit("change", { ...this.current });
  }
}
