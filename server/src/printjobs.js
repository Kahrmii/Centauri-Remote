// Dateidetails, Canvas-Fächer und Druckstart. Die Befehle sind genau so aufgebaut wie in Elegoos
// eigener Weboberfläche auf dem Drucker (http://<drucker>/), damit die Firmware sie sicher versteht.

import { ControlError } from "./controls.js";

export const CMD_FILE_DETAIL = 260;
export const CMD_CANVAS = 324;
export const CMD_START_PRINT = 128;

/** Zustände, in denen der Drucker nichts zu tun hat (CurrentStatus 0). */
export const IDLE_STATES = ["idle", "complete", "stopped"];

export const PLATE_TYPES = { textured: 0, smooth: 1 };

/** Mehr Farben lehnt die Weboberfläche bei angeschlossenem Canvas ab. */
const MAX_COLORS = 32;

export function isIdle(status) {
  return IDLE_STATES.includes(status?.state);
}

/** Dateiname auf dem Drucker: nur ein einfacher Name, keine Pfade. */
export function checkGcodeName(name) {
  if (
    typeof name !== "string" ||
    name.length === 0 ||
    name.length > 200 ||
    !/\.gcode$/i.test(name) ||
    /[\\/\x00-\x1f]/.test(name) ||
    name.startsWith(".")
  ) {
    throw new ControlError(400, "Ungültiger Dateiname (erlaubt: einfache .gcode-Namen)");
  }
  return name;
}

export const printerPath = (name) => `/local/${name}`;

/** Geschätzte Druckzeit: die Firmware liefert je nach Stelle Sekunden oder Millisekunden. */
function toSeconds(value) {
  const n = Number(value);
  if (!Number.isFinite(n) || n <= 0) return null;
  // Über 7 Tage in Sekunden ist unrealistisch – dann sind es Millisekunden.
  return Math.round(n > 604_800 ? n / 1000 : n);
}

/** Antwort von Cmd 260 → Details für App und Druckstart. */
export function parseFileDetail(name, data) {
  if (data?.Ack !== undefined && data.Ack !== 0) {
    throw new ControlError(404, `Datei nicht lesbar (Ack ${data.Ack})`);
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
    })),
  };
}

/** Antwort von Cmd 324 → Fächer der ersten Canvas-Einheit (wie in der Weboberfläche). */
export function parseCanvas(data) {
  if (data?.Ack !== undefined && data.Ack !== 0) {
    throw new ControlError(502, `Canvas-Abfrage abgelehnt (Ack ${data.Ack})`);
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
      // Die Weboberfläche lässt nur Fächer mit status ≠ 0 auswählen.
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
 * Prüft eine Startanfrage und baut Cmd 128 wie die Weboberfläche:
 * { Filename, StartLayer: 0, Calibration_switch, PrintPlatformType, Tlp_Switch, slot_map }
 *
 * body: { name, confirm: "start", bedLeveling, plate: "textured"|"smooth", timelapse, slots: [trayId je Farbe] }
 */
export function buildStartPrint(body, { status, files, detail, canvas }) {
  if (!status?.state) throw new ControlError(503, "Kein Status vom Drucker – Start nicht möglich");
  if (!isIdle(status)) throw new ControlError(409, "Der Drucker ist beschäftigt – starten geht nur im Leerlauf");
  if (body?.confirm !== "start") throw new ControlError(400, 'Start muss mit {"confirm":"start"} bestätigt werden');

  const name = checkGcodeName(body?.name);
  if (!files.some((f) => f.name === name && !f.isFolder)) {
    throw new ControlError(404, "Die Datei liegt nicht auf dem Drucker");
  }

  for (const key of ["bedLeveling", "timelapse"]) {
    if (body[key] !== undefined && typeof body[key] !== "boolean") {
      throw new ControlError(400, `"${key}" muss true oder false sein`);
    }
  }
  const plate = body.plate ?? "textured";
  if (!(plate in PLATE_TYPES)) throw new ControlError(400, 'Platte muss "textured" oder "smooth" sein');

  let slotMap = [];
  if (status.canvasConnected) {
    if (!detail) throw new ControlError(409, "Dateidetails fehlen – bitte erneut versuchen");
    if (!canvas) throw new ControlError(409, "Canvas-Fächer unbekannt – bitte erneut versuchen");
    const colorCount = detail.colors.length;
    if (colorCount > MAX_COLORS) throw new ControlError(400, `Mehr als ${MAX_COLORS} Farben werden nicht unterstützt`);
    const slots = body.slots;
    if (!Array.isArray(slots) || slots.length !== colorCount) {
      throw new ControlError(400, `Jeder der ${colorCount} Farben muss ein Canvas-Fach zugeordnet werden`);
    }
    slotMap = slots.map((trayId, t) => {
      const tray = canvas.trays.find((x) => x.trayId === trayId);
      if (!Number.isInteger(trayId) || !tray) throw new ControlError(400, `Farbe ${t + 1}: unbekanntes Fach`);
      if (!tray.loaded) throw new ControlError(409, `Farbe ${t + 1}: Fach ${tray.label} ist leer`);
      return { t, canvas_id: 0, tray_id: trayId };
    });
  } else if (Array.isArray(body.slots) && body.slots.length > 0) {
    throw new ControlError(409, "Canvas ist nicht verbunden – Fächer können nicht zugeordnet werden");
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
