import { test } from "node:test";
import assert from "node:assert/strict";
import { buildControl, ControlQueue, ControlError, DEFAULT_VERIFIED } from "../src/controls.js";

const printing = { state: "printing" };
const paused = { state: "paused" };
const idle = { state: "idle" };
const V = DEFAULT_VERIFIED;

const rejects = (fn, status) =>
  assert.throws(fn, (e) => e instanceof ControlError && e.status === status);

test("Pause nur während eines Drucks", () => {
  assert.deepEqual(buildControl("pause", {}, printing, V), { cmd: 129, data: {} });
  rejects(() => buildControl("pause", {}, idle, V), 409);
  rejects(() => buildControl("pause", {}, paused, V), 409);
});

test("Weiter nur, wenn pausiert", () => {
  assert.deepEqual(buildControl("resume", {}, paused, V), { cmd: 131, data: {} });
  rejects(() => buildControl("resume", {}, printing, V), 409);
});

test("Abbruch braucht ausdrückliche Bestätigung", () => {
  rejects(() => buildControl("stop", {}, printing, V), 400);
  rejects(() => buildControl("stop", { confirm: true }, printing, V), 400);
  assert.deepEqual(buildControl("stop", { confirm: "stop" }, paused, V), { cmd: 130, data: {} });
  rejects(() => buildControl("stop", { confirm: "stop" }, idle, V), 409);
});

test("Ohne Status geht nichts raus", () => {
  rejects(() => buildControl("pause", {}, null, V), 503);
});

test("Licht", () => {
  assert.deepEqual(buildControl("light", { on: false }, printing, V).data, {
    LightStatus: { SecondLight: 0, RgbLight: [0, 0, 0] },
  });
  rejects(() => buildControl("light", { on: "ja" }, idle, V), 400);
});

test("Werte werden streng geprüft", () => {
  rejects(() => buildControl("temperature", { nozzle: 350 }, idle, V), 400);
  rejects(() => buildControl("temperature", { bed: 60.5 }, idle, V), 400);
  rejects(() => buildControl("temperature", {}, idle, V), 400);
  assert.deepEqual(buildControl("temperature", { nozzle: 210, bed: 60 }, idle, V).data, {
    TempTargetNozzle: 210, TempTargetHotbed: 60,
  });
  rejects(() => buildControl("fan", { fan: "model", pct: 101 }, idle, V), 400);
  rejects(() => buildControl("fan", { fan: "turbo", pct: 50 }, idle, V), 400);
  rejects(() => buildControl("speed", { pct: 120 }, printing, [...V, "speed"]), 400);
});

test("Unerprobte Steuerungen nur im Leerlauf", () => {
  rejects(() => buildControl("temperature", { nozzle: 200 }, printing, V), 409);
  rejects(() => buildControl("fan", { fan: "chamber", pct: 80 }, printing, V), 409);
  assert.equal(buildControl("temperature", { nozzle: 200 }, idle, V).cmd, 403);
  // Nach Freigabe auch während des Drucks
  assert.deepEqual(buildControl("speed", { pct: 130 }, printing, [...V, "speed"]), { cmd: 403, data: { PrintSpeedPct: 130 } });
});

function fakePrinter(state, ack = 0) {
  return {
    status: { state },
    sent: [],
    async request(cmd, data, { allowed }) {
      assert.ok(allowed.has(cmd), `Cmd ${cmd} muss freigegeben sein`);
      this.sent.push({ cmd, data, at: Date.now() });
      return { Ack: ack };
    },
  };
}

test("Warteschlange hält Mindestabstand zwischen Befehlen", async () => {
  const printer = fakePrinter("idle");
  const q = new ControlQueue(printer, { minGapMs: 150 });
  await Promise.all([q.run("light", { on: true }), q.run("light", { on: false }), q.run("light", { on: true })]);
  assert.equal(printer.sent.length, 3);
  for (let i = 1; i < 3; i++) assert.ok(printer.sent[i].at - printer.sent[i - 1].at >= 140);
});

test("Ablehnung durch den Drucker wird als Fehler gemeldet", async () => {
  const q = new ControlQueue(fakePrinter("printing", 1), { minGapMs: 0 });
  await assert.rejects(q.run("pause", {}), (e) => e instanceof ControlError && e.status === 409);
});

test("Ungültige Anfrage erreicht den Drucker gar nicht", () => {
  const printer = fakePrinter("idle");
  const q = new ControlQueue(printer, { minGapMs: 0 });
  assert.throws(() => q.run("pause", {}));
  assert.equal(printer.sent.length, 0);
});
