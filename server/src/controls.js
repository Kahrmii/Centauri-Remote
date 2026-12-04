// Steuerbefehle für den Centauri Carbon – mit Prüfung von Zustand und Werten, bevor irgendetwas
// an den Drucker geht. Falsch geformte SDCP-Befehle können den Druckerdienst abstürzen lassen.

export const CONTROL_COMMANDS = new Set([129, 130, 131, 403]);

/** Druckgeschwindigkeits-Stufen des Centauri Carbon (Leise, Normal, Sport, Turbo). */
export const SPEED_LEVELS = [50, 100, 130, 160];

const LIMITS = { nozzle: [0, 300], bed: [0, 110], fan: [0, 100] };

/**
 * Auf diesem Drucker (FW V1.4.49) noch nicht erprobte Steuerungen sind nur im Leerlauf erlaubt.
 * Stürzt der Druckerdienst dabei ab, geht so kein laufender Druck verloren.
 * Nach erfolgreichem Test in config.json unter "verifiedControls" eintragen.
 */
export const DEFAULT_VERIFIED = ["pause", "resume", "stop", "light"];

export class ControlError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

const ACTIVE = ["printing", "paused", "pausing"];

function intInRange(value, [min, max], label) {
  const n = Number(value);
  if (!Number.isInteger(n) || n < min || n > max) {
    throw new ControlError(400, `${label} muss eine ganze Zahl von ${min} bis ${max} sein`);
  }
  return n;
}

/**
 * Prüft eine Steueranfrage und liefert den SDCP-Befehl { cmd, data }.
 * Wirft ControlError, wenn die Anfrage im aktuellen Zustand nicht erlaubt oder ungültig ist.
 */
export function buildControl(action, body, status, verified) {
  const state = status?.state;
  if (!state) throw new ControlError(503, "Kein Status vom Drucker – Befehl nicht möglich");

  const requireState = (allowed, message) => {
    if (!allowed.includes(state)) throw new ControlError(409, message);
  };

  let command;
  switch (action) {
    case "pause":
      requireState(["printing"], "Es läuft kein Druck, der pausiert werden kann");
      command = { cmd: 129, data: {} };
      break;
    case "resume":
      requireState(["paused"], "Der Druck ist nicht pausiert");
      command = { cmd: 131, data: {} };
      break;
    case "stop":
      requireState(ACTIVE, "Es läuft kein Druck, der abgebrochen werden kann");
      if (body?.confirm !== "stop") throw new ControlError(400, 'Abbruch muss mit {"confirm":"stop"} bestätigt werden');
      command = { cmd: 130, data: {} };
      break;
    case "light": {
      if (typeof body?.on !== "boolean") throw new ControlError(400, '"on" muss true oder false sein');
      command = {
        cmd: 403,
        data: { LightStatus: { SecondLight: body.on ? 1 : 0, RgbLight: body.on ? [255, 255, 255] : [0, 0, 0] } },
      };
      break;
    }
    case "speed": {
      requireState(["printing", "paused"], "Die Geschwindigkeit lässt sich nur während eines Drucks ändern");
      const pct = Number(body?.pct);
      if (!SPEED_LEVELS.includes(pct)) throw new ControlError(400, `Erlaubte Stufen: ${SPEED_LEVELS.join(", ")}`);
      command = { cmd: 403, data: { PrintSpeedPct: pct } };
      break;
    }
    case "fan": {
      const names = { model: "ModelFan", auxiliary: "AuxiliaryFan", chamber: "BoxFan" };
      const key = names[body?.fan];
      if (!key) throw new ControlError(400, 'Lüfter muss "model", "auxiliary" oder "chamber" sein');
      const pct = intInRange(body?.pct, LIMITS.fan, "Lüfterdrehzahl");
      command = { cmd: 403, data: { TargetFanSpeed: { [key]: pct } } };
      break;
    }
    case "temperature": {
      const targets = {};
      if (body?.nozzle !== undefined) targets.TempTargetNozzle = intInRange(body.nozzle, LIMITS.nozzle, "Düsentemperatur");
      if (body?.bed !== undefined) targets.TempTargetHotbed = intInRange(body.bed, LIMITS.bed, "Betttemperatur");
      if (Object.keys(targets).length === 0) throw new ControlError(400, '"nozzle" und/oder "bed" angeben');
      command = { cmd: 403, data: targets };
      break;
    }
    default:
      throw new ControlError(404, "Unbekannte Steuerung");
  }

  if (!verified.includes(action) && state !== "idle") {
    throw new ControlError(
      409,
      "Diese Steuerung ist auf deinem Drucker noch nicht erprobt und daher nur im Leerlauf erlaubt",
    );
  }
  return command;
}

/**
 * Schickt Steuerbefehle nacheinander mit Mindestabstand – mehrere Befehle in schneller Folge
 * können die Drucker-Firmware überfordern.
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

  /** Schickt einen bereits geprüften Befehl in die Warteschlange. */
  send(action, cmd, data, allowed = CONTROL_COMMANDS) {
    const task = this.chain.then(async () => {
      const wait = this.lastSentAt + this.minGapMs - Date.now();
      if (wait > 0) await new Promise((r) => setTimeout(r, wait));
      this.lastSentAt = Date.now();
      console.log(`[steuerung] ${action} → Cmd ${cmd} ${JSON.stringify(data)}`);
      const reply = await this.printer.request(cmd, data, { allowed });
      if (reply.Ack !== undefined && reply.Ack !== 0) {
        throw new ControlError(409, `Drucker hat abgelehnt (Ack ${reply.Ack})`);
      }
      return { ok: true, action };
    });
    this.chain = task.catch(() => {});
    return task;
  }
}
