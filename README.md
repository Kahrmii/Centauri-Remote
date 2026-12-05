# Centauri Remote

Control and monitor an **Elegoo Centauri Carbon** from anywhere.
A PC acts as the server and the phone connects through **Tailscale**. No port is exposed to the internet.

```
Android app ──Tailscale──► PC server (Node.js, port 8790) ──LAN──► Centauri Carbon (SDCP)
```

## Status: Phase 3

- Live status: state, progress, layer, remaining time and finish time, temperatures, fans, light, Canvas
- Live camera image (only starts when tapped, 5 frames/s to save mobile data)
- Controls: pause, resume, stop (with confirmation), light, speed level,
  target temperatures (nozzle/bed, PLA/PETG preheat buttons), fans
- Files: files on the printer and in the PC folder, upload from the phone,
  send from the PC folder, print start with mapping of colors to Canvas trays
  (suggests the tray the slicer assigned, otherwise the closest color), bed leveling, plate type, timelapse
- Server: print history with thumbnails (API only, not in the app yet)

Planned: Phase 4, timelapse download.

### PC folder

The server lists `.gcode` files from `gcodeFolder` (default: `Documents\Centauri-Prints`, created on
start). Use "Export G-code" in the slicer and save the file there – you can then send it to the printer
and start it from anywhere. The server reads thumbnail, colors and print time from the slicer comments
in the G-code.

### Printer check

Before a file goes to the printer (PC folder or upload from the phone), the server reads which printer
it was sliced for (`; printer_model = …` from Orca/Elegoo/Bambu/Prusa, `;TARGET_MACHINE.NAME:` from Cura,
otherwise `; printer_settings_id`) and compares it with the model the printer reports. Only the exact
model fits – "Centauri Carbon 2" or "Centauri" do not. On a mismatch the app warns and sends the file
only after "Send anyway"; a phone upload is kept on the PC for 10 minutes, so it is not uploaded twice.
Files that name no printer pass. Files that are already on the printer cannot be checked.

### Tested and untested controls

Untested controls are **only allowed while the printer is idle**. If the printer service crashes on one
of them, no running print is lost. Once a control has been tested on your own printer, enable it in
`server/config.json`:

```json
"verifiedControls": ["pause", "resume", "stop", "light", "speed", "fan", "temperature"]
```

Default: `pause`, `resume`, `stop`, `light`. Pause, resume and stop are standard SDCP commands.
Tested during a print on FW V1.4.49: light, pause, resume, speed, fans (auxiliary, chamber) and print start
with Canvas mapping (Cmd 128). Temperature changes are still untested.

More names for this list since Phase 3: `fileDetail` (file details/thumbnail, Cmd 260),
`canvas` (Canvas trays, Cmd 324), `upload` (transfer a file to the printer). All three were tested
while idle on FW V1.4.49 (upload also with several 1 MB chunks). Starting a print (Cmd 128) is only
possible while idle anyway.

Further safeguards (`server/src/controls.js`):
- every command is checked against the current printer state (e.g. "resume" only when paused)
- values are checked strictly: nozzle 0–300 °C, bed 0–110 °C, fans 0–100 %, speed only 50/100/130/160 %
- stopping requires `{"confirm":"stop"}`
- control commands are sent one at a time, at least 1 s apart

## Server (`server/`)

Requires Node.js ≥ 22 and has no other dependencies.

```powershell
cd server
npm start
```

- The printer is found via UDP discovery. Alternatively set `printerIp` in `config.json`.
- On first start, `config.json` is created with a random **token**. The app needs this token.
- Access only from `allowedNetworks` (default: Tailscale `100.64.0.0/10` and this PC) **and** only with the token.
- Only allowed SDCP commands are ever sent to the printer (`READ_ONLY_COMMANDS` in `src/sdcp.js`).
  Unknown commands can crash the printer service and abort a running print.
- Autostart: run `powershell -ExecutionPolicy Bypass -File .\install-autostart.ps1` in `server/`.
  It registers the scheduled task `CentauriRemote` (hidden, restarted after a crash, log in `server/logs/`).
  As administrator the server starts at boot, even before sign-in; without admin rights it starts when you sign in.
- Tests: `npm test`

