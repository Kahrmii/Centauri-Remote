// G-code files from a folder on the PC (e.g. the slicer's export folder).

import { open, readdir, stat, mkdir } from "node:fs/promises";
import { join } from "node:path";
import { ControlError } from "./controls.js";
import { checkGcodeName } from "./printjobs.js";

const HEAD_BYTES = 2 * 1024 * 1024;
const TAIL_BYTES = 256 * 1024; // Orca/Elegoo write their config block (printer_model …) at the end

export async function ensureFolder(folder) {
  await mkdir(folder, { recursive: true });
}

/** Only files directly in the folder, only .gcode, newest first. */
export async function listGcode(folder) {
  let entries;
  try {
    entries = await readdir(folder, { withFileTypes: true });
  } catch {
    return [];
  }
  const files = [];
  for (const e of entries) {
    if (!e.isFile() || !/\.gcode$/i.test(e.name)) continue;
    try {
      checkGcodeName(e.name);
    } catch {
      continue;
    }
    const s = await stat(join(folder, e.name));
    files.push({ name: e.name, sizeBytes: s.size, modifiedAt: Math.floor(s.mtimeMs / 1000) });
  }
  return files.sort((a, b) => b.modifiedAt - a.modifiedAt);
}

/** Path of a file in the folder – only plain names that actually exist there. */
export async function resolveGcode(folder, name) {
  checkGcodeName(name);
  const path = join(folder, name);
  try {
    const s = await stat(path);
    if (!s.isFile()) throw new Error();
  } catch {
    throw new ControlError(404, "File not found in the PC folder");
  }
  return path;
}

async function readRange(path, start, length) {
  const handle = await open(path, "r");
  try {
    const buf = Buffer.alloc(length);
    const { bytesRead } = await handle.read(buf, 0, length, start);
    return buf.subarray(0, bytesRead).toString("latin1");
  } finally {
    await handle.close();
  }
}

/**
 * Reads thumbnails from the G-code header (Orca/Elegoo slicer:
 * "; thumbnail begin 300x300 1234" … base64 … "; thumbnail end", also thumbnail_PNG/JPG).
 * Returns the largest image.
 */
export function extractThumbnail(text) {
  const re = /^;\s*thumbnail(?:_(PNG|JPG|QOI))?\s+begin\s+(\d+)x(\d+)[^\n]*\n([\s\S]*?)^;\s*thumbnail(?:_\w+)?\s+end/gim;
  let best = null;
  for (const m of text.matchAll(re)) {
    const kind = (m[1] ?? "PNG").toUpperCase();
    if (kind === "QOI") continue;
    const pixels = Number(m[2]) * Number(m[3]);
    if (best && pixels <= best.pixels) continue;
    const base64 = m[4].replace(/^;\s?/gm, "").replace(/\s+/g, "");
    best = { pixels, type: kind === "JPG" ? "image/jpeg" : "image/png", data: Buffer.from(base64, "base64") };
  }
  return best ? { type: best.type, data: best.data } : null;
}

/** Colors and estimated time from the slicer comments. */
export function extractMeta(text) {
  const colours = text.match(/^;\s*filament_colou?r\s*=\s*(.+)$/im)?.[1];
  const types = text.match(/^;\s*filament_type\s*=\s*(.+)$/im)?.[1];
  const time = text.match(/^;\s*estimated printing time[^=]*=\s*(.+)$/im)?.[1];
  const colors = colours ? colours.trim().split(/[;,]/).map((c) => c.trim()).filter(Boolean) : [];
  const typeList = types ? types.trim().split(/[;,]/).map((t) => t.trim()) : [];
  return {
    colors: colors.map((color, i) => ({ color, type: typeList[i] ?? null })),
    estTimeSec: time ? parseDuration(time) : null,
    slicedFor: extractPrinterModel(text),
  };
}

/**
 * Printer the file was sliced for, from the slicer comments:
 * Orca/Elegoo/Bambu/Prusa "; printer_model = …", Cura ";TARGET_MACHINE.NAME:…",
 * otherwise the printer profile name ("; printer_settings_id = Elegoo Centauri Carbon 0.4 nozzle").
 */
export function extractPrinterModel(text) {
  const clean = (v) => v?.trim().replace(/^"(.*)"$/, "$1").trim() || null;
  return (
    clean(text.match(/^;\s*printer_model\s*=\s*(.+)$/im)?.[1]) ??
    clean(text.match(/^;\s*TARGET_MACHINE\.NAME\s*:\s*(.+)$/im)?.[1]) ??
    clean(text.match(/^;\s*printer_settings_id\s*=\s*(.+)$/im)?.[1])
  );
}

const normalizeModel = (name) =>
  String(name)
    .toLowerCase()
    .replace(/\s+\d+(\.\d+)?\s*(mm)?\s*nozzle.*$/, "")
    .replace(/^elegoo\s+/, "")
    .replace(/[^a-z0-9]+/g, " ")
    .trim();

/**
 * Does the file fit the printer? true / false, null if the file names no printer.
 * Exact model match: "Centauri Carbon 2" or "Centauri" are different printers than "Centauri Carbon".
 */
export function fitsPrinter(slicedFor, printerModel) {
  if (!slicedFor || !printerModel) return null;
  return normalizeModel(slicedFor) === normalizeModel(printerModel);
}

/** "1d 2h 3m 4s" → seconds */
export function parseDuration(text) {
  let total = 0;
  let found = false;
  for (const [, n, unit] of text.matchAll(/(\d+)\s*([dhms])/g)) {
    found = true;
    total += Number(n) * { d: 86400, h: 3600, m: 60, s: 1 }[unit];
  }
  return found ? total : null;
}

export async function readGcodeInfo(path) {
  const size = (await stat(path)).size;
  const head = await readRange(path, 0, Math.min(HEAD_BYTES, size));
  const tail = size > HEAD_BYTES ? await readRange(path, Math.max(size - TAIL_BYTES, HEAD_BYTES), TAIL_BYTES) : "";
  const meta = extractMeta(`${head}\n${tail}`);
  return { ...meta, thumbnail: extractThumbnail(head) };
}
