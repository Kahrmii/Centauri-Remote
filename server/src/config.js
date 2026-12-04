import { randomBytes } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
export const CONFIG_PATH = process.env.CENTAURI_CONFIG ?? join(ROOT, "config.json");

const DEFAULTS = {
  port: 8790,
  // Empty = find the printer via UDP discovery on the LAN.
  printerIp: "",
  // Local LAN address the discovery broadcast is sent from (empty = automatic).
  lanInterfaceIp: "",
  // Allowed client networks. Default: Tailscale only (100.64.0.0/10) and this PC itself.
  allowedNetworks: ["100.64.0.0/10", "127.0.0.0/8", "::1/128"],
  token: "",
  // PC folder with G-code files the app can send to the printer (e.g. slicer export).
  gcodeFolder: join(homedir(), "Documents", "Centauri-Prints"),
  // Largest file the app may upload.
  maxUploadMb: 512,
};

export function loadConfig() {
  let fileConfig = {};
  if (existsSync(CONFIG_PATH)) {
    fileConfig = JSON.parse(readFileSync(CONFIG_PATH, "utf8"));
  }
  const config = { ...DEFAULTS, ...fileConfig };

  if (!config.token) {
    config.token = randomBytes(24).toString("base64url");
    writeFileSync(CONFIG_PATH, JSON.stringify(config, null, 2) + "\n");
    console.log(`[config] Generated a new access token and saved it to ${CONFIG_PATH}.`);
  }
  return config;
}
