<#
.SYNOPSIS
Starts the WSL2 Docker engine used by backend Testcontainers runs.

.DESCRIPTION
Docker Desktop is not installed on this host. The Docker engine lives in the
WSL2 distro `CodexDocker` and is exposed to Windows on 127.0.0.1:2375 by the
distro's /usr/local/sbin/start-docker script (dockerd unix socket + socat).

WSL stops a distro when its last process exits, which also stops dockerd. This
script starts the init script, keeps the distro alive with a hidden
`sleep infinity` process, waits for the Docker API, and sets DOCKER_HOST for the
current PowerShell session.

Dot-source it to keep the environment variable:
  . .\scripts\test\start-docker-wsl.ps1
  dotnet test backend\tests\Trip.Tests\Trip.Tests.csproj -c Release

.PARAMETER Distro
WSL distro that runs Docker. Defaults to CodexDocker.

.PARAMETER Port
TCP port exposed by the distro. Defaults to 2375.

.PARAMETER TimeoutSeconds
How long to wait for the API. Defaults to 120.
#>
[CmdletBinding()]
param(
    [string]$Distro = 'CodexDocker',
    [int]$Port = 2375,
    [int]$TimeoutSeconds = 120
)

$ErrorActionPreference = 'Stop'

$registered = @((wsl.exe -l -q) -replace "`0", '') | Where-Object { $_.Trim() }
if ($registered -notcontains $Distro) {
    throw "WSL distro '$Distro' is not registered. Registered: $($registered -join ', ')"
}

# Runs on every call and is idempotent. Fails clearly when the distro was
# registered without the Docker init script (for example a stock Ubuntu).
& wsl.exe -d $Distro -e /usr/local/sbin/start-docker
if ($LASTEXITCODE -ne 0) {
    throw "Cannot start Docker in '$Distro'. Expected /usr/local/sbin/start-docker."
}

# Hold the distro open; otherwise dockerd dies when this command's session ends.
# Check inside the distro because Windows-side command lines are not always
# visible to a non-elevated caller (Get-CimInstance returns null CommandLine).
& wsl.exe -d $Distro -e pgrep -f 'sleep infinity' *> $null
if ($LASTEXITCODE -ne 0) {
    Start-Process -FilePath 'wsl.exe' `
        -ArgumentList @('-d', $Distro, '-e', 'sleep', 'infinity') `
        -WindowStyle Hidden | Out-Null
}

$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
$api = "http://127.0.0.1:$Port/_ping"
while ((Get-Date) -lt $deadline) {
    try {
        $reply = Invoke-RestMethod -Uri $api -TimeoutSec 5
        if ($reply -eq 'OK') { break }
    }
    catch {
        Start-Sleep -Seconds 2
    }
}

if ((Get-Date) -ge $deadline) {
    throw "Docker API did not answer at $api within $TimeoutSeconds seconds. See /var/log/dockerd.log in '$Distro'."
}

$env:DOCKER_HOST = "tcp://127.0.0.1:$Port"
Write-Host "DOCKER_HOST=$env:DOCKER_HOST (distro $Distro)"
