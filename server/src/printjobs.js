// File details, Canvas trays and print start. The commands are built exactly like in Elegoo's
// own web interface on the printer (http://<printer>/), so the firmware is sure to understand them.

import { ControlError } from "./controls.js";

export const CMD_FILE_DETAIL = 260;
export const CMD_CANVAS = 324;
export const CMD_START_PRINT = 128;

/** States in which the printer has nothing to do (CurrentStatus 0). */
export const IDLE_STATES = ["idle", "complete", "stopped"];

export const PLATE_TYPES = { textured: 0, smooth: 1 };

/** The web interface rejects more colors when a Canvas is connected. */
const MAX_COLORS = 32;

export function isIdle(status) {
  return IDLE_STATES.includes(status?.state);
}

/** File name on the printer: a plain name only, no paths. */
export function checkGcodeName(name) {
  if (
    typeof name !== "string" ||
    name.length === 0 ||
    name.length > 200 ||
    !/\.gcode$/i.test(name) ||
    /[\\/\x00-\x1f]/.test(name) ||
    name.startsWith(".")
  ) {
    throw new ControlError(400, "Invalid file name (allowed: plain .gcode names)");
  }
  return name;
}

export const printerPath = (name) => `/local/${name}`;

/** Estimated print time: depending on the source, the firmware reports seconds or milliseconds. */
function toSeconds(value) {
  const n = Number(value);
  if (!Number.isFinite(n) || n <= 0) return null;
  // More than 7 days in seconds is unrealistic – then it is milliseconds.
  return Math.round(n > 604_800 ? n / 1000 : n);
}

/** Reply to Cmd 260 → details for the app and print start. */
export function parseFileDetail(name, data) {
  if (data?.Ack !== undefined && data.Ack !== 0) {
    throw new ControlError(404, `File not readable (Ack ${data.Ack})`);
  }
  const info = data?.FileInfo ?? {};
  const mapping = Array.isArray(info.ColorMapping) ? info.ColorMapping : [];
  return {
    name,
    thumbnail: typeof info.Thumbnail === "string" && info.Thumbnail ? info.Thumbnail : null,
    estTimeSec: toSeconds(info.EstTime),
    estWeightG: Number.isFinite(Number(info.EstWeight)) ? Number(info.EstWeight) : null,
    totalLayers: info.TotalLayers ?? null,
    colorCount: info.ColorNum ?? mapping.length,
    colors: mapping.map((c, index) => ({
      index,
      color: c?.color ?? c?.Color ?? c?.filament_color ?? null,
      type: c?.type ?? c?.filament_type ?? c?.material ?? null,
      // Tray the slicer assigned this color to ("00" = A1); the best default for the mapping.
      trayId: Number.isFinite(Number.parseInt(c?.tray_id, 10)) ? Number.parseInt(c.tray_id, 10) : null,
    })),
  };
}

/** Reply to Cmd 324 → trays of the first Canvas unit (as in the web interface). */
export function parseCanvas(data) {
  if (data?.Ack !== undefined && data.Ack !== 0) {
    throw new ControlError(502, `Canvas query rejected (Ack ${data.Ack})`);
  }
  const unit = Array.isArray(data?.canvas_list) ? data.canvas_list[0] : null;
  const trays = (unit?.tray_list ?? []).map((t) => {
    const brand = String(t.brand ?? "").replace(/^[—–-]+$/, "");
    return {
      trayId: t.tray_id,
      label: `A${Number(t.tray_id) + 1}`,
      color: t.filament_color ?? null,
      type: t.filament_type ?? null,
      name: t.filament_name || null,
      brand: brand || null,
      // The web interface only lets you pick trays with status ≠ 0.
      loaded: Boolean(t.status),
      status: t.status ?? null,
    };
  });
  return {
    connected: Boolean(unit?.connected ?? trays.length > 0),
    activeTrayId: data?.active_tray_id ?? null,
    trays,
  };
}

/**
 * Validates a start request and builds Cmd 128 like the web interface:
 * { Filename, StartLayer: 0, Calibration_switch, PrintPlatformType, Tlp_Switch, slot_map }
 *
 * body: { name, confirm: "start", bedLeveling, plate: "textured"|"smooth", timelapse, slots: [trayId per color] }
 */
export function buildStartPrint(body, { status, files, detail, canvas }) {
  if (!status?.state) throw new ControlError(503, "No status from the printer – cannot start");
  if (!isIdle(status)) throw new ControlError(409, "The printer is busy – prints can only be started while idle");
  if (body?.confirm !== "start") throw new ControlError(400, 'Starting must be confirmed with {"confirm":"start"}');

  const name = checkGcodeName(body?.name);
  if (!files.some((f) => f.name === name && !f.isFolder)) {
    throw new ControlError(404, "The file is not on the printer");
  }

  for (const key of ["bedLeveling", "timelapse"]) {
    if (body[key] !== undefined && typeof body[key] !== "boolean") {
      throw new ControlError(400, `"${key}" must be true or false`);
    }
  }
  const plate = body.plate ?? "textured";
  if (!(plate in PLATE_TYPES)) throw new ControlError(400, 'Plate must be "textured" or "smooth"');

  let slotMap = [];
  if (status.canvasConnected) {
    if (!detail) throw new ControlError(409, "File details missing – please try again");
    if (!canvas) throw new ControlError(409, "Canvas trays unknown – please try again");
    const colorCount = detail.colors.length;
    if (colorCount > MAX_COLORS) throw new ControlError(400, `More than ${MAX_COLORS} colors are not supported`);
    const slots = body.slots;
    if (!Array.isArray(slots) || slots.length !== colorCount) {
      throw new ControlError(400, `Each of the ${colorCount} colors must be assigned a Canvas tray`);
    }
    slotMap = slots.map((trayId, t) => {
      const tray = canvas.trays.find((x) => x.trayId === trayId);
      if (!Number.isInteger(trayId) || !tray) throw new ControlError(400, `Color ${t + 1}: unknown tray`);
      if (!tray.loaded) throw new ControlError(409, `Color ${t + 1}: tray ${tray.label} is empty`);
      return { t, canvas_id: 0, tray_id: trayId };
    });
  } else if (Array.isArray(body.slots) && body.slots.length > 0) {
    throw new ControlError(409, "Canvas is not connected – trays cannot be assigned");
  }

  return {
    cmd: CMD_START_PRINT,
    data: {
      Filename: printerPath(name),
      StartLayer: 0,
      Calibration_switch: body.bedLeveling ? 1 : 0,
      PrintPlatformType: PLATE_TYPES[plate],
      Tlp_Switch: body.timelapse ? 1 : 0,
      slot_map: slotMap,
    },
  };
}
