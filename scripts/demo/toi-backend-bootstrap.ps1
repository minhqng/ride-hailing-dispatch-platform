# TỚI v2 backend demo - one-command Windows bootstrap.
#
# Starts/verifies the local integration compose stack, applies the 300-second
# offer TTL for the demo, seeds a Driver row, recovers a real Driver session,
# goes online near Ho Hoan Kiem, reverse-forwards the gateway/identity ports,
# builds/installs one debug APK on both devices and launches ToiDemoActivity.
#
# LOCAL DEMO ONLY. It does not change app/backend/compose source, does not use
# production credentials and never prints JWTs. Tokens live in memory (and a
# short-lived service-token env file outside the repo) and are deleted on exit.
#
# Examples:
#   pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1
#   pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1 -Role Rider
#   pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1 -WhatIf
#   pwsh -NoProfile -File scripts/demo/toi-backend-bootstrap.ps1 -Reset
#
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'Medium')]
param(
    [string]$RiderSerial = 'fa9ccb21',
    [string]$DriverSerial = 'R83Y203JYNV',
    [ValidateSet('Both', 'Rider', 'Driver')]
    [string]$Role = 'Both',
    [string]$DriverId = 'driver-demo',
    [string]$RiderSubject = 'rider-demo',
    [ValidateRange(1, 10080)]
    [int]$TokenMinutes = 10080,
    [ValidateRange(500, 50000)]
    [int]$MatchingRadiusMeters = 20000,
    [string]$WslDistro = 'CodexDocker',
    [string]$ProjectName = 'ride-hailing-mobile-integration',
    [string]$GatewayBaseUrl = 'http://127.0.0.1:8090/',
    [string]$IdentityBaseUrl = 'http://127.0.0.1:8081/',
    [string]$AdbPath = '',
    [switch]$Reset,
    [switch]$SkipBuild,
    [switch]$SkipInstall,
    [switch]$NoLaunch
)

$ErrorActionPreference = 'Stop'

$script:WhatIf = [bool]$WhatIfPreference
$script:ExitCode = 0
$script:TempDir = $null
$script:Secrets = @()
$script:ReverseWarnings = @()
$script:ProjectName = $ProjectName
$script:WslDistro = $WslDistro
$script:DriverId = $DriverId
$script:RiderSubject = $RiderSubject
$script:TokenMinutes = $TokenMinutes
$script:TokenLifetimeText = if ($TokenMinutes -ge 1440) {
    "{0:0.#} days" -f ($TokenMinutes / 1440.0)
} else {
    "$TokenMinutes min"
}
$script:RiderSerial = $RiderSerial
$script:DriverSerial = $DriverSerial
$script:GatewayUrl = $GatewayBaseUrl.TrimEnd('/')
$script:IdentityUrl = $IdentityBaseUrl.TrimEnd('/')
$script:DriverToken = ''
$script:RiderToken = ''
$script:DriverEpoch = 0L
$script:DriverSessionId = ''

function Write-Step {
    param([string]$Message)
    Write-Host "==> $Message" -ForegroundColor Cyan
}

function Write-Ok {
    param([string]$Message)
    Write-Host "OK  $Message" -ForegroundColor Green
}

function Write-Warn {
    param([string]$Message)
    Write-Host "WARN $Message" -ForegroundColor Yellow
}

function Fail {
    param([string]$Message)
    throw $Message
}

function Protect-Output {
    param([string]$Text)
    if ([string]::IsNullOrEmpty($Text)) { return $Text }
    foreach ($secret in $script:Secrets) {
        if (-not [string]::IsNullOrEmpty($secret)) {
            $Text = $Text.Replace($secret, '<redacted>')
        }
    }
    return [regex]::Replace(
        $Text,
        '[A-Za-z0-9_-]{16,}\.[A-Za-z0-9_-]{16,}\.[A-Za-z0-9_-]{16,}',
        '<redacted>')
}

function Invoke-Checked {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$ArgumentList = @(),
        [Parameter(Mandatory = $true)][string]$Label,
        [switch]$AllowFailure
    )
    $output = & $FilePath @ArgumentList 2>&1
    $code = $LASTEXITCODE
    $text = (@($output) | ForEach-Object { "$_" }) -join "`n"
    $text = Protect-Output $text
    if ($code -ne 0 -and -not $AllowFailure) {
        throw "$Label failed (exit $code).`n$text"
    }
    return [pscustomobject]@{ ExitCode = $code; Output = $text }
}

function ConvertTo-WslPath {
    param([Parameter(Mandatory = $true)][string]$WindowsPath)
    $full = [IO.Path]::GetFullPath($WindowsPath)
    $normalized = $full -replace '\\', '/'
    if ($normalized -match '^([A-Za-z]):/(.*)$') {
        $wslPath = "/mnt/$($matches[1].ToLowerInvariant())/$($matches[2])"
        if ($wslPath.Contains("'")) {
            Fail "Path contains a single quote and cannot be passed safely to WSL: $wslPath"
        }
        return $wslPath
    }
    Fail "Cannot convert '$WindowsPath' to a WSL path (expected a drive-letter path)."
}

