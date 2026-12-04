# Registers the Centauri Remote server as a scheduled task:
# starts at boot (even without sign-in), hidden, and is restarted if it crashes.
# Run in PowerShell as administrator:
#   powershell -ExecutionPolicy Bypass -File .\install-autostart.ps1   (from the server folder)
# Remove:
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
$trigger.Delay = "PT30S" # let the network and Tailscale come up first

$settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) `
    -StartWhenAvailable

# S4U: runs in the background without a window and without a stored password.
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType S4U -RunLevel Limited

Register-ScheduledTask -TaskName "CentauriRemote" -Action $action -Trigger $trigger `
    -Settings $settings -Principal $principal -Force | Out-Null
Start-ScheduledTask -TaskName "CentauriRemote"

Write-Host "Task 'CentauriRemote' registered and started. Log: $logDir\server.log"
