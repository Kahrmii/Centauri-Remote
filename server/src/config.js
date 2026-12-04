import { randomBytes } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
export const CONFIG_PATH = process.env.CENTAURI_CONFIG ?? join(ROOT, "config.json");

const DEFAULTS = {
  port: 8790,
  // Leer = Drucker per UDP-Discovery im LAN suchen.
  printerIp: "",
  // Lokale LAN-Adresse, über die der Broadcast rausgeht (leer = automatisch).
  lanInterfaceIp: "",
  // Erlaubte Client-Netze. Standard: nur Tailscale (100.64.0.0/10) und dieser PC selbst.
  allowedNetworks: ["100.64.0.0/10", "127.0.0.0/8", "::1/128"],
  token: "",
  // PC-Ordner mit G-Code-Dateien, die die App an den Drucker schicken kann (z. B. Slicer-Export).
  gcodeFolder: join(homedir(), "Documents", "Centauri-Druckdateien"),
  // Größte Datei, die die App hochladen darf.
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
    console.log(`[config] Neues Zugriffs-Token erzeugt und in ${CONFIG_PATH} gespeichert.`);
  }
  return config;
}
