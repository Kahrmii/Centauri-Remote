// Control commands for the Centauri Carbon. State and values are checked before anything
// reaches the printer: malformed SDCP commands can crash the printer service.

export const CONTROL_COMMANDS = new Set([129, 130, 131, 403]);

/** Print speed levels of the Centauri Carbon (Silent, Normal, Sport, Ludicrous). */
export const SPEED_LEVELS = [50, 100, 130, 160];

const LIMITS = { nozzle: [0, 300], bed: [0, 110], fan: [0, 100] };

/**
 * Controls not yet tested on this printer (FW V1.4.49) are only allowed while it is idle,
 * so a crash of the printer service cannot cost a running print.
 * After a successful test, add them to "verifiedControls" in config.json.
 */
export const DEFAULT_VERIFIED = ["pause", "resume", "stop", "light"];

export class ControlError extends Error {
  /** extra: additional fields for the JSON error reply (e.g. a machine-readable code). */
  constructor(status, message, extra = null) {
    super(message);
    this.status = status;
    this.extra = extra;
  }
}

const ACTIVE = ["printing", "paused", "pausing"];

function intInRange(value, [min, max], label) {
  const n = Number(value);
  if (!Number.isInteger(n) || n < min || n > max) {
    throw new ControlError(400, `${label} must be a whole number from ${min} to ${max}`);
  }
  return n;
}

/**
 * Validates a control request and returns the SDCP command { cmd, data }.
 * Throws ControlError if the request is invalid or not allowed in the current state.
 */
export function buildControl(action, body, status, verified) {
  const state = status?.state;
  if (!state) throw new ControlError(503, "No status from the printer – command not possible");

  const requireState = (allowed, message) => {
    if (!allowed.includes(state)) throw new ControlError(409, message);
  };

  let command;
  switch (action) {
    case "pause":
      requireState(["printing"], "No print running that could be paused");
      command = { cmd: 129, data: {} };
      break;
    case "resume":
      requireState(["paused"], "The print is not paused");
      command = { cmd: 131, data: {} };
      break;
    case "stop":
      requireState(ACTIVE, "No print running that could be stopped");
      if (body?.confirm !== "stop") throw new ControlError(400, 'Stopping must be confirmed with {"confirm":"stop"}');
      command = { cmd: 130, data: {} };
      break;
    case "light": {
      if (typeof body?.on !== "boolean") throw new ControlError(400, '"on" must be true or false');
      command = {
        cmd: 403,
        data: { LightStatus: { SecondLight: body.on ? 1 : 0, RgbLight: body.on ? [255, 255, 255] : [0, 0, 0] } },
      };
      break;
    }
    case "speed": {
      requireState(["printing", "paused"], "Speed can only be changed during a print");
      const pct = Number(body?.pct);
      if (!SPEED_LEVELS.includes(pct)) throw new ControlError(400, `Allowed levels: ${SPEED_LEVELS.join(", ")}`);
      command = { cmd: 403, data: { PrintSpeedPct: pct } };
      break;
    }
    case "fan": {
      const names = { model: "ModelFan", auxiliary: "AuxiliaryFan", chamber: "BoxFan" };
      const key = names[body?.fan];
      if (!key) throw new ControlError(400, 'Fan must be "model", "auxiliary" or "chamber"');
      const pct = intInRange(body?.pct, LIMITS.fan, "Fan speed");
      command = { cmd: 403, data: { TargetFanSpeed: { [key]: pct } } };
      break;
    }
    case "temperature": {
      const targets = {};
      if (body?.nozzle !== undefined) targets.TempTargetNozzle = intInRange(body.nozzle, LIMITS.nozzle, "Nozzle temperature");
      if (body?.bed !== undefined) targets.TempTargetHotbed = intInRange(body.bed, LIMITS.bed, "Bed temperature");
      if (Object.keys(targets).length === 0) throw new ControlError(400, 'Specify "nozzle" and/or "bed"');
      command = { cmd: 403, data: targets };
      break;
    }
    default:
      throw new ControlError(404, "Unknown control");
  }

  if (!verified.includes(action) && state !== "idle") {
    throw new ControlError(
      409,
      "This control has not been tested on your printer yet and is therefore only allowed while idle",
    );
  }
  return command;
}

/**
 * Sends control commands one after another with a minimum gap – several commands in quick
 * succession can overwhelm the printer firmware.
 */
export class ControlQueue {
  constructor(printer, { minGapMs = 1000, verified = DEFAULT_VERIFIED } = {}) {
    this.printer = printer;
    this.minGapMs = minGapMs;
    this.verified = verified;
    this.chain = Promise.resolve();
    this.lastSentAt = 0;
  }

  run(action, body) {
    const { cmd, data } = buildControl(action, body, this.printer.status, this.verified);
    return this.send(action, cmd, data);
  }

  /** Queues an already validated command. */
  send(action, cmd, data, allowed = CONTROL_COMMANDS) {
    const task = this.chain.then(async () => {
      const wait = this.lastSentAt + this.minGapMs - Date.now();
      if (wait > 0) await new Promise((r) => setTimeout(r, wait));
      this.lastSentAt = Date.now();
      console.log(`[control] ${action} → Cmd ${cmd} ${JSON.stringify(data)}`);
      const reply = await this.printer.request(cmd, data, { allowed });
      if (reply.Ack !== undefined && reply.Ack !== 0) {
        throw new ControlError(409, `Printer rejected the command (Ack ${reply.Ack})`);
      }
      return { ok: true, action };
    });
    this.chain = task.catch(() => {});
    return task;
  }
}
