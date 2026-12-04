import http from "node:http";
import { BlockList, isIPv4 } from "node:net";
import { timingSafeEqual } from "node:crypto";
import { loadConfig, CONFIG_PATH } from "./config.js";
import { SdcpClient } from "./sdcp.js";
import { CameraRelay } from "./camera.js";
import { ControlError, ControlQueue, DEFAULT_VERIFIED } from "./controls.js";
import {
  CMD_CANVAS,
  CMD_FILE_DETAIL,
  CMD_START_PRINT,
  buildStartPrint,
  checkGcodeName,
  isIdle,
  parseCanvas,
  parseFileDetail,
  printerPath,
} from "./printjobs.js";
import { TransferManager } from "./transfer.js";
import { ensureFolder, listGcode, readGcodeInfo, resolveGcode } from "./pcfolder.js";
import { createWriteStream } from "node:fs";
import { mkdir, unlink } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { randomUUID } from "node:crypto";

const config = loadConfig();
const printer = new SdcpClient({ printerIp: config.printerIp, lanInterfaceIp: config.lanInterfaceIp });
const camera = new CameraRelay(() => printer.cameraUrl);
const verifiedControls = config.verifiedControls ?? DEFAULT_VERIFIED;
const controls = new ControlQueue(printer, { verified: verifiedControls });
const transfers = new TransferManager(() => printer.ip);
const TMP_DIR = join(dirname(fileURLToPath(import.meta.url)), "..", "tmp");
const MAX_UPLOAD_BYTES = config.maxUploadMb * 1024 * 1024;
ensureFolder(config.gcodeFolder).catch((err) => console.warn("[pc-ordner]", err.message));

const CONTROL_ACTIONS = ["pause", "resume", "stop", "light", "speed", "fan", "temperature"];
const MAX_BODY_BYTES = 4096;

async function readJsonBody(req) {
  let size = 0;
  const chunks = [];
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) throw new ControlError(413, "Anfrage zu groß");
    chunks.push(chunk);
  }
  if (size === 0) return {};
  try {
    return JSON.parse(Buffer.concat(chunks).toString("utf8"));
  } catch {
    throw new ControlError(400, "Ungültiges JSON");
  }
}

// ---------- Zugriffsschutz ----------

const allowed = new BlockList();
for (const cidr of config.allowedNetworks) {
  const [net, bits] = cidr.split("/");
  allowed.addSubnet(net, Number(bits), isIPv4(net) ? "ipv4" : "ipv6");
}

function clientAllowed(req) {
  let ip = req.socket.remoteAddress ?? "";
  if (ip.startsWith("::ffff:")) ip = ip.slice(7);
  return allowed.check(ip, isIPv4(ip) ? "ipv4" : "ipv6");
}

const tokenBuf = Buffer.from(config.token);
function tokenValid(req, url) {
  const header = req.headers.authorization ?? "";
  const given = header.startsWith("Bearer ") ? header.slice(7) : url.searchParams.get("token") ?? "";
  const givenBuf = Buffer.from(given);
  return givenBuf.length === tokenBuf.length && timingSafeEqual(givenBuf, tokenBuf);
}

// ---------- Hilfsfunktionen ----------

function sendJson(res, status, body) {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" });
  res.end(JSON.stringify(body));
}

function snapshotPayload() {
  return {
    connected: printer.connected,
    printer: printer.printerInfo,
    status: printer.status,
    updatedAt: printer.statusAt || null,
    // Damit die App weiß, welche Steuerungen während eines Drucks freigegeben sind.
    verifiedControls,
    transfer: transfers.current,
  };
}

/**
 * Auf dem eigenen Drucker noch nicht erprobte Funktionen nur im Leerlauf –
 * so kann ein Absturz des Druckerdienstes keinen laufenden Druck kosten.
 */
function requireTested(feature) {
  if (!printer.status) throw new ControlError(503, "Kein Status vom Drucker");
  if (verifiedControls.includes(feature) || isIdle(printer.status)) return;
  throw new ControlError(409, "Diese Funktion ist auf deinem Drucker noch nicht erprobt und daher nur im Leerlauf erlaubt");
}