### API (every call except `/api/health` needs `Authorization: Bearer <token>`)

| Path | Content |
|---|---|
| `GET /api/health` | Health check |
| `GET /api/status` | Printer info and normalized status |
| `GET /api/events` | Live status as server-sent events |
| `GET /api/camera?fps=5` | MJPEG live image (one printer camera slot shared by all viewers) |
| `GET /api/camera/snapshot` | Single frame (JPEG) |
| `GET /api/files` | Files in the printer's storage |
| `GET /api/history?limit=20` | Print history |
| `GET /api/history/<taskId>/thumbnail` | Thumbnail of a print |
| `POST /api/control/pause` · `resume` | Pause / resume |
| `POST /api/control/stop` | Stop, body `{"confirm":"stop"}` |
| `POST /api/control/light` | `{"on": true}` |
| `POST /api/control/speed` | `{"pct": 50\|100\|130\|160}` |
| `POST /api/control/fan` | `{"fan": "model"\|"auxiliary"\|"chamber", "pct": 0–100}` |
| `POST /api/control/temperature` | `{"nozzle": 210, "bed": 60}` (either or both) |
| `GET /api/files/detail?name=` | Print time, weight, layers, colors in the G-code |
| `GET /api/files/thumbnail?name=` | Thumbnail of a file on the printer |
| `POST /api/files/upload?name=x.gcode` | Raw file content in the body; the server then sends the file to the printer. 409 with `code: "printer_mismatch"` and `uploadId` if it was sliced for another printer (`&force=1` skips the check) |
| `POST /api/files/upload/confirm` | `{"uploadId": "…"}` – send a held upload anyway |
| `GET /api/canvas` | Canvas trays with color, material, loaded yes/no |
| `GET /api/transfer` | State of the running transfer (also in the live status as `transfer`) |
| `GET /api/pcfiles` · `/api/pcfiles/info?name=` · `/api/pcfiles/thumbnail?name=` | PC folder |
| `POST /api/pcfiles/send` | `{"name": "x.gcode", "force": false}` – send a file from the PC folder to the printer (409 `printer_mismatch` unless `force`) |
| `POST /api/print/start` | `{"name","confirm":"start","bedLeveling","plate":"textured"\|"smooth","timelapse","slots":[tray per color]}` |

## Android app (`android/`)

Build (JDK 21):

```powershell
cd android
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.11"
.\gradlew.bat assembleDebug
```

The APK is then at `android/app/build/outputs/apk/debug/app-debug.apk`.

Setup in the app:
- **Server address:** `http://<Tailscale IP of the PC>:8790` (shown in the Tailscale app or by `tailscale ip -4`)
- **Token:** from `server/config.json`
- Tailscale must be switched on on the phone.

## Protocol notes (Centauri Carbon, FW V1.4.49)

- WebSocket `ws://<printer>:3030/websocket`, discovery `M99999` via UDP to port 3000
- Camera: `http://<printer>:3031/video` (MJPEG, max. 4 simultaneous viewers)
- `PrintInfo.Status` often stays at `20` ("preheating completed") for the whole print.
  Whether it is printing is in `CurrentStatus` (`1`).
- `CurrentTicks` and `TotalTicks` are seconds.
- The built-in web interface (`http://<printer>/`) is the reference for Phase 3:
  - Upload: `POST http://<printer>:80/uploadFile/upload`, 1 MB chunks; fields `TotalSize`, `Uuid`
    (same for all chunks), `Offset` (byte position), `Check` = `1`, `S-File-MD5` (whole file), `File`.
  - Cmd 260 `{Url:"/local/<name>"}` → `FileInfo` with `Thumbnail`, `EstTime`, `EstWeight`, `TotalLayers`, `ColorMapping`.
  - Cmd 324 `{}` → `canvas_list[0].tray_list[]` with `tray_id` (from 0, shown as A1–A4), `filament_color`,
    `filament_name`, `filament_type`, `status` (0 = empty).
  - Cmd 128 `{Filename:"/local/<name>", StartLayer:0, Calibration_switch, PrintPlatformType (0 textured,
    1 smooth), Tlp_Switch, slot_map}`; `slot_map` = `[{t: color index, canvas_id: 0, tray_id}]` with Canvas, otherwise `[]`.
