import { EventEmitter } from "node:events";

const SOI = Buffer.from([0xff, 0xd8]);
const EOI = Buffer.from([0xff, 0xd9]);
const IDLE_SHUTDOWN_MS = 10_000;
const MAX_BUFFER = 4 * 1024 * 1024;

/** Splits an MJPEG byte stream into individual JPEG frames. */
export class JpegSplitter {
  constructor(onFrame) {
    this.onFrame = onFrame;
    this.buffer = Buffer.alloc(0);
  }

  push(chunk) {
    this.buffer = this.buffer.length ? Buffer.concat([this.buffer, chunk]) : Buffer.from(chunk);
    for (;;) {
      const start = this.buffer.indexOf(SOI);
      if (start < 0) {
        this.buffer = this.buffer.subarray(Math.max(0, this.buffer.length - 1));
        return;
      }
      const end = this.buffer.indexOf(EOI, start + 2);
      if (end < 0) {
        this.buffer = this.buffer.subarray(start);
        if (this.buffer.length > MAX_BUFFER) this.buffer = Buffer.alloc(0);
        return;
      }
      this.onFrame(Buffer.from(this.buffer.subarray(start, end + 2)));
      this.buffer = this.buffer.subarray(end + 2);
    }
  }
}

/**
 * Pulls the printer's camera stream once and fans it out to any number of viewers,
 * so all phones together use only one of the printer's (max. 4) camera slots.
 * Events: "frame" (Buffer)
 */
export class CameraRelay extends EventEmitter {
  constructor(getUrl) {
    super();
    this.setMaxListeners(50);
    this.getUrl = getUrl;
    this.viewers = 0;
    this.abort = null;
    this.lastFrame = null;
    this.lastFrameAt = 0;
    this.idleTimer = null;
  }

  addViewer() {
    this.viewers++;
    clearTimeout(this.idleTimer);
    if (!this.abort) this.#startUpstream();
  }

  removeViewer() {
    this.viewers = Math.max(0, this.viewers - 1);
    if (this.viewers === 0) {
      clearTimeout(this.idleTimer);
      this.idleTimer = setTimeout(() => this.#stopUpstream(), IDLE_SHUTDOWN_MS);
    }
  }

  /** A current single frame (briefly starts the stream if needed). */
  async snapshot(timeoutMs = 8000) {
    if (this.lastFrame && Date.now() - this.lastFrameAt < 2000) return this.lastFrame;
    this.addViewer();
    try {
      return await new Promise((resolve, reject) => {
        const timer = setTimeout(() => { this.off("frame", onFrame); reject(new Error("No camera image")); }, timeoutMs);
        const onFrame = (frame) => { clearTimeout(timer); resolve(frame); };
        this.once("frame", onFrame);
      });
    } finally {
      this.removeViewer();
    }
  }

  async #startUpstream() {
    const url = this.getUrl();
    if (!url) return;
    const controller = new AbortController();
    this.abort = controller;
    const splitter = new JpegSplitter((frame) => {
      this.lastFrame = frame;
      this.lastFrameAt = Date.now();
      this.emit("frame", frame);
    });
    try {
      const res = await fetch(url, { signal: controller.signal });
      if (!res.ok || !res.body) throw new Error(`HTTP ${res.status}`);
      for await (const chunk of res.body) splitter.push(chunk);
    } catch (err) {
      if (!controller.signal.aborted) console.warn("[camera] Stream interrupted:", err.message);
    } finally {
      if (this.abort === controller) this.abort = null;
      // Still someone watching? Reconnect after a short pause.
      if (this.viewers > 0 && !controller.signal.aborted) setTimeout(() => {
        if (this.viewers > 0 && !this.abort) this.#startUpstream();
      }, 2000);
    }
  }

  #stopUpstream() {
    this.abort?.abort();
    this.abort = null;
  }
}