async function printerFiles() {
  const data = await printer.request(258, { Url: "/local/" });
  return (data.FileList ?? [])
    .map((f) => ({
      name: stripLocal(f.name ?? ""),
      path: f.name,
      isFolder: f.type === 0,
      sizeBytes: f.FileSize ?? f.usedSize ?? null,
      createdAt: f.CreateTime ?? null,
      totalLayers: f.TotalLayers ?? null,
    }))
    .sort((a, b) => (b.createdAt ?? 0) - (a.createdAt ?? 0));
}

// Dateidetails ändern sich nicht, solange die Datei gleich bleibt.
const detailCache = new Map();
async function fileDetail(name) {
  checkGcodeName(name);
  if (detailCache.has(name)) return detailCache.get(name);
  requireTested("fileDetail");
  const detail = parseFileDetail(name, await printer.request(CMD_FILE_DETAIL, { Url: printerPath(name) }));
  detailCache.set(name, detail);
  if (detailCache.size > 100) detailCache.delete(detailCache.keys().next().value);
  return detail;
}

async function canvasStatus() {
  requireTested("canvas");
  return parseCanvas(await printer.request(CMD_CANVAS, {}));
}

/** Bild vom Drucker holen – nur von der Drucker-Adresse selbst, egal was in der Antwort steht. */
async function proxyPrinterImage(res, ref) {
  if (!printer.ip || !ref) return sendJson(res, 404, { error: "Kein Vorschaubild" });
  const u = new URL(ref, `http://${printer.ip}`);
  const upstream = await fetch(`http://${printer.ip}${u.pathname}${u.search}`, { signal: AbortSignal.timeout(15_000) });
  if (!upstream.ok) return sendJson(res, 404, { error: "Kein Vorschaubild" });
  res.writeHead(200, {
    "Content-Type": upstream.headers.get("content-type") ?? "image/png",
    "Cache-Control": "max-age=3600",
  });
  res.end(Buffer.from(await upstream.arrayBuffer()));
}

/** Upload vom Handy: roher Dateiinhalt im Body, Name als ?name=… */
async function receiveUpload(req, url) {
  const name = checkGcodeName(url.searchParams.get("name"));
  requireTested("upload");
  const length = Number(req.headers["content-length"]);
  if (!Number.isFinite(length) || length <= 0) throw new ControlError(411, "Dateigröße fehlt");
  if (length > MAX_UPLOAD_BYTES) throw new ControlError(413, `Datei größer als ${config.maxUploadMb} MB`);

  const job = transfers.begin(name, "phone", length);
  await mkdir(TMP_DIR, { recursive: true });
  const tmp = join(TMP_DIR, `${randomUUID()}.gcode`);
  try {
    await new Promise((resolve, reject) => {
      let received = 0;
      const out = createWriteStream(tmp);
      req.on("data", (chunk) => {
        received += chunk.length;
        if (received > length) req.destroy(new Error("Mehr Daten als angekündigt"));
      });
      req.on("aborted", () => reject(new Error("Upload abgebrochen")));
      req.on("error", reject);
      out.on("error", reject);
      out.on("finish", () => (received === length ? resolve() : reject(new Error("Upload unvollständig"))));
      req.pipe(out);
    });
  } catch (err) {
    transfers.fail(err);
    await unlink(tmp).catch(() => {});
    throw new ControlError(400, err.message);
  }
  // Ab hier läuft die Übertragung zum Drucker im Hintergrund; die App verfolgt sie über "transfer".
  detailCache.delete(name);
  transfers.send(tmp, { deleteAfter: true }).catch(() => {});
  return job;
}

const TASK_ID = /^[0-9a-f-]{36}$/i;

function stripLocal(path) {
  return path.replace(/^\/local\/+/, "");
}

// ---------- Routen ----------

