import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { mkdtemp, writeFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { TransferManager, uploadAccepted } from "../src/transfer.js";

async function tempFile(bytes) {
  const dir = await mkdtemp(join(tmpdir(), "centauri-"));
  const path = join(dir, "part.gcode");
  await writeFile(path, bytes);
  return { dir, path };
}

function fakePrinter(reply = { code: "000000", success: true }) {
  const calls = [];
  const fetchImpl = async (url, { body }) => {
    const fields = Object.fromEntries([...body.entries()].filter(([k]) => k !== "File"));
    const file = body.get("File");
    calls.push({ url, fields, fileName: file.name, bytes: Buffer.from(await file.arrayBuffer()) });
    return new Response(JSON.stringify(typeof reply === "function" ? reply(calls.length) : reply), { status: 200 });
  };
  return { calls, fetchImpl };
}

test("Recognizes a success reply", () => {
  assert.ok(uploadAccepted({ code: "000000", success: true }));
  assert.ok(!uploadAccepted({ code: "111111", success: false }));
  assert.ok(!uploadAccepted(null));
});

test("File is sent in chunks with offset, the same Uuid and the MD5 of the whole file", async () => {
  const content = Buffer.from("G1 X0 Y0\n".repeat(30)); // 270 bytes
  const { dir, path } = await tempFile(content);
  const { calls, fetchImpl } = fakePrinter();
  const t = new TransferManager(() => "192.168.1.50", { fetchImpl, chunkBytes: 100 });
  const events = [];
  t.on("change", (s) => events.push(s.phase));

  t.begin("part.gcode", "pc");
  const job = await t.send(path);

  assert.equal(job.phase, "done");
  assert.equal(job.sentBytes, 270);
  assert.equal(calls.length, 3);
  const md5 = createHash("md5").update(content).digest("hex");
  assert.deepEqual(calls.map((c) => c.fields.Offset), ["0", "100", "200"]);
  for (const c of calls) {
    assert.equal(c.url, "http://192.168.1.50:80/uploadFile/upload");
    assert.equal(c.fields["S-File-MD5"], md5);
    assert.equal(c.fields.TotalSize, "270");
    assert.equal(c.fields.Check, "1");
    assert.equal(c.fields.Uuid, calls[0].fields.Uuid);
    assert.equal(c.fileName, "part.gcode");
  }
  assert.deepEqual(Buffer.concat(calls.map((c) => c.bytes)), content);
  assert.equal(events.at(-1), "done");
  await rm(dir, { recursive: true });
});

test("A rejection by the printer aborts and reports the error", async () => {
  const { dir, path } = await tempFile(Buffer.alloc(250, 1));
  const { calls, fetchImpl } = fakePrinter((n) => (n === 2 ? { code: "111111", success: false } : { code: "000000", success: true }));
  const t = new TransferManager(() => "192.168.1.50", { fetchImpl, chunkBytes: 100 });
  t.begin("part.gcode", "pc");
  await assert.rejects(() => t.send(path));
  assert.equal(calls.length, 2);
  assert.equal(t.current.phase, "error");
  assert.match(t.current.error, /byte 100/);
  assert.ok(!t.busy);
  await rm(dir, { recursive: true });
});

test("Only one transfer at a time", () => {
  const t = new TransferManager(() => "x");
  t.begin("a.gcode", "phone");
  assert.throws(() => t.begin("b.gcode", "pc"), (e) => e.status === 409);
});
