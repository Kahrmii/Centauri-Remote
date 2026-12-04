import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, writeFile, rm, mkdir } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { extractMeta, extractThumbnail, listGcode, parseDuration, readGcodeInfo, resolveGcode } from "../src/pcfolder.js";

const PNG_SMALL = Buffer.from([0x89, 0x50, 0x4e, 0x47, 1, 2, 3]);
const PNG_BIG = Buffer.from([0x89, 0x50, 0x4e, 0x47, 9, 9, 9, 9, 9, 9]);

function thumbBlock(w, h, data, tag = "thumbnail") {
  const b64 = data.toString("base64");
  return `; ${tag} begin ${w}x${h} ${b64.length}\n; ${b64.slice(0, 8)}\n; ${b64.slice(8)}\n; ${tag} end\n`;
}

const SAMPLE =
  "; HEADER_BLOCK_START\n; THUMBNAIL_BLOCK_START\n" +
  thumbBlock(48, 48, PNG_SMALL) +
  thumbBlock(300, 300, PNG_BIG, "thumbnail_PNG") +
  "; THUMBNAIL_BLOCK_END\nG28\nG1 X10\n" +
  "; estimated printing time (normal mode) = 1h 2m 3s\n" +
  "; filament_colour = #FF0000;#00FF00\n; filament_type = PLA;PETG\n";

test("Größtes Vorschaubild wird gewählt", () => {
  const t = extractThumbnail(SAMPLE);
  assert.equal(t.type, "image/png");
  assert.deepEqual(t.data, PNG_BIG);
  assert.equal(extractThumbnail("G28\n"), null);
});

test("Farben und Zeit aus den Slicer-Kommentaren", () => {
  const m = extractMeta(SAMPLE);
  assert.deepEqual(m.colors, [{ color: "#FF0000", type: "PLA" }, { color: "#00FF00", type: "PETG" }]);
  assert.equal(m.estTimeSec, 3723);
  assert.equal(parseDuration("1d 0h 5m"), 86700);
  assert.equal(parseDuration("unbekannt"), null);
});

test("Ordnerliste: nur .gcode direkt im Ordner, keine Pfade nach außen", async () => {
  const dir = await mkdtemp(join(tmpdir(), "centauri-pc-"));
  await writeFile(join(dir, "teil.gcode"), SAMPLE);
  await writeFile(join(dir, "modell.3mf"), "x");
  await mkdir(join(dir, "unter.gcode"));
  const files = await listGcode(dir);
  assert.deepEqual(files.map((f) => f.name), ["teil.gcode"]);

  const path = await resolveGcode(dir, "teil.gcode");
  const info = await readGcodeInfo(path);
  assert.equal(info.colors.length, 2);
  assert.deepEqual(info.thumbnail.data, PNG_BIG);

  await assert.rejects(() => resolveGcode(dir, "../teil.gcode"), (e) => e.status === 400);
  await assert.rejects(() => resolveGcode(dir, "fehlt.gcode"), (e) => e.status === 404);
  await assert.rejects(() => resolveGcode(dir, "unter.gcode"), (e) => e.status === 404);
  assert.deepEqual(await listGcode(join(dir, "gibtsnicht")), []);
  await rm(dir, { recursive: true });
});
