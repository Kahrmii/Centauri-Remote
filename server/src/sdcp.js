import { EventEmitter } from "node:events";
import { randomUUID } from "node:crypto";
import { discoverPrinters } from "./discovery.js";
import { normalizeStatus } from "./status.js";

/**
 * Only these commands may be sent to the printer. Unknown or malformed SDCP commands
 * can crash the printer service – and with it abort a running print.
 */
export const READ_ONLY_COMMANDS = new Set([
  0, // request status
  1, // request attributes
  258, // file list
  320, // history IDs
  321, // history details
  260, // file details (thumbnail, colors) – also used by Elegoo's web interface
  324, // Canvas trays – also used by Elegoo's web interface
]);

const PING_INTERVAL_MS = 20_000;
const STATUS_STALE_MS = 15_000;
const REQUEST_TIMEOUT_MS = 10_000;

const newId = () => randomUUID().replaceAll("-", "");

/**
 * Keeps a persistent WebSocket connection to the printer, reconnects when it drops
 * and provides the most recently reported status.
 *
 * Events: "status" (normalized), "attributes", "connection" (bool)
 */
export class SdcpClient extends EventEmitter {
  constructor({ printerIp = "", lanInterfaceIp = "" } = {}) {
    super();
    this.configuredIp = printerIp;
    this.lanInterfaceIp = lanInterfaceIp;
    this.ip = printerIp || null;
    this.mainboardId = "";
    this.ws = null;
    this.connected = false;
    this.attributes = null;
    this.rawStatus = null;
    this.status = null;
    this.statusAt = 0;
    this.pending = new Map();
    this.reconnectDelay = 1000;
    this.timers = [];
    this.stopped = false;
  }

  async start() {
    this.timers.push(setInterval(() => this.#heartbeat(), PING_INTERVAL_MS));
    await this.#connect();
  }

  stop() {
    this.stopped = true;
    this.timers.forEach(clearInterval);
    this.ws?.close();
  }

  get printerInfo() {
    const a = this.attributes ?? {};
    return {
      ip: this.ip,
      mainboardId: this.mainboardId || null,
      name: a.Name ?? null,
      model: a.MachineName ?? null,
      firmware: a.FirmwareVersion ?? null,
      buildVolume: a.XYZsize ?? null,
      cameraConnected: a.CameraStatus === 1,
      usbDisk: a.UsbDiskStatus === 1,
      freeStorageBytes: a.RemainingMemory ?? null,
      videoStreams: { used: a.NumberOfVideoStreamConnected ?? null, max: a.MaximumVideoStreamAllowed ?? null },
    };
  }

  get cameraUrl() {
    return this.ip ? `http://${this.ip}:3031/video` : null;
  }

  async #resolvePrinter() {
    if (this.configuredIp) return;
    const printers = await discoverPrinters({ interfaceIp: this.lanInterfaceIp });
    if (printers.length > 0) {
      const p = printers[0];
      if (p.MainboardIP !== this.ip) console.log(`[sdcp] Printer found: ${p.Name ?? "?"} @ ${p.MainboardIP}`);
      this.ip = p.MainboardIP;
      this.mainboardId = p.MainboardID ?? "";
    }
  }

  async #connect() {
    if (this.stopped) return;
    try {
      await this.#resolvePrinter();
    } catch (err) {
      console.warn("[sdcp] Discovery failed:", err.message);
    }
    if (!this.ip) {
      console.warn("[sdcp] No printer found – retrying.");
      return this.#scheduleReconnect();
    }

    const ws = new WebSocket(`ws://${this.ip}:3030/websocket`);
    this.ws = ws;

    ws.addEventListener("open", () => {
      console.log(`[sdcp] Connected to ${this.ip}`);
      this.reconnectDelay = 1000;
      this.#setConnected(true);
      this.request(1).catch(() => {});
      this.request(0).catch(() => {});
    });
    ws.addEventListener("message", (event) => this.#onMessage(String(event.data)));
    ws.addEventListener("close", () => {
      if (this.ws !== ws) return;
      this.#setConnected(false);
      this.#rejectAll(new Error("Connection to the printer closed"));
      this.#scheduleReconnect();
    });
    ws.addEventListener("error", () => { /* "close" folgt */ });
  }

  #scheduleReconnect() {
    if (this.stopped) return;
    const delay = this.reconnectDelay;
    this.reconnectDelay = Math.min(this.reconnectDelay * 2, 30_000);
    setTimeout(() => this.#connect(), delay);
  }

  #setConnected(value) {
    if (this.connected === value) return;
    this.connected = value;
    if (!value) console.warn("[sdcp] Lost connection to the printer");
    this.emit("connection", value);
  }

  #heartbeat() {
    if (!this.connected || this.ws?.readyState !== WebSocket.OPEN) return;
    this.ws.send("ping");
    if (Date.now() - this.statusAt > STATUS_STALE_MS) this.request(0).catch(() => {});
  }

  #onMessage(text) {
    if (text === "pong") return;
    let msg;
    try { msg = JSON.parse(text); } catch { return; }

    if (msg.MainboardID && !this.mainboardId) this.mainboardId = msg.MainboardID;

    if (msg.Status) {
      this.rawStatus = msg.Status;
      this.status = normalizeStatus(msg.Status);
      this.statusAt = Date.now();
      this.emit("status", this.status);
    }
    if (msg.Attributes) {
      this.attributes = msg.Attributes;
      if (msg.Attributes.MainboardID) this.mainboardId = msg.Attributes.MainboardID;
      this.emit("attributes", this.printerInfo);
    }
    const requestId = msg.Data?.RequestID;
    if (requestId && this.pending.has(requestId)) {
      const { resolve, timer } = this.pending.get(requestId);
      clearTimeout(timer);
      this.pending.delete(requestId);
      resolve(msg.Data.Data ?? {});
    }
  }

  #rejectAll(error) {
    for (const { reject, timer } of this.pending.values()) {
      clearTimeout(timer);
      reject(error);
    }
    this.pending.clear();
  }

  /** Sends an allowed SDCP command and waits for the reply (Data.Data). */
  request(cmd, data = {}, { allowed = READ_ONLY_COMMANDS } = {}) {
    if (!allowed.has(cmd)) return Promise.reject(new Error(`SDCP command ${cmd} is not allowed`));
    if (!this.connected || this.ws?.readyState !== WebSocket.OPEN) {
      return Promise.reject(new Error("Printer not connected"));
    }
    const requestId = newId();
    const frame = {
      Id: newId(),
      Data: {
        Cmd: cmd,
        Data: data,
        RequestID: requestId,
        MainboardID: this.mainboardId,
        TimeStamp: Math.floor(Date.now() / 1000),
        From: 1,
      },
      Topic: `sdcp/request/${this.mainboardId}`,
    };
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(requestId);
        reject(new Error(`No reply to command ${cmd}`));
      }, REQUEST_TIMEOUT_MS);
      this.pending.set(requestId, { resolve, reject, timer });
      this.ws.send(JSON.stringify(frame));
    });
  }
}
