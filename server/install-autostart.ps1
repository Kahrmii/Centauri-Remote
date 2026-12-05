# Registers the Centauri Remote server as a scheduled task that starts it automatically,
# hidden and without a window, and restarts it if it crashes.
#
#   powershell -ExecutionPolicy Bypass -File .\install-autostart.ps1   (from the server folder)
#
# - As administrator: the server starts at boot, even before anyone signs in.
# - Without admin rights: the server starts when you sign in to Windows.
# Run it again as administrator at any time to switch to start-at-boot.
#
# Remove:
#   Unregister-ScheduledTask -TaskName CentauriRemote -Confirm:$false

$ErrorActionPreference = "Stop"
$taskName = "CentauriRemote"
$serverDir = $PSScriptRoot
$node = (Get-Command node).Source
$logDir = Join-Path $serverDir "logs"
New-Item -ItemType Directory -Force $logDir | Out-Null

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$isAdmin = ([Security.Principal.WindowsPrincipal]$identity).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
$user = $identity.Name

$command = "`"$node`" src\server.js >> logs\server.log 2>&1"
if ($isAdmin) {
    # S4U runs in session 0: no window, no stored password.
    $action = New-ScheduledTaskAction -Execute "cmd.exe" -Argument "/c `"$command`"" -WorkingDirectory $serverDir
    $trigger = New-ScheduledTaskTrigger -AtStartup
    $principal = New-ScheduledTaskPrincipal -UserId $user -LogonType S4U -RunLevel Limited
    $mode = "at boot (before sign-in)"
} else {
    # Runs in the signed-in session; conhost --headless keeps the console window hidden.
    $action = New-ScheduledTaskAction -Execute "conhost.exe" -Argument "--headless cmd.exe /c `"$command`"" -WorkingDirectory $serverDir
    $trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
    $principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
    $mode = "when $user signs in"
}
$trigger.Delay = "PT30S" # let the network and Tailscale come up first

$settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) `
    -StartWhenAvailable -MultipleInstances IgnoreNew

Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger `
    -Settings $settings -Principal $principal -Force | Out-Null
Start-ScheduledTask -TaskName $taskName

Write-Host "Task '$taskName' registered: starts $mode. Started now as well."
Write-Host "Log: $logDir\server.log"
