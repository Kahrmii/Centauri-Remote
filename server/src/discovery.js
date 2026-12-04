import dgram from "node:dgram";
import os from "node:os";

/** All IPv4 LAN addresses of this PC (excluding loopback, Tailscale, link-local). */
function lanAddresses() {
  const result = [];
  for (const [name, list] of Object.entries(os.networkInterfaces())) {
    for (const a of list ?? []) {
      if (a.family !== "IPv4" || a.internal) continue;
      if (a.address.startsWith("169.254.") || a.address.startsWith("100.")) continue;
      if (/vEthernet|VMware|VirtualBox|Tailscale/i.test(name)) continue;
      result.push({ address: a.address, netmask: a.netmask });
    }
  }
  return result;
}

function broadcastOf(address, netmask) {
  const a = address.split(".").map(Number);
  const m = netmask.split(".").map(Number);
  return a.map((octet, i) => (octet & m[i]) | (~m[i] & 255)).join(".");
}

/**
 * Finds Centauri printers via SDCP discovery ("M99999" to UDP 3000).
 * Returns the printers' replies (Data object with MainboardIP, MainboardID, ...).
 */
export async function discoverPrinters({ interfaceIp = "", timeoutMs = 3000 } = {}) {
  const targets = interfaceIp
    ? lanAddresses().filter((a) => a.address === interfaceIp)
    : lanAddresses();
  if (interfaceIp && targets.length === 0) targets.push({ address: interfaceIp, netmask: "255.255.255.0" });

  const found = new Map();
  await Promise.all(
    targets.map(
      ({ address, netmask }) =>
        new Promise((resolve) => {
          const socket = dgram.createSocket("udp4");
          socket.on("error", () => { socket.close(); resolve(); });
          socket.on("message", (msg) => {
            try {
              const data = JSON.parse(msg.toString()).Data;
              if (data?.MainboardIP) found.set(data.MainboardID ?? data.MainboardIP, data);
            } catch { /* not an SDCP reply */ }
          });
          socket.bind(0, address, () => {
            socket.setBroadcast(true);
            socket.send("M99999", 3000, broadcastOf(address, netmask));
          });
          setTimeout(() => { socket.close(); resolve(); }, timeoutMs);
        }),
    ),
  );
  return [...found.values()];
}