const routes = {
  "GET /api/status": (req, res) => sendJson(res, 200, snapshotPayload()),

  "GET /api/events": (req, res) => {
    res.writeHead(200, {
      "Content-Type": "text/event-stream",
      "Cache-Control": "no-store",
      Connection: "keep-alive",
      "X-Accel-Buffering": "no",
    });
    const push = () => res.write(`event: status\ndata: ${JSON.stringify(snapshotPayload())}\n\n`);
    push();
    printer.on("status", push);
    printer.on("connection", push);
    transfers.on("change", push);
    const keepAlive = setInterval(() => res.write(": ping\n\n"), 15_000);
    req.on("close", () => {
      clearInterval(keepAlive);
      printer.off("status", push);
      printer.off("connection", push);
      transfers.off("change", push);
    });
  },

  "GET /api/camera": (req, res, url) => {
    const boundary = "centauriframe";
    // ?fps=… drosselt die Bildrate (spart mobile Daten). Ohne Angabe: volle Rate des Druckers.
    const fps = Math.min(Math.max(Number(url.searchParams.get("fps")) || 0, 0), 30);
    const minGapMs = fps > 0 ? 1000 / fps : 0;
    let lastSent = 0;
    res.writeHead(200, {
      "Content-Type": `multipart/x-mixed-replace; boundary=${boundary}`,
      "Cache-Control": "no-store",
      Connection: "close",
    });
    const onFrame = (frame) => {
      // Langsame Clients überspringen Bilder, statt Speicher aufzustauen.
      if (res.writableLength > 2 * 1024 * 1024) return;
      const now = Date.now();
      if (now - lastSent < minGapMs) return;
      lastSent = now;
      res.write(`--${boundary}\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.length}\r\n\r\n`);
      res.write(frame);
      res.write("\r\n");
    };
    camera.on("frame", onFrame);
    camera.addViewer();
    req.on("close", () => {
      camera.off("frame", onFrame);
      camera.removeViewer();
    });
  },

  "GET /api/camera/snapshot": async (req, res) => {
    try {
      const frame = await camera.snapshot();
      res.writeHead(200, { "Content-Type": "image/jpeg", "Cache-Control": "no-store" });
      res.end(frame);
    } catch (err) {
      sendJson(res, 503, { error: err.message });
    }
  },

  "GET /api/files": async (req, res) => sendJson(res, 200, { files: await printerFiles() }),

  "GET /api/files/detail": async (req, res, url) =>
    sendJson(res, 200, await fileDetail(url.searchParams.get("name"))),

  "GET /api/files/thumbnail": async (req, res, url) => {
    const detail = await fileDetail(url.searchParams.get("name"));
    await proxyPrinterImage(res, detail.thumbnail);
  },

  "POST /api/files/upload": async (req, res, url) => sendJson(res, 202, await receiveUpload(req, url)),

  "GET /api/canvas": async (req, res) => sendJson(res, 200, await canvasStatus()),

  "GET /api/transfer": (req, res) => sendJson(res, 200, { transfer: transfers.current }),

  "GET /api/pcfiles": async (req, res) =>
    sendJson(res, 200, { folder: config.gcodeFolder, files: await listGcode(config.gcodeFolder) }),

  "GET /api/pcfiles/info": async (req, res, url) => {
    const path = await resolveGcode(config.gcodeFolder, url.searchParams.get("name"));
    const { thumbnail, ...info } = await readGcodeInfo(path);
    sendJson(res, 200, { ...info, hasThumbnail: Boolean(thumbnail) });
  },

  "GET /api/pcfiles/thumbnail": async (req, res, url) => {
    const path = await resolveGcode(config.gcodeFolder, url.searchParams.get("name"));
    const { thumbnail } = await readGcodeInfo(path);
    if (!thumbnail) return sendJson(res, 404, { error: "Kein Vorschaubild" });
    res.writeHead(200, { "Content-Type": thumbnail.type, "Cache-Control": "max-age=3600" });
    res.end(thumbnail.data);
  },

  "POST /api/pcfiles/send": async (req, res) => {
    const { name } = await readJsonBody(req);
    const path = await resolveGcode(config.gcodeFolder, name);
    requireTested("upload");
    const job = transfers.begin(name, "pc");
    detailCache.delete(name);
    transfers.send(path).catch(() => {});
    sendJson(res, 202, job);
  },

  "POST /api/print/start": async (req, res) => {
    const body = await readJsonBody(req);
    // Vorab-Prüfung ohne Druckerabfragen (Zustand, Bestätigung, Name).
    if (!isIdle(printer.status)) {
      throw new ControlError(printer.status ? 409 : 503, "Der Drucker ist beschäftigt – starten geht nur im Leerlauf");
    }
    if (transfers.busy) throw new ControlError(409, "Erst die laufende Übertragung abwarten");
    const name = checkGcodeName(body?.name);
    const files = await printerFiles();
    const canvasNeeded = Boolean(printer.status?.canvasConnected);
    const detail = canvasNeeded ? await fileDetail(name) : null;
    const canvas = canvasNeeded ? await canvasStatus() : null;
    const { cmd, data } = buildStartPrint(body, { status: printer.status, files, detail, canvas });
    await controls.send("start", cmd, data, new Set([CMD_START_PRINT]));
    sendJson(res, 200, { ok: true, action: "start" });
  },

  "GET /api/history": async (req, res, url) => {
    const limit = Math.min(Math.max(Number(url.searchParams.get("limit")) || 20, 1), 50);
    const ids = (await printer.request(320)).HistoryData ?? [];
    if (ids.length === 0) return sendJson(res, 200, { tasks: [] });
    const details = (await printer.request(321, { Id: ids.slice(0, limit) })).HistoryDetailList ?? [];
    const tasks = details.map((t) => ({
      taskId: t.TaskId,
      name: stripLocal(t.TaskName ?? ""),
      startedAt: t.BeginTime ?? null,
      endedAt: t.EndTime ?? null,
      result: { 0: "other", 1: "completed", 2: "error", 3: "stopped" }[t.TaskStatus] ?? "unknown",
      layersPrinted: t.AlreadyPrintLayer ?? null,
      totalLayers: t.SliceInformation?.total_layer_numbers ?? null,
      timelapse: { 0: "none", 1: "available", 2: "deleted", 3: "generating", 4: "failed" }[t.TimeLapseVideoStatus] ?? "unknown",
      errorReason: t.ErrorStatusReason ?? 0,
    }));
    sendJson(res, 200, { tasks });
  },
};

