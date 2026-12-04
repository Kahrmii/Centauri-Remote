// Übersetzt die rohen SDCP-Statusmeldungen des Centauri Carbon in ein schlankes, stabiles Format für die App.

/** Status.CurrentStatus (Maschinenzustand). */
export const MACHINE_STATUS = {
  0: "idle",
  1: "printing",
  2: "file_transferring",
  3: "exposure_testing",
  4: "devices_testing",
  5: "leveling",
  6: "input_shaping",
  7: "stopping",
  8: "stopped",
  9: "homing",
  10: "loading_unloading",
  11: "pid_tuning",
  12: "recovery",
};

/** Status.PrintInfo.Status (Job-Phase, FDM). Die Firmware bleibt oft auf einem Meilenstein (z. B. 20) stehen. */
export const PRINT_STATUS = {
  0: "idle",
  1: "homing",
  5: "pausing",
  6: "paused",
  7: "stopping",
  8: "stopped",
  9: "complete",
  10: "file_checking",
  11: "printer_checking",
  12: "resuming",
  13: "printing",
  14: "error",
  15: "leveling",
  16: "preheating",
  17: "resonance_testing",
  18: "print_start",
  19: "leveling_completed",
  20: "preheating_completed",
  21: "homing_completed",
  22: "resonance_testing_completed",
  23: "auto_feeding",
  24: "filament_unloading",
  25: "filament_unload_abnormal",
  26: "filament_unload_paused",
};

const round1 = (n) => (typeof n === "number" ? Math.round(n * 10) / 10 : null);

function parseCoord(value) {
  if (Array.isArray(value)) return value.map(Number);
  if (typeof value === "string") return value.split(",").map(Number);
  return null;
}

/**
 * Leitet einen einzigen, für Menschen sinnvollen Zustand ab:
 * idle | printing | pausing | paused | stopping | stopped | complete | busy | error
 */
function deriveState(machineCodes, printCode) {
  const printName = PRINT_STATUS[printCode];
  if (printName === "paused" || printName === "pausing") return printName;
  if (printName === "error") return "error";
  if (machineCodes.includes(1)) {
    if (printName === "stopping") return "stopping";
    return "printing";
  }
  if (machineCodes.length === 0 || machineCodes.every((c) => c === 0)) {
    if (printName === "complete") return "complete";
    if (printName === "stopped") return "stopped";
    return "idle";
  }
  return "busy";
}

export function normalizeStatus(raw) {
  if (!raw) return null;
  const machineCodes = Array.isArray(raw.CurrentStatus) ? raw.CurrentStatus : [raw.CurrentStatus ?? 0];
  const info = raw.PrintInfo ?? {};
  const printCode = info.Status ?? 0;
  const current = Number(info.CurrentTicks ?? 0);
  const total = Number(info.TotalTicks ?? 0);
  const fans = raw.CurrentFanSpeed ?? {};
  const light = raw.LightStatus ?? {};

  return {
    state: deriveState(machineCodes, printCode),
    machineStatus: machineCodes.map((c) => MACHINE_STATUS[c] ?? `unknown_${c}`),
    printStatus: { code: printCode, name: PRINT_STATUS[printCode] ?? `unknown_${printCode}` },
    job: {
      filename: info.Filename ?? null,
      taskId: info.TaskId ?? null,
      progress: typeof info.Progress === "number" ? info.Progress : total > 0 ? Math.floor((current / total) * 100) : 0,
      layer: info.CurrentLayer ?? 0,
      totalLayers: info.TotalLayer ?? 0,
      elapsedSec: Math.round(current),
      totalSec: Math.round(total),
      remainingSec: total > current ? Math.round(total - current) : 0,
      speedPct: info.PrintSpeedPct ?? null,
      errorNumber: info.ErrorNumber ?? 0,
    },
    temps: {
      nozzle: round1(raw.TempOfNozzle),
      nozzleTarget: round1(raw.TempTargetNozzle),
      bed: round1(raw.TempOfHotbed),
      bedTarget: round1(raw.TempTargetHotbed),
      chamber: round1(raw.TempOfBox),
      chamberTarget: round1(raw.TempTargetBox),
    },
    fans: {
      model: fans.ModelFan ?? fans.ModeFan ?? null,
      auxiliary: fans.AuxiliaryFan ?? null,
      chamber: fans.BoxFan ?? null,
    },
    light: { on: light.SecondLight === 1 || light.SecondLight === true, rgb: light.RgbLight ?? null },
    position: parseCoord(raw.CurrenCoord ?? raw.CurrentCoord),
    zOffset: raw.ZOffset ?? null,
    timelapseActive: raw.TimeLapseStatus === 1,
    canvasConnected: raw.AmsConnectStatus === 1,
  };
}
