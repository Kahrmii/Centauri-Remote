# Centauri Remote

Steuerung und Überwachung des **Elegoo Centauri Carbon** von unterwegs.
Der PC dient als Server, das Handy verbindet sich über **Tailscale**. Kein Port ist öffentlich offen.

```
Android-App ──Tailscale──► PC-Server (Node.js, Port 8790) ──LAN──► Centauri Carbon (SDCP, LAN)
```

## Stand: Phase 3

- Live-Status: Zustand, Fortschritt, Schicht, Restzeit und Fertig-Uhrzeit, Temperaturen, Lüfter, Licht, Canvas
- Kamera-Livebild (startet erst auf Antippen, 5 Bilder/s, um mobile Daten zu sparen)
- Steuerung: Pausieren, Fortsetzen, Abbrechen (mit Bestätigung), Licht, Geschwindigkeitsstufe,
  Zieltemperaturen (Düse/Bett, Vorheiz-Knöpfe PLA/PETG), Lüfter
- Dateien: Liste der Dateien auf dem Drucker und im PC-Ordner, Upload vom Handy,
  Senden aus dem PC-Ordner, Druckstart mit Zuordnung der Farben zu den Canvas-Fächern
  (Vorschlag nach ähnlichster Farbe), Bett nivellieren, Plattentyp, Zeitraffer
- Server: Druckverlauf mit Vorschaubildern (API vorhanden, noch nicht in der App)

Geplant: Phase 4 Zeitraffer.

### PC-Ordner

Der Server zeigt `.gcode`-Dateien aus `gcodeFolder` an (Standard: `Dokumente\Centauri-Druckdateien`,
wird beim Start angelegt). Im Slicer „G-Code exportieren“ und dort ablegen – dann lässt sich die Datei
von unterwegs an den Drucker schicken und starten. Vorschaubild, Farben und Druckzeit liest der Server
aus den Slicer-Kommentaren im G-Code.

### Erprobte und unerprobte Steuerungen

Unerprobte Steuerungen sind **nur im Leerlauf** erlaubt. Stürzt der Druckerdienst bei einem davon ab,
geht so kein laufender Druck verloren. Ist eine Steuerung auf dem eigenen Drucker getestet, wird sie in
`server/config.json` freigegeben:

```json
"verifiedControls": ["pause", "resume", "stop", "light", "speed", "fan", "temperature"]
```

Standard: `pause`, `resume`, `stop`, `light`. Pause, Weiter und Stopp sind SDCP-Standardbefehle.
Licht ist während eines Drucks auf diesem Drucker erprobt (04.12.2026).

Weitere Namen für diese Liste aus Phase 3: `fileDetail` (Dateidetails/Vorschaubild, Cmd 260),
`canvas` (Canvas-Fächer, Cmd 324), `upload` (Datei an den Drucker übertragen). Der Druckstart
(Cmd 128) geht ohnehin nur im Leerlauf.

Weitere Schutzregeln (`server/src/controls.js`):
- jeder Befehl wird gegen den aktuellen Druckerzustand geprüft (z. B. „Fortsetzen“ nur, wenn pausiert)
- Werte werden streng geprüft: Düse 0–300 °C, Bett 0–110 °C, Lüfter 0–100 %, Tempo nur 50/100/130/160 %
- Abbrechen braucht `{"confirm":"stop"}`
- Steuerbefehle gehen nacheinander raus, mit mindestens 1 s Abstand

## Server (`server/`)

Benötigt Node.js ≥ 22 und hat keine weiteren Abhängigkeiten.

```powershell
cd E:\VSC\centauri-remote\server
npm start
```

- Der Drucker wird per UDP-Discovery gefunden. Alternativ `printerIp` in `config.json` setzen.
- Beim ersten Start wird `config.json` mit einem zufälligen **Token** angelegt. Die App braucht dieses Token.
- Zugriff nur aus `allowedNetworks` (Standard: Tailscale `100.64.0.0/10` und dieser PC) **und** nur mit Token.
- An den Drucker gehen ausschließlich freigegebene SDCP-Befehle (`READ_ONLY_COMMANDS` in `src/sdcp.js`).
  Unbekannte Befehle können den Druckerdienst abstürzen lassen und einen laufenden Druck abbrechen.
- Autostart beim Hochfahren: `install-autostart.ps1` als Administrator ausführen.
- Tests: `npm test`

### API (alle Aufrufe außer `/api/health` mit `Authorization: Bearer <token>`)

