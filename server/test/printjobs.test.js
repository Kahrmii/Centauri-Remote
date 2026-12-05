import { test } from "node:test";
import assert from "node:assert/strict";
import { ControlError } from "../src/controls.js";
import { buildStartPrint, checkGcodeName, parseCanvas, parseFileDetail } from "../src/printjobs.js";

const rejects = (fn, status) => assert.throws(fn, (e) => e instanceof ControlError && e.status === status);

const files = [{ name: "benchy.gcode", isFolder: false }, { name: "two.gcode", isFolder: false }];
const idle = { state: "idle", canvasConnected: false };
const idleCanvas = { state: "idle", canvasConnected: true };

const canvas = parseCanvas({
  Ack: 0,
  active_tray_id: 0,
  canvas_list: [{
    canvas_id: 0,
    connected: 1,
    tray_list: [
      { tray_id: 0, brand: "ELEGOO", filament_type: "PLA", filament_name: "PLA Basic", filament_color: "#FFFFFF", status: 1 },
      { tray_id: 1, brand: "ELEGOO", filament_type: "PLA", filament_name: "PLA Basic", filament_color: "#000000", status: 2 },
      { tray_id: 2, brand: "——", filament_type: "", filament_name: "", filament_color: "#FFFFFF", status: 0 },
    ],
  }],
});

const twoColors = parseFileDetail("two.gcode", {
  Ack: 0,
  FileInfo: { Thumbnail: "/local/.thumb/two.png", EstTime: 1454, EstWeight: 12.5, TotalLayers: 80, ColorNum: 2,
    ColorMapping: [{ color: "#FF0000", type: "PLA" }, { color: "#000000", type: "PLA" }] },
});

test("File names: plain .gcode names only", () => {
  assert.equal(checkGcodeName("ECC_0.4_Teil PLA _0.2_1h.gcode"), "ECC_0.4_Teil PLA _0.2_1h.gcode");
  for (const bad of ["../x.gcode", "a/b.gcode", "a\\b.gcode", "x.stl", "", ".gcode", null, "a\n.gcode"]) {
    rejects(() => checkGcodeName(bad), 400);
  }
});

test("Canvas reply is read like in the web interface", () => {
  assert.equal(canvas.trays.length, 3);
  assert.deepEqual(canvas.trays[0], {
    trayId: 0, label: "A1", color: "#FFFFFF", type: "PLA", name: "PLA Basic", brand: "ELEGOO", loaded: true, status: 1,
  });
  assert.equal(canvas.trays[2].loaded, false);
  assert.equal(canvas.trays[2].brand, null);
});

test("File details: time in seconds or milliseconds", () => {
  assert.equal(twoColors.estTimeSec, 1454);
  assert.equal(twoColors.colors.length, 2);
  assert.equal(twoColors.colors[0].color, "#FF0000");
  assert.equal(parseFileDetail("x.gcode", { Ack: 0, FileInfo: { EstTime: 57_600_000 } }).estTimeSec, 57_600);
  rejects(() => parseFileDetail("x.gcode", { Ack: 1 }), 404);
});

test("File details: slicer tray from ColorMapping (reply of FW V1.4.49)", () => {
  const d = parseFileDetail("x.gcode", {
    Ack: 0,
    FileInfo: { ColorNum: 2, ColorMapping: [{ color: "#ffffff", ams_id: "0", tray_id: "01" }, { color: "#000000", ams_id: "0", tray_id: "03" }] },
  });
  assert.deepEqual(d.colors.map((c) => c.trayId), [1, 3]);
  assert.equal(parseFileDetail("x.gcode", { Ack: 0, FileInfo: { ColorMapping: [{ color: "#fff" }] } }).colors[0].trayId, null);
});

test("Single-color start without Canvas – fields as in the web interface", () => {
  const { cmd, data } = buildStartPrint(
    { name: "benchy.gcode", confirm: "start", bedLeveling: true, plate: "smooth", timelapse: false },
    { status: idle, files },
  );
  assert.equal(cmd, 128);
  assert.deepEqual(data, {
    Filename: "/local/benchy.gcode",
    StartLayer: 0,
    Calibration_switch: 1,
    PrintPlatformType: 1,
    Tlp_Switch: 0,
    slot_map: [],
  });
});

test("Start only while idle, with confirmation and for existing files", () => {
  const ok = { name: "benchy.gcode", confirm: "start" };
  rejects(() => buildStartPrint(ok, { status: { state: "printing" }, files }), 409);
  rejects(() => buildStartPrint(ok, { status: { state: "paused" }, files }), 409);
  rejects(() => buildStartPrint(ok, { status: null, files }), 503);
  rejects(() => buildStartPrint({ name: "benchy.gcode" }, { status: idle, files }), 400);
  rejects(() => buildStartPrint({ ...ok, name: "missing.gcode" }, { status: idle, files }), 404);
  rejects(() => buildStartPrint({ ...ok, plate: "glass" }, { status: idle, files }), 400);
  rejects(() => buildStartPrint({ ...ok, timelapse: "yes" }, { status: idle, files }), 400);
  // After a finished or stopped print the printer is free as well.
  assert.equal(buildStartPrint(ok, { status: { state: "complete" }, files }).cmd, 128);
});

test("With Canvas: every color needs a loaded tray", () => {
  const ctx = { status: idleCanvas, files, detail: twoColors, canvas };
  const body = { name: "two.gcode", confirm: "start" };
  const { data } = buildStartPrint({ ...body, slots: [1, 0], timelapse: true }, ctx);
  assert.deepEqual(data.slot_map, [{ t: 0, canvas_id: 0, tray_id: 1 }, { t: 1, canvas_id: 0, tray_id: 0 }]);
  assert.equal(data.Tlp_Switch, 1);
  assert.equal(data.PrintPlatformType, 0);

  rejects(() => buildStartPrint({ ...body, slots: [0] }, ctx), 400); // too few
  rejects(() => buildStartPrint({ ...body, slots: [0, 7] }, ctx), 400); // unknown tray
  rejects(() => buildStartPrint({ ...body, slots: [0, 2] }, ctx), 409); // empty tray
  rejects(() => buildStartPrint({ ...body, slots: [0, 1] }, { ...ctx, canvas: null }), 409);
});

test("No tray mapping without Canvas", () => {
  rejects(() => buildStartPrint({ name: "benchy.gcode", confirm: "start", slots: [0] }, { status: idle, files }), 409);
});
