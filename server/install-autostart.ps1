# Richtet den Centauri-Remote-Server als geplante Aufgabe ein:
# startet beim Hochfahren (auch ohne Anmeldung), unsichtbar, und wird bei Absturz neu gestartet.
# Ausführen in einer PowerShell als Administrator:
#   powershell -ExecutionPolicy Bypass -File E:\VSC\centauri-remote\server\install-autostart.ps1
# Entfernen:
#   Unregister-ScheduledTask -TaskName CentauriRemote -Confirm:$false

$ErrorActionPreference = "Stop"
$serverDir = $PSScriptRoot
$node = (Get-Command node).Source
$logDir = Join-Path $serverDir "logs"
New-Item -ItemType Directory -Force $logDir | Out-Null

$action = New-ScheduledTaskAction `
    -Execute "cmd.exe" `
    -Argument "/c `"`"$node`" src\server.js >> logs\server.log 2>&1`"" `
    -WorkingDirectory $serverDir

$trigger = New-ScheduledTaskTrigger -AtStartup
$trigger.Delay = "PT30S" # Netzwerk und Tailscale erst hochkommen lassen

$settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) `
    -StartWhenAvailable

# S4U: läuft im Hintergrund ohne Fenster und ohne gespeichertes Passwort.
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType S4U -RunLevel Limited

Register-ScheduledTask -TaskName "CentauriRemote" -Action $action -Trigger $trigger `
    -Settings $settings -Principal $principal -Force | Out-Null
Start-ScheduledTask -TaskName "CentauriRemote"

Write-Host "Aufgabe 'CentauriRemote' eingerichtet und gestartet. Log: $logDir\server.log"