| Pfad | Inhalt |
|---|---|
| `GET /api/health` | Lebenszeichen |
| `GET /api/status` | Drucker-Info und normalisierter Status |
| `GET /api/events` | Live-Status als Server-Sent Events |
| `GET /api/camera?fps=5` | MJPEG-Livebild (ein Kamera-Platz am Drucker für alle Zuschauer) |
| `GET /api/camera/snapshot` | Einzelbild (JPEG) |
| `GET /api/files` | Dateien im Druckerspeicher |
| `GET /api/history?limit=20` | Druckverlauf |
| `GET /api/history/<taskId>/thumbnail` | Vorschaubild eines Drucks |
| `POST /api/control/pause` · `resume` | Pausieren / Fortsetzen |
| `POST /api/control/stop` | Abbrechen, Body `{"confirm":"stop"}` |
| `POST /api/control/light` | `{"on": true}` |
| `POST /api/control/speed` | `{"pct": 50\|100\|130\|160}` |
| `POST /api/control/fan` | `{"fan": "model"\|"auxiliary"\|"chamber", "pct": 0–100}` |
| `POST /api/control/temperature` | `{"nozzle": 210, "bed": 60}` (einzeln oder zusammen) |
| `GET /api/files/detail?name=` | Druckzeit, Gewicht, Schichten, Farben im G-Code |
| `GET /api/files/thumbnail?name=` | Vorschaubild einer Datei auf dem Drucker |
| `POST /api/files/upload?name=x.gcode` | Dateiinhalt roh im Body; der Server schickt die Datei danach an den Drucker |
| `GET /api/canvas` | Canvas-Fächer mit Farbe, Material, gefüllt ja/nein |
| `GET /api/transfer` | Stand der laufenden Übertragung (auch im Live-Status als `transfer`) |
| `GET /api/pcfiles` · `/api/pcfiles/info?name=` · `/api/pcfiles/thumbnail?name=` | PC-Ordner |
| `POST /api/pcfiles/send` | `{"name": "x.gcode"}` – Datei aus dem PC-Ordner an den Drucker |
| `POST /api/print/start` | `{"name","confirm":"start","bedLeveling","plate":"textured"\|"smooth","timelapse","slots":[Fach je Farbe]}` |

## Android-App (`android/`)

Bauen (JDK 21):

```powershell
cd E:\VSC\centauri-remote\android
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.11"
.\gradlew.bat assembleDebug
```

Die APK liegt dann unter `android/app/build/outputs/apk/debug/app-debug.apk`.

Einrichtung in der App:
- **Server-Adresse:** `http://<Tailscale-IP des PCs>:8790` (steht in der Tailscale-App bzw. `tailscale ip -4`)
- **Token:** aus `server/config.json`
- Auf dem Handy muss Tailscale eingeschaltet sein.

## Protokoll-Notizen (Centauri Carbon, FW V1.4.49)

- WebSocket `ws://<drucker>:3030/websocket`, Discovery `M99999` per UDP an Port 3000
- Kamera: `http://<drucker>:3031/video` (MJPEG, max. 4 gleichzeitige Zuschauer)
- `PrintInfo.Status` bleibt während des ganzen Drucks oft auf `20` („Vorheizen abgeschlossen“) stehen.
  Ob gedruckt wird, steht in `CurrentStatus` (`1`).
- `CurrentTicks` und `TotalTicks` sind Sekunden.
- Die eingebaute Weboberfläche (`http://<drucker>/`) ist die Vorlage für Phase 3:
  - Upload: `POST http://<drucker>:80/uploadFile/upload`, Teile zu 1 MB; Felder `TotalSize`, `Uuid`
    (gleich für alle Teile), `Offset` (Byte-Position), `Check` = `1`, `S-File-MD5` (ganze Datei), `File`.
  - Cmd 260 `{Url:"/local/<name>"}` → `FileInfo` mit `Thumbnail`, `EstTime`, `EstWeight`, `TotalLayers`, `ColorMapping`.
  - Cmd 324 `{}` → `canvas_list[0].tray_list[]` mit `tray_id` (ab 0, angezeigt als A1–A4), `filament_color`,
    `filament_name`, `filament_type`, `status` (0 = leer).
  - Cmd 128 `{Filename:"/local/<name>", StartLayer:0, Calibration_switch, PrintPlatformType (0 strukturiert,
    1 glatt), Tlp_Switch, slot_map}`; `slot_map` = `[{t: Farbnummer, canvas_id: 0, tray_id}]` bei Canvas, sonst `[]`.