function Read-DotEnv {
    param([Parameter(Mandatory = $true)][string]$Path)
    $map = @{}
    foreach ($line in Get-Content -LiteralPath $Path) {
        $trimmed = $line.Trim()
        if ($trimmed -eq '' -or $trimmed.StartsWith('#')) { continue }
        $index = $trimmed.IndexOf('=')
        if ($index -lt 1) { continue }
        $key = $trimmed.Substring(0, $index).Trim()
        $value = $trimmed.Substring($index + 1).Trim()
        if ($value.Length -ge 2 -and (
                ($value.StartsWith('"') -and $value.EndsWith('"')) -or
                ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        } else {
            $value = ($value -replace '\s+#.*$', '').Trim()
        }
        $map[$key] = $value
    }
    return $map
}

function Get-DotEnvValue {
    param($Map, [string]$Key, [string]$DefaultValue = '')
    if ($Map.ContainsKey($Key) -and -not [string]::IsNullOrWhiteSpace([string]$Map[$Key])) {
        return [string]$Map[$Key]
    }
    return $DefaultValue
}

function Test-Ready {
    param([string]$Url, [int]$TimeoutSeconds = 5)
    try {
        $response = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec $TimeoutSeconds
        return ([int]$response.StatusCode -eq 200)
    } catch {
        return $false
    }
}

function Wait-Ready {
    param([string]$Url, [string]$Name, [int]$Attempts = 60)
    for ($attempt = 1; $attempt -le $Attempts; $attempt++) {
        if (Test-Ready -Url $Url) {
            Write-Ok "$Name ready ($Url)"
            return
        }
        Start-Sleep -Seconds 2
    }
    Fail "$Name did not become ready at $Url after $($Attempts * 2) seconds."
}

function Resolve-Adb {
    param([string]$ExplicitPath)
    if (-not [string]::IsNullOrWhiteSpace($ExplicitPath)) {
        if (-not (Test-Path -LiteralPath $ExplicitPath)) {
            Fail "ADB was not found at '$ExplicitPath'."
        }
        return (Resolve-Path -LiteralPath $ExplicitPath).Path
    }
    $command = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }

    $candidates = @()
    if ($env:ANDROID_HOME) { $candidates += (Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe') }
    if ($env:ANDROID_SDK_ROOT) { $candidates += (Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe') }
    if ($env:LOCALAPPDATA) { $candidates += (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe') }
    $candidates += @('D:\platform-tools\adb.exe', 'C:\platform-tools\adb.exe')
    foreach ($candidate in $candidates) {
        if (Test-Path -LiteralPath $candidate) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }
    Fail "adb.exe was not found. Install Android platform-tools or pass -AdbPath <path> (for example D:\platform-tools\adb.exe)."
}

function Resolve-Python {
    $python = Get-Command python.exe -ErrorAction SilentlyContinue
    if ($python) { return [pscustomobject]@{ Path = $python.Source; Prefix = @() } }
    $py = Get-Command py.exe -ErrorAction SilentlyContinue
    if ($py) { return [pscustomobject]@{ Path = $py.Source; Prefix = @('-3') } }
    $python = Get-Command python -ErrorAction SilentlyContinue
    if ($python) { return [pscustomobject]@{ Path = $python.Source; Prefix = @() } }
    $py = Get-Command py -ErrorAction SilentlyContinue
    if ($py) { return [pscustomobject]@{ Path = $py.Source; Prefix = @('-3') } }
    Fail "Python 3 was not found on PATH; scripts/local-integration/mint-token.py needs it."
}

function New-Token {
    param(
        [Parameter(Mandatory = $true)]
        [ValidateSet('Rider', 'Driver', 'TripService', 'DriverService', 'MatchingService')]
        [string]$RoleName,
        [Parameter(Mandatory = $true)][string]$Subject,
        [int]$Minutes = 60,
        [long]$Epoch = -1,
        [string]$SessionId = ''
    )
    $mintArgs = @($script:MintScript, '--role', $RoleName, '--subject', $Subject, '--minutes', "$Minutes")
    if ($Epoch -ge 0) {
        if ([string]::IsNullOrWhiteSpace($SessionId)) {
            Fail "A Driver token requires the server-issued session id."
        }
        $mintArgs += @('--driver-session-epoch', "$Epoch", '--driver-session-id', $SessionId)
    }
    $pyPrefix = @($script:PythonPrefix)
    $raw = & $script:PythonExe @pyPrefix @mintArgs 2>&1
    $code = $LASTEXITCODE
    if ($code -ne 0) {
        $detail = Protect-Output ((@($raw) | ForEach-Object { "$_" }) -join "`n")
        Fail "Token mint failed for $RoleName/$Subject (exit $code).`n$detail"
    }
    $lines = @(@($raw) | ForEach-Object { "$_".Trim() } | Where-Object { $_ -ne '' })
    if ($lines.Count -eq 0) {
        Fail "Token mint returned no output for $RoleName/$Subject."
    }
    $token = [string]$lines[$lines.Count - 1]
    if (($token -split '\.').Count -ne 3) {
        Fail "Token mint returned an unexpected value for $RoleName/$Subject (not a JWT)."
    }
    $script:Secrets += $token
    return $token
}

function Invoke-JsonPost {
    param([string]$Uri, [string]$Token, [hashtable]$Body)
    try {
        $response = Invoke-WebRequest -Method Post -Uri $Uri `
            -Headers @{ Authorization = "Bearer $Token" } `
            -ContentType 'application/json' `
            -Body ($Body | ConvertTo-Json -Compress) `
            -TimeoutSec 30 -UseBasicParsing
        $parsed = $response.Content
        try { $parsed = $response.Content | ConvertFrom-Json } catch { }
        $projection = ''
        try {
            $headerValues = $response.Headers['X-Driver-Projection']
            if ($headerValues) { $projection = (@($headerValues) -join ',') }
        } catch { }
        return [pscustomobject]@{ Ok = $true; Status = [int]$response.StatusCode; Body = $parsed; Projection = $projection }
    } catch {
        $status = 0
        if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode }
        $detail = $_.ErrorDetails.Message
        if ([string]::IsNullOrWhiteSpace($detail)) { $detail = $_.Exception.Message }
        return [pscustomobject]@{ Ok = $false; Status = $status; Body = (Protect-Output $detail); Projection = '' }
    }
}

function Invoke-JsonGet {
    param([string]$Uri, [string]$Token)
    try {
        $response = Invoke-WebRequest -Method Get -Uri $Uri `
            -Headers @{ Authorization = "Bearer $Token" } `
            -TimeoutSec 30 -UseBasicParsing
        $parsed = $response.Content
        try { $parsed = $response.Content | ConvertFrom-Json } catch { }
        return [pscustomobject]@{ Ok = $true; Status = [int]$response.StatusCode; Body = $parsed }
    } catch {
        $status = 0
        if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode }
        $detail = $_.ErrorDetails.Message
        if ([string]::IsNullOrWhiteSpace($detail)) { $detail = $_.Exception.Message }
        return [pscustomobject]@{ Ok = $false; Status = $status; Body = (Protect-Output $detail) }
    }
}

function Invoke-WslBash {
    param([string]$BashScript, [string]$Label)
    return Invoke-Checked -FilePath $script:Wsl `
        -ArgumentList @('-d', $script:WslDistro, '-u', 'root', '--', 'bash', '-lc', $BashScript) `
        -Label $Label
}

function Get-RunningServices {
    $result = Invoke-Checked -FilePath $script:Docker `
        -ArgumentList @(
            'ps',
            '--filter', "label=com.docker.compose.project=$($script:ProjectName)",
            '--format', '{{.Label "com.docker.compose.service"}}'
        ) -Label 'docker ps'
    if ([string]::IsNullOrWhiteSpace($result.Output)) { return @() }
    return @($result.Output -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
}

function Get-ContainerId {
    param([string]$Service)
    $result = Invoke-Checked -FilePath $script:Docker `
        -ArgumentList @(
            'ps', '-q',
            '--filter', "label=com.docker.compose.project=$($script:ProjectName)",
            '--filter', "label=com.docker.compose.service=$Service"
        ) -Label "docker ps $Service"
    $ids = @($result.Output -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
    if ($ids.Count -eq 0) { return $null }
    return $ids[0]
}

function Get-ContainerEnv {
    param([string]$Service, [string]$Key)
    $id = Get-ContainerId -Service $Service
    if (-not $id) { return $null }
    $result = Invoke-Checked -FilePath $script:Docker `
        -ArgumentList @('inspect', '--format', '{{range .Config.Env}}{{println .}}{{end}}', $id) `
        -Label "docker inspect $Service"
    $prefix = "$Key="
    foreach ($line in ($result.Output -split "`r?`n")) {
        if ($line.StartsWith($prefix, [StringComparison]::Ordinal)) {
            return $line.Substring($prefix.Length)
        }
    }
    return $null
}

function Invoke-Psql {
    param([string]$Database, [string]$Sql, [string]$Label)
    # Windows docker.exe can drop `exec` stdout (exit 0, empty output).
    # Run psql through WSL where the daemon actually lives.
    $result = Invoke-Checked -FilePath 'wsl' `
        -ArgumentList @(
            '-d', $script:WslDistro, '-u', 'root', '--',
            'docker', 'exec', $script:PostgresId,
            'psql', '-U', 'postgres', '-d', $Database,
            '-q', '-A', '-t', '-F', '@@@', '-c', $Sql
        ) -Label $Label
    if ([string]::IsNullOrWhiteSpace($result.Output)) { return @() }
    return @($result.Output -split "`r?`n" | ForEach-Object { $_.TrimEnd() } | Where-Object { $_ -ne '' })
}

function Get-DriverRow {
    $sql = @"
SELECT status, version, session_epoch, COALESCE(lifecycle_session_id, ''), COALESCE(lifecycle_sequence_no, -1), COALESCE(lifecycle_message_id, ''), COALESCE(location_sequence_no, -1)
FROM drivers
WHERE driver_id = '$($script:DriverId)';
"@
    $lines = @(Invoke-Psql -Database $script:DriverDb -Sql $sql -Label 'read driver row')
    if ($lines.Count -eq 0) { return $null }
    $parts = @($lines[0] -split '@@@', 7)
    if ($parts.Count -ne 7) {
        Fail "Unexpected driver row shape for '$($script:DriverId)': '$($lines[0])'."
    }
    try {
        return [pscustomobject]@{
            Status             = [string]$parts[0]
            Version            = [int]$parts[1]
            Epoch              = [long]$parts[2]
            SessionId          = [string]$parts[3]
            LifecycleSeq       = [long]$parts[4]
            LifecycleMessageId = [string]$parts[5]
            LocationSeq        = [long]$parts[6]
        }
    } catch {
        Fail "Could not parse the driver row for '$($script:DriverId)'."
    }
}

function Get-DriverState {
    $response = Invoke-JsonGet -Uri "$($script:GatewayUrl)/driver/state" -Token $script:DriverToken
    if (-not $response.Ok) {
        Fail "GET /driver/state failed (HTTP $($response.Status)): $($response.Body)"
    }
    return $response.Body
}

function Send-GoOnline {
    param([long]$Sequence, [string]$MessageId)
    $body = @{
        deviceSessionId = $script:DriverSessionId
        sequenceNo      = $Sequence
        messageId       = $MessageId
        lat             = 21.0245
        lon             = 105.8490
        capturedAt      = [DateTime]::UtcNow.ToString('o')
        accuracyMeters  = 20.0
        sessionEpoch    = $script:DriverEpoch
    }
    return Invoke-JsonPost -Uri "$($script:GatewayUrl)/driver/go-online" -Token $script:DriverToken -Body $body
}

function Send-DriverLocation {
    param([long]$Sequence, [string]$MessageId)
    $body = @{
        deviceSessionId = $script:DriverSessionId
        sequenceNo      = $Sequence
        messageId       = $MessageId
        lat             = 21.0245
        lon             = 105.8490
        capturedAt      = [DateTime]::UtcNow.ToString('o')
        accuracyMeters  = 20.0
        sessionEpoch    = $script:DriverEpoch
    }
    return Invoke-JsonPost -Uri "$($script:GatewayUrl)/driver/location" -Token $script:DriverToken -Body $body
}

function Install-Apk {
    param([string]$Serial)
    $result = Invoke-Checked -FilePath $script:Adb `
        -ArgumentList @('-s', $Serial, 'install', '-r', $script:ApkPath) `
        -Label "adb install $Serial" -AllowFailure
    if ($result.ExitCode -ne 0 -or $result.Output -notmatch 'Success') {
        Fail "APK install failed on $Serial.`n$($result.Output)`nIf this is a Xiaomi/MIUI phone, enable 'Install via USB' and allow USB debugging installs."
    }
    Write-Ok "Installed APK on $Serial"
}

function Enable-AdbReverse {
    param([string]$Serial)
    foreach ($port in @(8090, 8081)) {
        $result = Invoke-Checked -FilePath $script:Adb `
            -ArgumentList @('-s', $Serial, 'reverse', "tcp:$port", "tcp:$port") `
            -Label "adb reverse $Serial $port" -AllowFailure
        if ($result.ExitCode -ne 0 -or $result.Output -match '(?i)error|cannot|unsupported') {
            $message = "adb reverse tcp:$port failed on $Serial (device may not support reverse): $($result.Output)"
            $script:ReverseWarnings += $message
            Write-Warn $message
        } else {
            Write-Ok "adb reverse tcp:$port on $Serial"
        }
    }
}

function Invoke-Launch {
    param([string]$Serial, [string]$Screen, [string]$Label)
    $null = Invoke-Checked -FilePath $script:Adb `
        -ArgumentList @('-s', $Serial, 'shell', 'am', 'force-stop', 'dev.ridehailing.mobile') `
        -Label "force-stop $Label" -AllowFailure

    $startArgs = @(
        '-s', $Serial,
        'shell', 'am', 'start', '-W',
        '-n', 'dev.ridehailing.mobile/.demo.ToiDemoActivity',
        '--es', 'gateway', $script:GatewayUrl,
        '--es', 'riderToken', $script:RiderToken,
        '--es', 'driverToken', $script:DriverToken,
        '--es', 'driverId', $script:DriverId,
        '--es', 'driverSessionEpoch', "$($script:DriverEpoch)",
        '--es', 'driverSessionId', $script:DriverSessionId,
        '--es', 'screen', $Screen
    )
    $result = Invoke-Checked -FilePath $script:Adb -ArgumentList $startArgs `
        -Label "launch $Label" -AllowFailure
    if ($result.ExitCode -ne 0 -or $result.Output -notmatch 'Status:\s*ok') {
        Fail "Launch failed on $Label ($Serial).`n$($result.Output)"
    }
    Write-Ok "$Label launched on $Serial (screen=$Screen)"
}

function Invoke-Bootstrap {
    Write-Step "TỚI backend demo bootstrap"

    if ([string]::IsNullOrWhiteSpace($RiderSerial) -or [string]::IsNullOrWhiteSpace($DriverSerial)) {
        Fail "Rider and Driver serials must be non-empty."
    }
    if ([string]::IsNullOrWhiteSpace($WslDistro)) { Fail "WslDistro must be non-empty." }
    if ($ProjectName -notmatch '^[a-z0-9_-]+$') {
        Fail "ProjectName '$ProjectName' is not a simple Compose project name."
    }
    if ($DriverId -notmatch '^[A-Za-z0-9_-]{1,64}$') {
        Fail "DriverId '$DriverId' must contain only letters, digits, '_' or '-' (max 64)."
    }
    if ([string]::IsNullOrWhiteSpace($RiderSubject)) { Fail "RiderSubject must be non-empty." }
    if ($script:GatewayUrl -notmatch '^https?://') { Fail "GatewayBaseUrl must be an absolute http(s) URL." }
    if ($script:IdentityUrl -notmatch '^https?://') { Fail "IdentityBaseUrl must be an absolute http(s) URL." }

    $script:RepoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
    $requiredFiles = @(
        'compose.yaml',
        'compose.integration.yaml',
        '.env',
        'scripts\local-integration\mint-token.py'
    )
    foreach ($relative in $requiredFiles) {
        $path = Join-Path $script:RepoRoot $relative
        if (-not (Test-Path -LiteralPath $path)) {
            Fail "Required file is missing: $path"
        }
    }
    $script:EnvPath = Join-Path $script:RepoRoot '.env'
    $script:MintScript = Join-Path $script:RepoRoot 'scripts\local-integration\mint-token.py'

    $dotEnv = Read-DotEnv -Path $script:EnvPath
    $signingKey = Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_AUTH_SIGNING_KEY'
    if ([string]::IsNullOrWhiteSpace($signingKey)) {
        Fail "INTEGRATION_AUTH_SIGNING_KEY is missing from $($script:EnvPath). Generate an ephemeral local key; never commit it."
    }
    if ([Text.Encoding]::UTF8.GetByteCount($signingKey) -lt 32) {
        Fail "INTEGRATION_AUTH_SIGNING_KEY in .env is shorter than 32 bytes. Generate an ephemeral local key."
    }
    if ($signingKey -match 'change-me|changeme|placeholder|example|replace-me|your-|todo|not-a-real|local-only-at-least') {
        Fail "INTEGRATION_AUTH_SIGNING_KEY in .env is a known placeholder. Generate an ephemeral local key; never commit it."
    }
    $env:INTEGRATION_AUTH_SIGNING_KEY = $signingKey
    $env:INTEGRATION_AUTH_ISSUER = (Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_AUTH_ISSUER' -DefaultValue 'ride-hailing-local')
    $env:INTEGRATION_AUTH_AUDIENCE = (Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_AUTH_AUDIENCE' -DefaultValue 'ride-hailing-mobile')
    $env:PYTHONUTF8 = '1'
    $script:Secrets += $signingKey

    $pythonInfo = Resolve-Python
    $script:PythonExe = $pythonInfo.Path
    $script:PythonPrefix = @($pythonInfo.Prefix)

    $script:Wsl = (Get-Command wsl.exe -ErrorAction SilentlyContinue).Source
    if (-not $script:Wsl) { $script:Wsl = (Get-Command wsl -ErrorAction SilentlyContinue).Source }
    if (-not $script:Wsl) { Fail "wsl.exe was not found. Install WSL2 and the '$WslDistro' distro." }

    $script:Docker = (Get-Command docker.exe -ErrorAction SilentlyContinue).Source
    if (-not $script:Docker) { $script:Docker = (Get-Command docker -ErrorAction SilentlyContinue).Source }
    if (-not $script:Docker) { Fail "docker.exe was not found. Install Docker CLI and point it at the CodexDocker daemon." }

    $wslProbe = Invoke-Checked -FilePath $script:Wsl `
        -ArgumentList @('-d', $WslDistro, '-u', 'root', '--', 'true') `
        -Label "WSL distro '$WslDistro'" -AllowFailure
    if ($wslProbe.ExitCode -ne 0) {
        Fail "WSL distro '$WslDistro' is not available. Start it with: wsl -d $WslDistro -u root -- true"
    }
    $wslDockerProbe = Invoke-Checked -FilePath $script:Wsl `
        -ArgumentList @('-d', $WslDistro, '-u', 'root', '--', 'docker', 'info', '--format', '{{.ServerVersion}}') `
        -Label "Docker inside WSL '$WslDistro'" -AllowFailure
    if ($wslDockerProbe.ExitCode -ne 0) {
        Fail "Docker daemon is not responding inside WSL '$WslDistro'. Start Docker/dockerd in that distro."
    }
    $dockerProbe = Invoke-Checked -FilePath $script:Docker `
        -ArgumentList @('info', '--format', '{{.ServerVersion}}') `
        -Label 'Windows docker CLI' -AllowFailure
    if ($dockerProbe.ExitCode -ne 0) {
        Fail "The Windows docker CLI cannot reach the CodexDocker daemon. Run: docker context use wsl-codexdocker"
    }
    Write-Ok "Docker reachable via WSL '$WslDistro'"

    $script:Adb = Resolve-Adb -ExplicitPath $AdbPath
    $devicesResult = Invoke-Checked -FilePath $script:Adb -ArgumentList @('devices') -Label 'adb devices'
    $deviceStates = @{}
    foreach ($line in ($devicesResult.Output -split "`r?`n")) {
        if ($line -match '^([A-Za-z0-9._:-]+)\s+(device|unauthorized|offline|recovery|sideload|bootloader|no permissions.*)$') {
            $deviceStates[$matches[1]] = $matches[2].Trim()
        }
    }
    $script:DeviceStates = $deviceStates

    $assertDevice = {
        param([string]$Serial, [string]$Label)
        if (-not $deviceStates.ContainsKey($Serial)) {
            Fail "Device '$Serial' ($Label) is not listed by adb. Connect it, enable USB debugging and accept the RSA prompt."
        }
        $state = $deviceStates[$Serial]
        if ($state -ne 'device') {
            Fail "Device '$Serial' ($Label) is in state '$state'. Unlock the phone and accept the USB debugging prompt; then run 'adb devices' again."
        }
    }
    & $assertDevice $RiderSerial 'Rider'
    & $assertDevice $DriverSerial 'Driver'
    if ($RiderSerial -eq $DriverSerial) {
        Fail "Rider and Driver serials are the same. Pass -RiderSerial and -DriverSerial explicitly."
    }
    Write-Ok "ADB ready: $RiderSerial (Rider), $DriverSerial (Driver)"

    $script:GatewayHealth = "$($script:GatewayUrl)/health/ready"
    $wasHealthy = Test-Ready -Url $script:GatewayHealth
    $requiredServices = @('postgres', 'redis', 'rabbitmq', 'trip', 'payment', 'driver', 'matching', 'gateway')
    $running = @(Get-RunningServices)
    $missing = @($requiredServices | Where-Object { $_ -notin $running })
    $needBuild = (-not $wasHealthy) -or ($missing.Count -gt 0)
    if ($Reset) { $needBuild = $true }

    if ($script:WhatIf) {
        Write-Step "Dry run (-WhatIf): no changes will be made"
        Write-Host "  Repo          : $($script:RepoRoot)"
        Write-Host "  Gateway       : $($script:GatewayUrl) (currently $(if ($wasHealthy) { 'ready' } else { 'not ready' }))"
        if ($missing.Count -gt 0) {
            Write-Host "  Missing svcs  : $($missing -join ', ')"
        }
        Write-Host "  Compose       : docker compose -p $ProjectName -f compose.yaml -f compose.integration.yaml -f <temp TTL overlay> up -d$(if ($needBuild) { ' --build' }) postgres redis rabbitmq trip payment driver matching gateway"
        Write-Host "  Offer TTL     : 300 s on trip and driver (temporary overlay outside the repo)"
        Write-Host "  Driver        : $DriverId (seed if absent; recover session when epoch=0; go online at 21.0245, 105.8490)"
        Write-Host "  Tokens        : Rider ('$RiderSubject') + Driver ('$DriverId'), $($script:TokenLifetimeText), never printed"
        Write-Host "  ADB reverse   : tcp:8090 and tcp:8081 on both devices"
        if ($SkipBuild) {
            Write-Host "  APK           : reuse the existing app-debug.apk (-SkipBuild)"
        } else {
            Write-Host "  APK           : gradlew :app:assembleDebug -PgatewayBaseUrl=$GatewayBaseUrl -PidentityBaseUrl=$IdentityBaseUrl"
        }
        if ($SkipInstall) {
            Write-Host "  Install       : skipped (-SkipInstall)"
        } else {
            Write-Host "  Install       : adb install -r on $RiderSerial and $DriverSerial"
        }
        if ($NoLaunch) {
            Write-Host "  Launch        : skipped (-NoLaunch)"
        } elseif ($Role -eq 'Both') {
            Write-Host "  Launch        : Rider -> home on $RiderSerial; Driver -> driver on $DriverSerial"
        } elseif ($Role -eq 'Rider') {
            Write-Host "  Launch        : Rider -> home on $RiderSerial"
        } else {
            Write-Host "  Launch        : Driver -> driver on $DriverSerial"
        }
        if ($Reset) {
            Write-Host "  Reset         : would destroy ONLY the integration project's containers and volumes (explicit -Reset)"
        }
        Write-Host "  No containers, volumes, tokens or files were touched."
        return
    }

    $wslRepo = ConvertTo-WslPath $script:RepoRoot

    if ($Reset) {
        Write-Step "Reset: removing ONLY the '$ProjectName' containers and volumes (the normal local project is preserved)"
        $teardownScript = @"
set -euo pipefail
unset COMPOSE_PROJECT_NAME
unset COMPOSE_ENV_FILE
cd '$wslRepo'
bash scripts/local-integration/teardown.sh --volumes
"@
        $teardown = Invoke-WslBash -BashScript $teardownScript -Label 'integration teardown'
        if ($teardown.Output) { Write-Host $teardown.Output }
        Write-Ok "Integration containers and volumes removed"
        $wasHealthy = $false
        $needBuild = $true
    }

    $script:TempDir = Join-Path ([IO.Path]::GetTempPath()) ("toi-demo-" + [guid]::NewGuid().ToString('N'))
    $null = New-Item -ItemType Directory -Path $script:TempDir -Force
    $serviceEnvPath = Join-Path $script:TempDir 'service-tokens.env'
    $ttlPath = Join-Path $script:TempDir 'offer-ttl.override.yaml'

    $tripSubject = Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_TRIP_SERVICE_SUBJECT' -DefaultValue 'trip-service'
    $driverSubject = Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_DRIVER_SERVICE_SUBJECT' -DefaultValue 'driver-service'
    $matchingSubject = Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_MATCHING_SERVICE_SUBJECT' -DefaultValue 'matching-service'

    Write-Step "Minting 60-minute internal service tokens (not printed)"
    $tripToken = New-Token -RoleName 'TripService' -Subject $tripSubject -Minutes 60
    $driverServiceToken = New-Token -RoleName 'DriverService' -Subject $driverSubject -Minutes 60
    $matchingToken = New-Token -RoleName 'MatchingService' -Subject $matchingSubject -Minutes 60
    $serviceEnv = @(
        "INTEGRATION_TRIP_SERVICE_TOKEN=$tripToken",
        "INTEGRATION_DRIVER_SERVICE_TOKEN=$driverServiceToken",
        "INTEGRATION_MATCHING_SERVICE_TOKEN=$matchingToken"
    ) -join "`n"
    [IO.File]::WriteAllText($serviceEnvPath, $serviceEnv + "`n", [Text.UTF8Encoding]::new($false))
    Write-Ok "Internal service tokens written to a temporary file outside the repo"

    $ttlYaml = @"
services:
  trip:
    environment:
      DriverOffer__TtlSeconds: "300"
  driver:
    environment:
      DriverOffer__TtlSeconds: "300"
  matching:
    environment:
      MATCHING_RADIUS_METERS: "$MatchingRadiusMeters"
"@
    [IO.File]::WriteAllText($ttlPath, $ttlYaml, [Text.UTF8Encoding]::new($false))

    $wslServiceEnv = ConvertTo-WslPath $serviceEnvPath
    $wslTtl = ConvertTo-WslPath $ttlPath
    $buildFlag = if ($needBuild) { ' --build' } else { '' }
    $composePrefix = "docker compose -p $ProjectName -f compose.yaml -f compose.integration.yaml -f '$wslTtl'"
    $composeScript = @"
set -euo pipefail
unset COMPOSE_PROJECT_NAME
unset COMPOSE_ENV_FILE
cd '$wslRepo'
set -a
. '$wslServiceEnv'
set +a
$composePrefix config --format json >/dev/null
$composePrefix up -d$buildFlag postgres redis rabbitmq trip payment driver matching gateway
"@

    if ($needBuild) {
        Write-Step "Starting/reconciling '$ProjectName' (build enabled; volumes are preserved)"
    } else {
        Write-Step "Reconciling '$ProjectName' with fresh service tokens (containers may be recreated; volumes are preserved)"
    }
    $composeResult = Invoke-WslBash -BashScript $composeScript -Label 'docker compose up'
    if ($composeResult.Output) {
        Write-Host (Protect-Output $composeResult.Output)
    }
    Write-Ok "Compose project '$ProjectName' reconciled"

    Write-Step "Waiting for the integration services to become ready"
    Wait-Ready -Url $script:GatewayHealth -Name 'gateway' -Attempts 90
    $running = @(Get-RunningServices)
    $stillMissing = @($requiredServices | Where-Object { $_ -notin $running })
    if ($stillMissing.Count -gt 0) {
        Fail "These integration services are not running: $($stillMissing -join ', '). If compose succeeded, make this Windows shell see the same daemon with: docker context use wsl-codexdocker. Then inspect: docker compose -p $ProjectName -f compose.yaml -f compose.integration.yaml ps"
    }
    $tripPort = Get-DotEnvValue -Map $dotEnv -Key 'TRIP_PORT' -DefaultValue '8083'
    $driverPort = Get-DotEnvValue -Map $dotEnv -Key 'DRIVER_PORT' -DefaultValue '8082'
    $matchingPort = Get-DotEnvValue -Map $dotEnv -Key 'MATCHING_PORT' -DefaultValue '8084'
    $paymentPort = Get-DotEnvValue -Map $dotEnv -Key 'PAYMENT_PORT' -DefaultValue '8085'
    Wait-Ready -Url "http://127.0.0.1:$tripPort/health/ready" -Name 'trip' -Attempts 30
    Wait-Ready -Url "http://127.0.0.1:$driverPort/health/ready" -Name 'driver' -Attempts 30
    Wait-Ready -Url "http://127.0.0.1:$matchingPort/health/ready" -Name 'matching' -Attempts 30
    Wait-Ready -Url "http://127.0.0.1:$paymentPort/health/ready" -Name 'payment' -Attempts 30

    $tripTtl = Get-ContainerEnv -Service 'trip' -Key 'DriverOffer__TtlSeconds'
    $driverTtl = Get-ContainerEnv -Service 'driver' -Key 'DriverOffer__TtlSeconds'
    if ($tripTtl -ne '300' -or $driverTtl -ne '300') {
        Fail "Offer TTL is not 300 s (trip='$tripTtl', driver='$driverTtl'). The temporary Compose overlay did not apply; inspect 'docker compose ... config'."
    }
    Write-Ok "DriverOffer__TtlSeconds=300 verified on trip and driver"

    $script:PostgresId = Get-ContainerId -Service 'postgres'
    if (-not $script:PostgresId) { Fail "postgres container was not found in project '$ProjectName'." }
    $script:DriverDb = Get-DotEnvValue -Map $dotEnv -Key 'POSTGRES_DB_DRIVER' -DefaultValue 'driver_db'
    if ($script:DriverDb -notmatch '^[A-Za-z0-9_]+$') {
        Fail "POSTGRES_DB_DRIVER '$($script:DriverDb)' is not a simple PostgreSQL identifier."
    }

    Write-Step "Seeding driver '$DriverId' (idempotent)"
    $seedSql = @"
INSERT INTO drivers (driver_id, status, version, created_at, updated_at, session_epoch)
VALUES ('$($script:DriverId)', 'OFFLINE', 0, now(), now(), 0)
ON CONFLICT (driver_id) DO NOTHING;
"@
    $null = Invoke-Psql -Database $script:DriverDb -Sql $seedSql -Label 'seed driver row'
    $row = Get-DriverRow
    if (-not $row) { Fail "Driver row '$DriverId' was not found after seeding." }
    if ($row.Status -notin @('OFFLINE', 'AVAILABLE')) {
        Fail "Driver '$DriverId' is $($row.Status). Complete the active trip or run this script with -Reset (destroys ONLY integration volumes)."
    }
    Write-Ok "Driver '$DriverId' is $($row.Status) (v$($row.Version), epoch $($row.Epoch))"

    Write-Step "Configuring adb reverse on both devices (best effort)"
    foreach ($serial in @($RiderSerial, $DriverSerial)) {
        Enable-AdbReverse -Serial $serial
    }

    if ($SkipBuild) {
        $script:ApkPath = Join-Path $script:RepoRoot 'android\app\build\outputs\apk\debug\app-debug.apk'
        if (-not (Test-Path -LiteralPath $script:ApkPath)) {
            Fail "-SkipBuild was passed but the APK does not exist at $($script:ApkPath)."
        }
        Write-Warn "Reusing existing APK: $($script:ApkPath)"
    } else {
        $gradle = Join-Path $script:RepoRoot 'android\gradlew.bat'
        $androidDir = Join-Path $script:RepoRoot 'android'
        if (-not (Test-Path -LiteralPath $gradle)) {
            Fail "Gradle wrapper is missing at $gradle. Use -SkipBuild with an existing APK or restore the wrapper."
        }
        if (-not $env:JAVA_HOME) {
            $jbr = 'C:\Program Files\Android\Android Studio\jbr'
            if (Test-Path -LiteralPath (Join-Path $jbr 'bin\java.exe')) {
                $env:JAVA_HOME = $jbr
                Write-Host "Using Android Studio JBR: $jbr"
            }
        }
        Write-Step "Building the debug APK (one APK, loopback base URLs)"
        Push-Location $androidDir
        try {
            & $gradle ':app:assembleDebug' `
                "-PgatewayBaseUrl=$GatewayBaseUrl" `
                "-PidentityBaseUrl=$IdentityBaseUrl" `
                '--console=plain'
            $buildExit = $LASTEXITCODE
        } finally {
            Pop-Location
        }
        if ($buildExit -ne 0) {
            Fail "Gradle build failed (exit $buildExit). See the build output above."
        }
        $script:ApkPath = Join-Path $androidDir 'app\build\outputs\apk\debug\app-debug.apk'
        if (-not (Test-Path -LiteralPath $script:ApkPath)) {
            Fail "Gradle reported success but the APK was not found at $($script:ApkPath)."
        }
        Write-Ok "APK built: $($script:ApkPath)"
    }

    if ($SkipInstall) {
        Write-Warn "Skipping APK install (-SkipInstall)"
    } else {
        Write-Step "Installing the APK on both devices"
        Install-Apk -Serial $RiderSerial
        Install-Apk -Serial $DriverSerial
    }

    Write-Step "Preparing the Driver backend session"
    $row = Get-DriverRow
    if (-not $row) { Fail "Driver row '$DriverId' disappeared." }
    if ($row.Status -notin @('OFFLINE', 'AVAILABLE')) {
        Fail "Driver '$DriverId' is $($row.Status). Complete the active trip or run this script with -Reset."
    }
    $epoch = [long]$row.Epoch
    $sessionId = [string]$row.SessionId

    if ($epoch -eq 0) {
        Write-Step "Recovering a real Driver session (bootstrap token, epoch 0 -> server grant)"
        $bootstrapSession = 'bootstrap-' + [guid]::NewGuid().ToString('N')
        $bootstrapToken = New-Token -RoleName 'Driver' -Subject $DriverId -Minutes 5 -Epoch 0 -SessionId $bootstrapSession
        $requestId = [guid]::NewGuid().ToString()
        $recovery = Invoke-JsonPost -Uri "$($script:GatewayUrl)/driver/session-recoveries" -Token $bootstrapToken -Body @{
            requestId       = $requestId
            expectedEpoch   = 0
            expectedVersion = [int]$row.Version
        }
        if ($recovery.Ok) {
            $epoch = [long]$recovery.Body.epoch
            $sessionId = [string]$recovery.Body.sessionId
            if ($epoch -le 0 -or [string]::IsNullOrWhiteSpace($sessionId)) {
                Fail "Driver session recovery returned an invalid grant (epoch=$epoch, sessionId missing=$([string]::IsNullOrWhiteSpace($sessionId)))."
            }
            $row = Get-DriverRow
            if (-not $row) { Fail "Driver row '$DriverId' disappeared during session recovery." }
            if ($row.Epoch -ne $epoch -or $row.SessionId -ne $sessionId) {
                Fail "Driver session recovery did not persist the returned epoch/session (expected epoch $epoch)."
            }
            Write-Ok "Driver session recovered (epoch $epoch)"
        } else {
            $row = Get-DriverRow
            if ($row -and $row.Epoch -gt 0 -and -not [string]::IsNullOrWhiteSpace($row.SessionId)) {
                $epoch = [long]$row.Epoch
                $sessionId = [string]$row.SessionId
                Write-Warn "Recovery returned HTTP $($recovery.Status), but a current session already exists; using epoch $epoch."
            } else {
                Fail "Driver session recovery failed (HTTP $($recovery.Status)): $($recovery.Body)"
            }
        }
    } else {
        Write-Step "Reusing the existing Driver session (epoch $epoch)"
        if ([string]::IsNullOrWhiteSpace($sessionId)) {
            Fail "Driver '$DriverId' has epoch $epoch but no session id. Run with -Reset to create a clean demo session."
        }
    }
    if ($epoch -le 0 -or [string]::IsNullOrWhiteSpace($sessionId)) {
        Fail "No valid Driver session is available (epoch=$epoch). Run with -Reset for a clean integration database."
    }

    $script:DriverEpoch = $epoch
    $script:DriverSessionId = $sessionId
    $script:DriverToken = New-Token -RoleName 'Driver' -Subject $DriverId -Minutes $TokenMinutes -Epoch $epoch -SessionId $sessionId
    Write-Ok "Driver token minted with server-issued claims (epoch $epoch)"

    $row = Get-DriverRow
    if (-not $row) { Fail "Driver row '$DriverId' disappeared before go-online." }
    if ($row.Status -eq 'AVAILABLE' -and -not [string]::IsNullOrWhiteSpace($row.LifecycleMessageId) -and
        $row.LifecycleSeq -ge 0 -and $row.SessionId -eq $sessionId) {
        $sequence = [long]$row.LifecycleSeq
        $messageId = [string]$row.LifecycleMessageId
        Write-Step "Driver is already AVAILABLE; sending the exact /driver/go-online replay"
    } else {
        $sequence = [Math]::Max([long]$row.LifecycleSeq, [long]$row.LocationSeq) + 1
        $messageId = [guid]::NewGuid().ToString()
        Write-Step "Going online near Hồ Hoàn Kiếm (21.0245, 105.8490)"
    }

    $online = Send-GoOnline -Sequence $sequence -MessageId $messageId
    if (-not $online.Ok) {
        $state = $null
        try { $state = Get-DriverState } catch { }
        if ($online.Status -eq 409 -and $state -and $state.status -eq 'AVAILABLE') {
            Write-Warn "go-online returned HTTP 409 ($($online.Body)); the Driver is already AVAILABLE, so the demo can continue."
        } else {
            Fail "go-online failed (HTTP $($online.Status)): $($online.Body)"
        }
    } else {
        Write-Ok "go-online accepted"
        if ($online.Projection -eq 'degraded') {
            Write-Warn "Driver projection is degraded; matching may not see the driver. Check Redis and the driver logs."
        }
    }

    # go-online does not persist a location sample; Matching discovers drivers
    # from the Redis GEO projection, so publish one explicitly.
    $locationRow = Get-DriverRow
    if (-not $locationRow) { Fail "Driver row '$DriverId' disappeared before location." }
    $locationSequence = [Math]::Max([long]$locationRow.LocationSeq, 0) + 1
    $locationMessageId = [guid]::NewGuid().ToString()
    $location = Send-DriverLocation -Sequence $locationSequence -MessageId $locationMessageId
    if (-not $location.Ok) {
        Write-Warn "driver location publish failed (HTTP $($location.Status)); matching may not see the driver: $($location.Body)"
    } else {
        Write-Ok "Driver location published (sequence $locationSequence)"
    }

    $state = Get-DriverState
    if (-not $state -or $state.status -ne 'AVAILABLE') {
        Fail "Driver '$DriverId' is not AVAILABLE after go-online (state='$($state.status)')."
    }
    if ($state.driverId -ne $DriverId) {
        Fail "GET /driver/state returned driver '$($state.driverId)', expected '$DriverId'."
    }
    if ([long]$state.sessionEpoch -ne $epoch) {
        Fail "GET /driver/state returned session epoch $($state.sessionEpoch), expected $epoch."
    }
    Write-Ok "Driver '$DriverId' is AVAILABLE (epoch $epoch)"

    Write-Step "Minting the $($script:TokenLifetimeText) Rider token"
    $script:RiderToken = New-Token -RoleName 'Rider' -Subject $RiderSubject -Minutes $TokenMinutes
    Write-Ok "Rider token minted for '$RiderSubject'"

    if ($NoLaunch) {
        Write-Warn "Skipping app launch (-NoLaunch)"
    } else {
        Write-Step "Launching ToiDemoActivity"
        if ($Role -in @('Both', 'Rider')) {
            Invoke-Launch -Serial $RiderSerial -Screen 'home' -Label 'Rider device'
        }
        if ($Role -in @('Both', 'Driver')) {
            Invoke-Launch -Serial $DriverSerial -Screen 'driver' -Label 'Driver device'
        }
    }

    $expires = (Get-Date).AddMinutes($TokenMinutes).ToString('HH:mm')
    $riderLaunched = (-not $NoLaunch) -and ($Role -in @('Both', 'Rider'))
    $driverLaunched = (-not $NoLaunch) -and ($Role -in @('Both', 'Driver'))
    Write-Host ""
    Write-Host "TỚI backend demo ready" -ForegroundColor Green
    Write-Host "  Rider device : $RiderSerial$(if ($riderLaunched) { ' -> screen home' } else { ' (not launched)' })"
    Write-Host "  Driver device: $DriverSerial$(if ($driverLaunched) { ' -> screen driver' } else { ' (not launched)' })"
    Write-Host "  APK          : $($script:ApkPath)"
    Write-Host "  Backend      : $($script:GatewayUrl) (health ready; offer TTL 300 s)"
    Write-Host "  Driver       : $DriverId (AVAILABLE, session epoch $epoch, near Hồ Hoàn Kiếm)"
    Write-Host "  Tokens       : Rider '$RiderSubject' + Driver '$DriverId', $($script:TokenLifetimeText) (expire around $expires; not printed)"
    if ($SkipBuild) { Write-Host "  Note         : reused an existing APK (-SkipBuild)" }
    if ($SkipInstall) { Write-Host "  Note         : APK install skipped (-SkipInstall)" }
    if ($NoLaunch) { Write-Host "  Note         : app launch skipped (-NoLaunch)" }
    if ($script:ReverseWarnings.Count -gt 0) {
        Write-Host "  Reverse      : partial failure; see warnings above" -ForegroundColor Yellow
    }
    Write-Host ""
    Write-Host "Next manual steps:"
    Write-Host "  1. Rider device: book a ride with any service/payment. Pickup/dropoff are fixed Hồ Hoàn Kiếm -> Lotte Center."
    Write-Host "  2. Driver device: wait for the current offer, accept it, enter the 4-digit PIN shown on the rider, start, then complete."
    Write-Host "  3. Keep both apps in the foreground. If an app was already open, this script force-stopped and relaunched it."
    Write-Host "  4. Tokens last at most 60 minutes; re-run this script when they expire. Use -Reset only to wipe integration data."
}

try {
    Invoke-Bootstrap
} catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    $script:ExitCode = 1
} finally {
    if ($script:TempDir -and (Test-Path -LiteralPath $script:TempDir)) {
        Remove-Item -LiteralPath $script:TempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
exit $script:ExitCode
