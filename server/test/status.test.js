import { test } from "node:test";
import assert from "node:assert/strict";
import { normalizeStatus } from "../src/status.js";
import { JpegSplitter } from "../src/camera.js";

// Echte Meldung des Centauri Carbon (FW V1.4.49) während eines Drucks.
const PRINTING = {
  CurrentStatus: [1], TimeLapseStatus: 0, PlatFormType: 0, AmsConnectStatus: 1,
  TempOfHotbed: 55.07133231835883, TempOfNozzle: 209.41930935288382, TempOfBox: 28.42477030226274,
  TempTargetHotbed: 55, TempTargetNozzle: 210, TempTargetBox: 0,
  CurrenCoord: "94.10,186.74,14.10",
  CurrentFanSpeed: { ModelFan: 60, AuxiliaryFan: 0, BoxFan: 58 },
  ZOffset: 0.00000000000001,
  LightStatus: { SecondLight: 1, RgbLight: [0, 0, 0] },
  PrintInfo: {
    Status: 20, CurrentLayer: 78, TotalLayer: 872, CurrentTicks: 10388.43, TotalTicks: 57824,
    Filename: "Top Hat.gcode", TaskId: "d85ce150-9c97-4e46-ad38-697271766719", PrintSpeedPct: 100, Progress: 12,
  },
};

test("Druck wird als 'printing' erkannt, obwohl PrintInfo.Status auf 20 steht", () => {
  const s = normalizeStatus(PRINTING);
  assert.equal(s.state, "printing");
  assert.equal(s.printStatus.name, "preheating_completed");
  assert.equal(s.job.progress, 12);
  assert.equal(s.job.layer, 78);
  assert.equal(s.job.remainingSec, 57824 - 10388);
  assert.equal(s.temps.nozzle, 209.4);
  assert.deepEqual(s.position, [94.1, 186.74, 14.1]);
  assert.equal(s.fans.chamber, 58);
  assert.equal(s.light.on, true);
  assert.equal(s.canvasConnected, true);
});

test("Pause und Leerlauf", () => {
  assert.equal(normalizeStatus({ ...PRINTING, PrintInfo: { ...PRINTING.PrintInfo, Status: 6 } }).state, "paused");
  assert.equal(normalizeStatus({ CurrentStatus: [0], PrintInfo: { Status: 9 } }).state, "complete");
  assert.equal(normalizeStatus({ CurrentStatus: [0], PrintInfo: { Status: 0 } }).state, "idle");
});

test("JpegSplitter setzt über Chunk-Grenzen verteilte Bilder zusammen", () => {
  const frames = [];
  const s = new JpegSplitter((f) => frames.push(f));
  const jpeg = Buffer.from([0xff, 0xd8, 1, 2, 3, 0xff, 0xd9]);
  const stream = Buffer.concat([Buffer.from("--foo\r\n\r\n"), jpeg, Buffer.from("\r\n--foo\r\n\r\n"), jpeg]);
  for (let i = 0; i < stream.length; i += 3) s.push(stream.subarray(i, i + 3));
  assert.equal(frames.length, 2);
  assert.deepEqual(frames[0], jpeg);
});