async function handleThumbnail(res, taskId) {
  if (!TASK_ID.test(taskId) || !printer.ip) return sendJson(res, 404, { error: "Nicht gefunden" });
  const upstream = await fetch(`http://${printer.ip}/board-resource/history_image/${taskId}.png`);
  if (!upstream.ok) return sendJson(res, 404, { error: "Kein Vorschaubild" });
  res.writeHead(200, { "Content-Type": "image/png", "Cache-Control": "max-age=86400" });
  res.end(Buffer.from(await upstream.arrayBuffer()));
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url ?? "/", "http://localhost");

  if (!clientAllowed(req)) {
    res.writeHead(403).end();
    return;
  }
  if (url.pathname === "/api/health") return sendJson(res, 200, { ok: true });
  if (!tokenValid(req, url)) return sendJson(res, 401, { error: "Ungültiges Token" });

  try {
    const thumb = url.pathname.match(/^\/api\/history\/([^/]+)\/thumbnail$/);
    if (req.method === "GET" && thumb) return await handleThumbnail(res, thumb[1]);

    const control = url.pathname.match(/^\/api\/control\/([a-z]+)$/);
    if (control) {
      if (req.method !== "POST") return sendJson(res, 405, { error: "Nur POST" });
      if (!CONTROL_ACTIONS.includes(control[1])) return sendJson(res, 404, { error: "Unbekannte Steuerung" });
      const body = await readJsonBody(req);
      return sendJson(res, 200, await controls.run(control[1], body));
    }

    const handler = routes[`${req.method} ${url.pathname}`];
    if (!handler) return sendJson(res, 404, { error: "Unbekannter Pfad" });
    await handler(req, res, url);
  } catch (err) {
    console.warn(`[http] ${req.method} ${url.pathname}:`, err.message);
    if (!res.headersSent) sendJson(res, err instanceof ControlError ? err.status : 502, { error: err.message });
    else res.end();
  }
});

server.listen(config.port, () => {
  console.log(`[http] Server läuft auf Port ${config.port}`);
  console.log(`[http] Erlaubte Netze: ${config.allowedNetworks.join(", ")}`);
  console.log(`[http] Token steht in ${CONFIG_PATH}`);
});

printer.start();

function shutdown() {
  printer.stop();
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 2000).unref();
}
process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
