# Pre-flight check for the shared Windows agents.
#
# 1. Stops Liberty servers left behind by an earlier ci.maven run. Only processes whose command
#    line points into a Liberty install under a target\it directory (...\target\it or \target\it-<group>\...\wlp\bin\tools\...)
#    are touched, so the Jenkins agent and other jobs' Java processes are never stopped.
#    Servers started by dev-it from a temp directory are not covered.
# 2. Fails fast if one of the ports the integration tests use is still in use, so a port
#    clash shows up here and not as a 404 deep inside an IT.

# -Ports is a comma separated list (a plain string, so it survives powershell -File from cmd). The pipeline
# passes every port the parallel IT groups will bind; the default is the single-group set.
param(
    [string]$Ports = '9080,9443,7777'
)

$ErrorActionPreference = 'Stop'

# Not named $ports: PowerShell variable names are case-insensitive, so that would be the [string] $Ports parameter.
$portList = @($Ports -split ',' | Where-Object { $_.Trim() } | ForEach-Object { [int]$_.Trim() })

$stray = Get-CimInstance Win32_Process | Where-Object {
    $_.CommandLine -and
    $_.CommandLine -like '*\target\it*\*' -and
    $_.CommandLine -like '*\wlp\bin\tools\*'
}

foreach ($process in $stray) {
    Write-Host "Stopping stray Liberty process $($process.ProcessId): $($process.CommandLine)"
    Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue
}

if ($stray) {
    Start-Sleep -Seconds 5
}

$busy = @(Get-NetTCPConnection -State Listen -LocalPort $portList -ErrorAction SilentlyContinue)

if ($busy.Count -gt 0) {
    foreach ($connection in $busy) {
        $owner = Get-Process -Id $connection.OwningProcess -ErrorAction SilentlyContinue
        Write-Host "Port $($connection.LocalPort) is in use by PID $($connection.OwningProcess) ($($owner.ProcessName))"
    }
    Write-Host 'ERROR: required test ports are not free on this agent.'
    exit 1
}

Write-Host "Ports $($portList -join ', ') are free."
