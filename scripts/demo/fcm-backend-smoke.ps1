#requires -Version 7.0
# Backend-origin FCM smoke test for the local integration stack.
#
# LOCAL ONLY. It starts/reconciles only the Notification worker from
# compose.notification.yaml, mounts the Google service-account JSON read-only,
# exercises the real registration API, then drives one isolated Rider Trip so
# Trip's real outbox emits NotificationRequested for the Notification worker.
#
# It never prints or copies the service-account JSON, JWTs, FCM tokens, or
# broker/database passwords. It does not recreate/stop postgres, rabbitmq,
# trip, driver, matching or gateway, and does not reset their data.
#
# Examples:
#   pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 -WhatIf
#   pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1
#   pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 `
#     -GatewayBaseUrl http://127.0.0.1:8090
#   pwsh -NoProfile -File scripts/demo/fcm-backend-smoke.ps1 `
#     -DeviceToken $env:FCM_DEVICE_TOKEN -RequireDelivery
#
# Without -DeviceToken the script registers a synthetic token. That proves the
# backend-origin path (service-account OAuth mint, worker intake, real FCM v1
# call) but FCM will reject the synthetic token with INVALID_ARGUMENT, so no
# delivery is claimed. A real device token is required for a 200/Delivered
# backend-origin proof.
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'Medium')]
param(
    [string]$GatewayBaseUrl = 'http://127.0.0.1:8080',
    [string]$NotificationBaseUrl = 'http://127.0.0.1:8086',
    [string]$ProjectId = 'ride-hailing-5451b',
    [string]$ServiceAccountPath = '',
    [string]$AccessTokenPath = '',
    [string]$SecretDirectory = '',
    [string]$ComposeProject = 'ride-hailing-mobile-integration',
    [string]$WslDistro = 'CodexDocker',
    [string]$RiderSubject = '',
    [string]$DeviceToken = $env:FCM_DEVICE_TOKEN,
    # Debug-only convenience: read the Firebase SDK registration token from a
    # connected debuggable app via adb. The token is never printed.
    [switch]$UseDeviceTokenFromAdb,
    [string]$DeviceSerial = '',
    [string]$AdbPath = '',
    [string]$AndroidPackage = 'dev.ridehailing.mobile',
    [string]$InstallationId = '',
    [ValidateRange(1, 60)]
    [int]$TokenMinutes = 10,
    [ValidateRange(15, 300)]
    [int]$SendTimeoutSeconds = 75,
    # Registration/API-only diagnostic path. Skips the main-stack readiness
    # gate and the backend-origin Trip send. Never use it to claim delivery.
    [switch]$RegistrationOnly,
    # Use an already-running Notification worker; do not run compose up.
    [switch]$SkipNotificationStart,
    [switch]$KeepRegistration,
    [switch]$KeepTrip,
    # Fail unless the backend-origin FCM outcome is Delivered (needs -DeviceToken).
    [switch]$RequireDelivery,
    [switch]$NoBuild
)

$ErrorActionPreference = 'Stop'

$script:WhatIf = [bool]$WhatIfPreference
$script:ExitCode = 0
$script:TempDir = $null
$script:Secrets = [System.Collections.Generic.List[string]]::new()
$script:RepoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$script:ComposeProject = $ComposeProject
$script:GatewayUrl = $GatewayBaseUrl.TrimEnd('/')
$script:NotificationUrl = $NotificationBaseUrl.TrimEnd('/')
$script:DeliveryState = $null
$script:DeliveryAttempts = 0
$script:RegistrationActive = $false
$script:PutStatus = $null
$script:DeleteStatus = $null
$script:AnonStatus = $null
$script:RePutStatus = $null
$script:TripId = $null
$script:TripVersion = 0
$script:UsedServiceAccount = $false
$script:NotificationContainerId = $null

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
        if (-not [string]::IsNullOrEmpty($secret) -and $secret.Length -ge 8) {
            $Text = $Text.Replace($secret, '<redacted>')
        }
    }
    # JWT / long bearer-like values.
    $Text = [regex]::Replace(
        $Text,
        '[A-Za-z0-9_-]{16,}\.[A-Za-z0-9_-]{16,}\.[A-Za-z0-9_-]{16,}',
        '<redacted>')
    return $Text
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

function Resolve-Python {
    $python = Get-Command python.exe -ErrorAction SilentlyContinue
    if ($python) { return [pscustomobject]@{ Path = $python.Source; Prefix = @() } }
    $py = Get-Command py.exe -ErrorAction SilentlyContinue
    if ($py) { return [pscustomobject]@{ Path = $py.Source; Prefix = @('-3') } }
    $python = Get-Command python -ErrorAction SilentlyContinue
    if ($python) { return [pscustomobject]@{ Path = $python.Source; Prefix = @() } }
    $py = Get-Command py -ErrorAction SilentlyContinue
    if ($py) { return [pscustomobject]@{ Path = $py.Source; Prefix = @('-3') } }
    Fail 'Python 3 was not found on PATH; scripts/local-integration/mint-token.py needs it.'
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
    $text = Protect-Output ((@($output) | ForEach-Object { "$_" }) -join "`n")
    if ($code -ne 0 -and -not $AllowFailure) {
        throw "$Label failed (exit $code).`n$text"
    }
    return [pscustomobject]@{ ExitCode = $code; Output = $text }
}

function New-WslPath {
    param([Parameter(Mandatory = $true)][string]$WindowsPath)
    $full = [IO.Path]::GetFullPath($WindowsPath)
    $normalized = $full -replace '\\', '/'
    if ($normalized -match '^([A-Za-z]):/(.*)$') {
        return "/mnt/$($matches[1].ToLowerInvariant())/$($matches[2])"
    }
    Fail "Cannot convert '$WindowsPath' to a WSL path (expected a drive-letter path)."
}

function Resolve-Adb {
    param([string]$ExplicitPath)
    if (-not [string]::IsNullOrWhiteSpace($ExplicitPath)) {
        if (-not (Test-Path -LiteralPath $ExplicitPath)) { Fail "ADB was not found at '$ExplicitPath'." }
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
        if (Test-Path -LiteralPath $candidate) { return (Resolve-Path -LiteralPath $candidate).Path }
    }
    Fail 'adb.exe was not found. Install Android platform-tools, or pass -DeviceToken explicitly.'
}

function Get-DeviceTokenFromAdb {
    if ([string]::IsNullOrWhiteSpace($DeviceSerial)) {
        Fail '-UseDeviceTokenFromAdb requires -DeviceSerial (for example -DeviceSerial fa9ccb21).'
    }
    $adb = Resolve-Adb -ExplicitPath $AdbPath
    $devices = & $adb devices 2>&1
    $listed = @($devices | ForEach-Object { "$_".Trim() } | Where-Object { $_ -match "^$([regex]::Escape($DeviceSerial))\s+device$" })
    if ($listed.Count -eq 0) {
        Fail "Device '$DeviceSerial' is not in the 'device' state according to adb. Unlock it and accept the USB debugging prompt."
    }
    # Debug builds expose their private data through run-as. The Firebase SDK
    # keeps the registration token in com.google.android.gms.appid.xml.
    $raw = & $adb -s $DeviceSerial shell run-as $AndroidPackage cat shared_prefs/com.google.android.gms.appid.xml 2>&1
    $text = (@($raw) | ForEach-Object { "$_" }) -join "`n"
    $decoded = [System.Net.WebUtility]::HtmlDecode($text)
    $match = [regex]::Match($decoded, '"token"\s*:\s*"([^"]+)"')
    if (-not $match.Success) {
        Fail "Could not read a Firebase registration token from '$AndroidPackage' on '$DeviceSerial'. Pass -DeviceToken explicitly."
    }
    $token = $match.Groups[1].Value.Trim()
    if ($token -notmatch '^[A-Za-z0-9_:\-]{20,}$') {
        Fail "The Firebase registration token read from '$DeviceSerial' has an unexpected shape."
    }
    $script:Secrets.Add($token)
    return $token
}

function Test-HttpStatus {
    param([string]$Url, [int]$TimeoutSeconds = 5)
    try {
        $response = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec $TimeoutSeconds -SkipHttpErrorCheck
        return [int]$response.StatusCode
    } catch {
        return 0
    }
}

function Wait-HttpReady {
    param([string]$Url, [string]$Name, [int]$Attempts = 30)
    for ($attempt = 1; $attempt -le $Attempts; $attempt++) {
        if ((Test-HttpStatus -Url $Url) -eq 200) {
            Write-Ok "$Name ready ($Url)"
            return
        }
        Start-Sleep -Seconds 2
    }
    Fail "$Name did not become ready at $Url after $($Attempts * 2) seconds."
}

function Invoke-Api {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Uri,
        [hashtable]$Headers = @{},
        [string]$Body = ''
    )
    $params = @{
        Method = $Method
        Uri = $Uri
        UseBasicParsing = $true
        TimeoutSec = 30
        SkipHttpErrorCheck = $true
    }
    if ($Headers.Count -gt 0) { $params.Headers = $Headers }
    if (-not [string]::IsNullOrEmpty($Body)) {
        $params.ContentType = 'application/json'
        $params.Body = $Body
    }
    try {
        $response = Invoke-WebRequest @params
        return [pscustomobject]@{
            Status = [int]$response.StatusCode
            Body = [string]$response.Content
        }
    } catch {
        $status = 0
        if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode }
        $detail = $_.ErrorDetails.Message
        if ([string]::IsNullOrWhiteSpace($detail)) { $detail = $_.Exception.Message }
        return [pscustomobject]@{ Status = $status; Body = (Protect-Output $detail) }
    }
}

function Invoke-WslBash {
    param(
        [Parameter(Mandatory = $true)][string]$ScriptText,
        [Parameter(Mandatory = $true)][string]$Label,
        [switch]$AllowFailure
    )
    $path = Join-Path $script:TempDir ("step-" + [guid]::NewGuid().ToString('N') + ".sh")
    $normalized = $ScriptText.Replace("`r`n", "`n")
    [IO.File]::WriteAllText($path, $normalized, [Text.UTF8Encoding]::new($false))
    $wslPath = New-WslPath $path
    try {
        $output = & $script:Wsl -d $script:WslDistro -u root -- bash $wslPath 2>&1
        $code = $LASTEXITCODE
    } finally {
        [IO.File]::Delete($path)
    }
    $text = Protect-Output ((@($output) | ForEach-Object { "$_" }) -join "`n")
    if ($code -ne 0 -and -not $AllowFailure) {
        throw "$Label failed (exit $code).`n$text"
    }
    return [pscustomobject]@{ ExitCode = $code; Output = $text }
}

function Invoke-Compose {
    param(
        [Parameter(Mandatory = $true)][string]$Arguments,
        [Parameter(Mandatory = $true)][string]$Label,
        [switch]$AllowFailure
    )
    $argList = @(
        'compose',
        '--env-file', $script:ComposeEnvFileForTool,
        '-p', $script:ComposeProject,
        '-f', 'compose.yaml',
        '-f', 'compose.integration.yaml',
        '-f', 'compose.notification.yaml'
    ) + ($Arguments -split ' ')
    if ($script:UseWsl) {
        $repoWsl = New-WslPath $script:RepoRoot
        $envWsl = New-WslPath $script:ComposeEnvPath
        $joined = ($argList | ForEach-Object {
            if ($_ -match '[\s''"]') { "'$($_ -replace "'", "'\''")'" } else { $_ }
        }) -join ' '
        $scriptText = @'
set -euo pipefail
cd '__REPO__'
unset COMPOSE_PROJECT_NAME COMPOSE_ENV_FILE
docker __COMPOSE_ARGS__
'@
        $scriptText = $scriptText.Replace('__REPO__', $repoWsl).Replace('__COMPOSE_ARGS__', $joined)
        $result = Invoke-WslBash -ScriptText $scriptText -Label $Label -AllowFailure:$AllowFailure
    } else {
        Push-Location $script:RepoRoot
        try {
            $output = & $script:Docker @argList 2>&1
            $code = $LASTEXITCODE
        } finally {
            Pop-Location
        }
        $text = Protect-Output ((@($output) | ForEach-Object { "$_" }) -join "`n")
        if ($code -ne 0 -and -not $AllowFailure) {
            throw "$Label failed (exit $code).`n$text"
        }
        $result = [pscustomobject]@{ ExitCode = $code; Output = $text }
    }
    return $result
}

function Invoke-DockerExec {
    param(
        [Parameter(Mandatory = $true)][string]$ContainerId,
        [Parameter(Mandatory = $true)][string[]]$Arguments,
        [Parameter(Mandatory = $true)][string]$Label,
        [switch]$AllowFailure
    )
    if ($script:UseWsl) {
        $output = & $script:Wsl -d $script:WslDistro -u root -- docker exec $ContainerId @Arguments 2>&1
    } else {
        $output = & $script:Docker exec $ContainerId @Arguments 2>&1
    }
    $code = $LASTEXITCODE
    $text = Protect-Output ((@($output) | ForEach-Object { "$_" }) -join "`n")
    if ($code -ne 0 -and -not $AllowFailure) {
        throw "$Label failed (exit $code).`n$text"
    }
    return [pscustomobject]@{ ExitCode = $code; Output = $text }
}

function Get-DockerContainerId {
    param([Parameter(Mandatory = $true)][string]$Service)
    $args = @(
        'ps', '-q',
        '--filter', "label=com.docker.compose.project=$($script:ComposeProject)",
        '--filter', "label=com.docker.compose.service=$Service"
    )
    if ($script:UseWsl) {
        $output = & $script:Wsl -d $script:WslDistro -u root -- docker @args 2>&1
    } else {
        $output = & $script:Docker @args 2>&1
    }
    $ids = @($output | ForEach-Object { "$_".Trim() } | Where-Object { $_ -ne '' })
    if ($ids.Count -eq 0) { return $null }
    return $ids[0]
}

function Get-ContainerEnvValue {
    param([string]$ContainerId, [string]$Key)
    if (-not $ContainerId) { return $null }
    $native = & $script:Docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' $ContainerId 2>&1
    $text = (@($native) | ForEach-Object { "$_" }) -join "`n"
    if ([string]::IsNullOrWhiteSpace($text) -and $script:UseWsl) {
        $viaWsl = & $script:Wsl -d $script:WslDistro -u root -- docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' $ContainerId 2>&1
        $text = (@($viaWsl) | ForEach-Object { "$_" }) -join "`n"
    }
    $prefix = "$Key="
    foreach ($line in ($text -split "`r?`n")) {
        if ($line.StartsWith($prefix, [StringComparison]::Ordinal)) {
            return $line.Substring($prefix.Length)
        }
    }
    return $null
}

function Get-NotificationJobState {
    param([string]$TripId, [string]$Account)
    $pg = Get-DockerContainerId -Service 'postgres'
    if (-not $pg) { return $null }
    $sql = "select coalesce(state,'') || '|' || attempts from notification_jobs where resource_id='$TripId' and account_id='$Account' order by updated_at desc limit 1;"
    $result = Invoke-DockerExec -ContainerId $pg -Arguments @('psql', '-U', 'postgres', '-d', 'notification_db', '-tAc', $sql) -Label 'read notification job' -AllowFailure
    if ($result.ExitCode -ne 0) { return $null }
    $line = @($result.Output -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })[0]
    if ([string]::IsNullOrWhiteSpace($line)) { return $null }
    $parts = $line -split '\|', 2
    return [pscustomobject]@{
        State = [string]$parts[0]
        Attempts = if ($parts.Count -gt 1) { [int]$parts[1] } else { 0 }
    }
}

function Get-TripOutboxState {
    param([string]$TripId)
    $pg = Get-DockerContainerId -Service 'postgres'
    if (-not $pg) { return $null }
    $sql = "select status || '|' || attempt_count || '|' || coalesce(last_error,'') from trip_outbox where aggregate_id='$TripId' order by aggregate_version desc limit 1;"
    $result = Invoke-DockerExec -ContainerId $pg -Arguments @('psql', '-U', 'postgres', '-d', 'trip_db', '-tAc', $sql) -Label 'read trip outbox' -AllowFailure
    if ($result.ExitCode -ne 0) { return $null }
    $line = @($result.Output -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })[0]
    if ([string]::IsNullOrWhiteSpace($line)) { return $null }
    $parts = $line -split '\|', 3
    return [pscustomobject]@{
        Status = [string]$parts[0]
        Attempts = if ($parts.Count -gt 1) { [int]$parts[1] } else { 0 }
        LastError = if ($parts.Count -gt 2) { [string]$parts[2] } else { '' }
    }
}

function New-RiderToken {
    param([string]$Subject, [int]$Minutes)
    $mintArgs = @($script:MintScript, '--role', 'Rider', '--subject', $Subject, '--minutes', "$Minutes")
    $raw = & $script:PythonExe @($script:PythonPrefix) @mintArgs 2>&1
    $code = $LASTEXITCODE
    if ($code -ne 0) {
        $detail = Protect-Output ((@($raw) | ForEach-Object { "$_" }) -join "`n")
        Fail "Rider token mint failed (exit $code).`n$detail"
    }
    $lines = @(@($raw) | ForEach-Object { "$_".Trim() } | Where-Object { $_ -ne '' })
    if ($lines.Count -eq 0) { Fail 'Rider token mint returned no output.' }
    $token = [string]$lines[$lines.Count - 1]
    if (($token -split '\.').Count -ne 3) { Fail 'Rider token mint returned a non-JWT value.' }
    $script:Secrets.Add($token)
    return $token
}

function Initialize-Prerequisites {
    $requiredFiles = @(
        'compose.yaml',
        'compose.integration.yaml',
        'compose.notification.yaml',
        '.env',
        'scripts\local-integration\mint-token.py'
    )
    foreach ($relative in $requiredFiles) {
        $path = Join-Path $script:RepoRoot $relative
        if (-not (Test-Path -LiteralPath $path)) { Fail "Required file is missing: $path" }
    }
    $script:MintScript = Join-Path $script:RepoRoot 'scripts\local-integration\mint-token.py'
    $script:TempDir = Join-Path ([IO.Path]::GetTempPath()) ("fcm-smoke-" + [guid]::NewGuid().ToString('N'))
    # [IO.Directory] is not affected by -WhatIf, unlike New-Item.
    $null = [IO.Directory]::CreateDirectory($script:TempDir)

    $dotEnv = Read-DotEnv -Path (Join-Path $script:RepoRoot '.env')
    $signingKey = Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_AUTH_SIGNING_KEY'
    $issuer = Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_AUTH_ISSUER' -DefaultValue 'ride-hailing-local'
    $audience = Get-DotEnvValue -Map $dotEnv -Key 'INTEGRATION_AUTH_AUDIENCE' -DefaultValue 'ride-hailing-mobile'
    if ([string]::IsNullOrWhiteSpace($signingKey)) {
        Fail 'INTEGRATION_AUTH_SIGNING_KEY is empty in .env. Generate an ephemeral local key; never commit it.'
    }
    if ([Text.Encoding]::UTF8.GetByteCount($signingKey) -lt 32) {
        Fail 'INTEGRATION_AUTH_SIGNING_KEY in .env is shorter than 32 bytes.'
    }
    if ($signingKey -match 'change-me|changeme|placeholder|example|replace-me|your-|todo|not-a-real|local-only-at-least') {
        Fail 'INTEGRATION_AUTH_SIGNING_KEY in .env is a known placeholder. Generate an ephemeral local key.'
    }
    $script:Secrets.Add($signingKey)
    $script:AuthIssuer = $issuer
    $script:AuthAudience = $audience
    $script:AuthSigningKey = $signingKey

    $pythonInfo = Resolve-Python
    $script:PythonExe = $pythonInfo.Path
    $script:PythonPrefix = @($pythonInfo.Prefix)
    $env:PYTHONUTF8 = '1'
    $env:INTEGRATION_AUTH_SIGNING_KEY = $signingKey
    $env:INTEGRATION_AUTH_ISSUER = $issuer
    $env:INTEGRATION_AUTH_AUDIENCE = $audience

    $script:Docker = (Get-Command docker.exe -ErrorAction SilentlyContinue).Source
    if (-not $script:Docker) { $script:Docker = (Get-Command docker -ErrorAction SilentlyContinue).Source }
    if (-not $script:Docker) { Fail 'docker CLI was not found.' }

    $script:Wsl = (Get-Command wsl.exe -ErrorAction SilentlyContinue).Source
    if (-not $script:Wsl) { $script:Wsl = (Get-Command wsl -ErrorAction SilentlyContinue).Source }
    $script:UseWsl = $false
    if ($script:Wsl) {
        $probe = Invoke-Checked -FilePath $script:Wsl -ArgumentList @('-d', $script:WslDistro, '-u', 'root', '--', 'true') -Label "WSL distro '$WslDistro'" -AllowFailure
        if ($probe.ExitCode -eq 0) { $script:UseWsl = $true }
        else { Write-Warn "WSL distro '$WslDistro' is unavailable; using native docker paths." }
    }
    if ($script:UseWsl) {
        $dockerProbe = Invoke-Checked -FilePath $script:Wsl -ArgumentList @('-d', $script:WslDistro, '-u', 'root', '--', 'docker', 'info', '--format', '{{.ServerVersion}}') -Label 'docker inside WSL' -AllowFailure
        if ($dockerProbe.ExitCode -ne 0) {
            Fail "Docker inside WSL '$WslDistro' is not responding. Start it or use a Docker Desktop context."
        }
    } else {
        $dockerProbe = Invoke-Checked -FilePath $script:Docker -ArgumentList @('info', '--format', '{{.ServerVersion}}') -Label 'docker CLI' -AllowFailure
        if ($dockerProbe.ExitCode -ne 0) { Fail 'The docker CLI cannot reach a daemon.' }
    }

    if ($script:RepoRoot.Contains("'")) { Fail 'The repository path contains a single quote; WSL quoting would be unsafe.' }
    if ($ProjectId -notmatch '^[A-Za-z0-9-]+$') { Fail "ProjectId '$ProjectId' is invalid." }

    Resolve-FcmSecret
    New-ComposeEnvFile
}

function Resolve-FcmSecret {
    if ([string]::IsNullOrWhiteSpace($ServiceAccountPath)) {
        $ServiceAccountPath = if ($env:FCM_SERVICE_ACCOUNT_PATH) { $env:FCM_SERVICE_ACCOUNT_PATH } else {
            'D:\trainfactory\ride-hailing-5451b-firebase-adminsdk-fbsvc-81021741b4.json'
        }
    }
    $serviceAccountFull = if (Test-Path -LiteralPath $ServiceAccountPath) { (Resolve-Path -LiteralPath $ServiceAccountPath).Path } else { $null }
    if ($serviceAccountFull) {
        if ($serviceAccountFull.StartsWith($script:RepoRoot, [StringComparison]::OrdinalIgnoreCase)) {
            Fail 'The service-account JSON must not live inside the repository.'
        }
        $rawJson = Get-Content -LiteralPath $serviceAccountFull -Raw
        $account = $null
        try { $account = $rawJson | ConvertFrom-Json } catch { Fail 'The service-account JSON is not valid JSON.' }
        if ($account.type -ne 'service_account' -or [string]::IsNullOrWhiteSpace($account.client_email) -or
            [string]::IsNullOrWhiteSpace($account.private_key)) {
            Fail 'The service-account JSON is missing service_account/client_email/private_key.'
        }
        if ($account.project_id -and $account.project_id -ne $ProjectId) {
            Fail "Service-account project_id '$($account.project_id)' does not match -ProjectId '$ProjectId'."
        }
        $script:Secrets.Add($rawJson)
        $script:Secrets.Add([string]$account.private_key)
        $script:UsedServiceAccount = $true
        $fileLeaf = Split-Path -Leaf $serviceAccountFull
        $secretDir = if ($SecretDirectory) { $SecretDirectory } else { Split-Path -Parent $serviceAccountFull }
        $script:ComposeServiceAccountFile = "/run/secrets/fcm/$fileLeaf"
        $script:ComposeAccessTokenFile = ''
        $script:SecretFileLeaf = $fileLeaf
        Write-Ok "Service-account JSON found outside the repository (project $ProjectId); it will be mounted read-only."
    } else {
        $fallback = if ($AccessTokenPath) { $AccessTokenPath } else {
            $baseDir = if ($SecretDirectory) { $SecretDirectory } else { Split-Path -Parent $ServiceAccountPath }
            Join-Path $baseDir 'access-token'
        }
        if (-not (Test-Path -LiteralPath $fallback)) {
            Fail "Service-account JSON not found at '$ServiceAccountPath' and no access-token fallback at '$fallback'."
        }
        $fallbackFull = (Resolve-Path -LiteralPath $fallback).Path
        if ($fallbackFull.StartsWith($script:RepoRoot, [StringComparison]::OrdinalIgnoreCase)) {
            Fail 'The FCM access-token file must not live inside the repository.'
        }
        $script:Secrets.Add((Get-Content -LiteralPath $fallbackFull -Raw).Trim())
        $script:UsedServiceAccount = $false
        $fileLeaf = Split-Path -Leaf $fallbackFull
        $secretDir = if ($SecretDirectory) { $SecretDirectory } else { Split-Path -Parent $fallbackFull }
        $script:ComposeServiceAccountFile = ''   # explicit empty: select the fallback
        $script:ComposeAccessTokenFile = "/run/secrets/fcm/$fileLeaf"
        $script:SecretFileLeaf = $fileLeaf
        Write-Warn 'Service-account JSON unavailable; using the legacy access-token fallback.'
    }
    if (-not (Test-Path -LiteralPath $secretDir)) { Fail "Secret directory '$secretDir' does not exist." }
    $script:SecretDir = (Resolve-Path -LiteralPath $secretDir).Path
    if ($script:SecretDir.StartsWith($script:RepoRoot, [StringComparison]::OrdinalIgnoreCase)) {
        Fail 'The FCM secret directory must not live inside the repository.'
    }
    if ($script:SecretDir.Contains("'")) { Fail 'The FCM secret directory contains a single quote; WSL quoting would be unsafe.' }
}

function New-ComposeEnvFile {
    $script:ComposeEnvPath = Join-Path $script:TempDir 'compose.env'
    $original = Get-Content -LiteralPath (Join-Path $script:RepoRoot '.env') -Raw
    $original = $original.Replace("`r`n", "`n").TrimEnd("`n")
    $secretDirForCompose = if ($script:UseWsl) { New-WslPath $script:SecretDir } else { $script:SecretDir }
    $lines = @(
        $original,
        '',
        '# Injected by scripts/demo/fcm-backend-smoke.ps1. Deleted on exit.',
        "AUTH_ISSUER=$($script:AuthIssuer)",
        "AUTH_AUDIENCE=$($script:AuthAudience)",
        "AUTH_SIGNING_KEY=$($script:AuthSigningKey)",
        "FCM_PROJECT_ID=$ProjectId",
        "FCM_SERVICE_ACCOUNT_FILE=$($script:ComposeServiceAccountFile)",
        "FCM_ACCESS_TOKEN_FILE=$($script:ComposeAccessTokenFile)",
        "FCM_SECRET_DIRECTORY=$secretDirForCompose"
    ) -join "`n"
    [IO.File]::WriteAllText($script:ComposeEnvPath, $lines + "`n", [Text.UTF8Encoding]::new($false))
    $script:ComposeEnvFileForTool = if ($script:UseWsl) { New-WslPath $script:ComposeEnvPath } else { $script:ComposeEnvPath }
}

function Assert-MainStackReady {
    $status = Test-HttpStatus -Url "$($script:GatewayUrl)/health/ready"
    if ($status -ne 200) {
        Fail ("Main integration stack is not ready at $($script:GatewayUrl)/health/ready (HTTP $status). " +
            'This script refuses to start the Notification worker until the main stack is healthy. ' +
            'Start the integration stack, or pass -GatewayBaseUrl when the gateway is mapped to another host port. ' +
            'The script never recreates/stops postgres, rabbitmq, trip, driver, matching or gateway and never resets their data.')
    }
    Write-Ok "Main integration stack ready at $($script:GatewayUrl)/health/ready"
}

function Start-NotificationWorker {
    if ($SkipNotificationStart) {
        Write-Warn 'Skipping compose up; probing the existing Notification worker.'
        Wait-HttpReady -Url "$($script:NotificationUrl)/health/live" -Name 'notification' -Attempts 15
    } else {
        Write-Step 'Starting/reconciling only the Notification worker (no dependencies)'
        $configResult = Invoke-Compose -Arguments 'config --quiet' -Label 'compose config validation'
        if ($configResult.Output) { Write-Host $configResult.Output }
        $buildFlag = if ($NoBuild) { '' } else { ' --build' }
        $upArgs = "up -d --no-deps$buildFlag notification"
        $upResult = Invoke-Compose -Arguments $upArgs -Label 'notification compose up'
        if ($upResult.Output) { Write-Host $upResult.Output }
        Write-Ok 'Notification compose service reconciled'
        Wait-HttpReady -Url "$($script:NotificationUrl)/health/live" -Name 'notification' -Attempts 30
    }

    $script:NotificationContainerId = Get-DockerContainerId -Service 'notification'
    if (-not $script:NotificationContainerId) {
        Fail 'The Notification container was not found in the integration project.'
    }
    $project = Get-ContainerEnvValue -ContainerId $script:NotificationContainerId -Key 'Fcm__ProjectId'
    $saFile = Get-ContainerEnvValue -ContainerId $script:NotificationContainerId -Key 'Fcm__ServiceAccountFile'
    $accessFile = Get-ContainerEnvValue -ContainerId $script:NotificationContainerId -Key 'Fcm__AccessTokenFile'
    $registration = Get-ContainerEnvValue -ContainerId $script:NotificationContainerId -Key 'Registration__Enabled'
    $messaging = Get-ContainerEnvValue -ContainerId $script:NotificationContainerId -Key 'Messaging__Enabled'
    if ($project -ne $ProjectId) { Fail "Notification worker Fcm__ProjectId is '$project', expected '$ProjectId'." }
    if ($registration -notin @('true', 'True')) { Fail 'Notification worker Registration__Enabled is not true.' }
    if ($messaging -notin @('true', 'True')) { Fail 'Notification worker Messaging__Enabled is not true.' }
    if ($script:UsedServiceAccount) {
        if ($saFile -ne $script:ComposeServiceAccountFile) {
            Fail "Notification worker Fcm__ServiceAccountFile is '$saFile', expected '$($script:ComposeServiceAccountFile)'."
        }
    } else {
        if (-not [string]::IsNullOrWhiteSpace($saFile)) {
            Fail "Notification worker Fcm__ServiceAccountFile is '$saFile'; expected empty for the access-token fallback."
        }
        if ($accessFile -ne $script:ComposeAccessTokenFile) {
            Fail "Notification worker Fcm__AccessTokenFile is '$accessFile', expected '$($script:ComposeAccessTokenFile)'."
        }
    }
    $containerFile = if ($script:UsedServiceAccount) { $script:ComposeServiceAccountFile } else { $script:ComposeAccessTokenFile }
    $readable = Invoke-DockerExec -ContainerId $script:NotificationContainerId `
        -Arguments @('test', '-r', $containerFile) -Label 'credential file readability' -AllowFailure
    if ($readable.ExitCode -ne 0) {
        Fail "The Notification worker cannot read the mounted credential file at $containerFile."
    }
    Write-Ok "Notification worker verified (project $ProjectId, credential file $containerFile, registration/messaging enabled)"
}

function Test-RegistrationContract {
    $subject = if ($RiderSubject) { $RiderSubject } else { 'fcm-smoke-' + [guid]::NewGuid().ToString('N').Substring(0, 8) }
    if ($subject -notmatch '^[A-Za-z0-9_.:-]{1,128}$') { Fail "RiderSubject '$subject' is invalid." }
    $script:RiderSubjectValue = $subject
    $installation = if ($InstallationId) {
        $parsed = [guid]::Empty
        if (-not [guid]::TryParse($InstallationId, [ref]$parsed)) { Fail "InstallationId '$InstallationId' is not a GUID." }
        $parsed.ToString('D')
    } else { [guid]::NewGuid().ToString('D') }
    $script:InstallationValue = $installation

    $isSynthetic = [string]::IsNullOrWhiteSpace($DeviceToken)
    if ($isSynthetic -and $UseDeviceTokenFromAdb) {
        Write-Step 'Reading the debug device FCM token via adb (never printed)'
        $DeviceToken = Get-DeviceTokenFromAdb
        $isSynthetic = $false
        Write-Ok "FCM token read from '$DeviceSerial' (value never printed)"
    }
    $tokenToRegister = if ($isSynthetic) { 'fcm-smoke-' + [guid]::NewGuid().ToString('N') } else { $DeviceToken }
    if (-not $isSynthetic) { $script:Secrets.Add($DeviceToken) }
    $script:RegisteredTokenKind = if ($isSynthetic) { 'synthetic' } else { 'real-device' }

    Write-Step "Minting a $TokenMinutes-minute Rider token (never printed)"
    $riderToken = New-RiderToken -Subject $subject -Minutes $TokenMinutes
    $script:RiderToken = $riderToken
    Write-Ok "Rider token minted for '$subject'"

    $base = "$($script:NotificationUrl)/notifications/installations/$installation"
    $auth = @{ Authorization = "Bearer $riderToken" }
    $body = @{ token = $tokenToRegister } | ConvertTo-Json -Compress

    Write-Step 'Exercising the real registration API'
    $put = Invoke-Api -Method 'PUT' -Uri $base -Headers $auth -Body $body
    if ($put.Status -notin @(200, 204)) { Fail "PUT registration returned HTTP $($put.Status)." }
    $script:PutStatus = $put.Status
    $script:RegistrationActive = $true
    Write-Ok "PUT registration -> $($put.Status)"

    $delete = Invoke-Api -Method 'DELETE' -Uri $base -Headers $auth
    if ($delete.Status -notin @(200, 204)) { Fail "DELETE registration returned HTTP $($delete.Status)." }
    $script:DeleteStatus = $delete.Status
    Write-Ok "DELETE registration -> $($delete.Status)"

    $anonymous = Invoke-Api -Method 'PUT' -Uri $base -Body $body
    if ($anonymous.Status -ne 401) { Fail "Unauthenticated PUT returned HTTP $($anonymous.Status), expected 401." }
    $script:AnonStatus = $anonymous.Status
    Write-Ok 'Unauthenticated PUT -> 401'

    $putAgain = Invoke-Api -Method 'PUT' -Uri $base -Headers $auth -Body $body
    if ($putAgain.Status -notin @(200, 204)) { Fail "Re-PUT registration returned HTTP $($putAgain.Status)." }
    $script:RePutStatus = $putAgain.Status
    Write-Ok "Re-PUT registration -> $($putAgain.Status) (left active for the backend-origin send)"
    $script:RegistrationActive = $true
    Write-Ok "Registered a $($script:RegisteredTokenKind) token for installation $installation"
}

function Stop-TestTrip {
    if (-not $script:TripId -or $KeepTrip -or -not $script:RiderToken) { return }
    Write-Step 'Cancelling the isolated test Trip (best effort)'
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        $current = Invoke-Api -Method 'GET' -Uri "$($script:GatewayUrl)/rides/$($script:TripId)" -Headers @{ Authorization = "Bearer $($script:RiderToken)" }
        $version = $script:TripVersion
        $state = ''
        if ($current.Status -eq 200) {
            try {
                $currentSnapshot = $current.Body | ConvertFrom-Json
                $version = [long]$currentSnapshot.statusVersion
                $state = [string]$currentSnapshot.state
            } catch { }
        }
        if ($state -in @('COMPLETED', 'CANCELLED', 'MATCH_FAILED')) {
            Write-Ok "Test Trip is already terminal ($state); no cancellation needed"
            $script:TripId = $null
            return
        }
        $cancelBody = @{ expectedVersion = $version } | ConvertTo-Json -Compress
        $cancelled = Invoke-Api -Method 'POST' -Uri "$($script:GatewayUrl)/rides/$($script:TripId)/cancel" `
            -Headers @{ Authorization = "Bearer $($script:RiderToken)" } -Body $cancelBody
        if ($cancelled.Status -eq 200) {
            Write-Ok 'Test Trip cancelled'
            $script:TripId = $null
            return
        }
        # 409/503 means the Trip advanced between the read and the command;
        # re-read and retry a bounded number of times. Never loop forever.
        if ($cancelled.Status -notin @(409, 503) -or $attempt -eq 3) {
            Write-Warn "Test Trip cancellation returned HTTP $($cancelled.Status); it may still be active. No further retry."
            $script:TripId = $null
            return
        }
        Start-Sleep -Seconds 1
    }
}

function Invoke-BackendOriginSend {
    Write-Step 'Creating one isolated Rider Trip to trigger the real Trip outbox notification'
    $ready = Test-HttpStatus -Url "$($script:GatewayUrl)/health/ready"
    if ($ready -ne 200) { Fail "Gateway is no longer ready (HTTP $ready); cannot trigger a backend-origin send." }
    $idem = [guid]::NewGuid().ToString('D')
    $body = @{
        pickup = @{ latitude = 21.0245; longitude = 105.8490 }
        dropoff = @{ latitude = 21.0285; longitude = 105.8542 }
    } | ConvertTo-Json -Compress
    $headers = @{
        Authorization = "Bearer $($script:RiderToken)"
        'Idempotency-Key' = $idem
    }
    $created = Invoke-Api -Method 'POST' -Uri "$($script:GatewayUrl)/rides" -Headers $headers -Body $body
    if ($created.Status -notin @(200, 201)) {
        Fail "POST /rides returned HTTP $($created.Status). Backend-origin send was not triggered. $(Protect-Output $created.Body)"
    }
    $snapshot = $created.Body | ConvertFrom-Json
    $tripId = [string]$snapshot.tripId
    if ([string]::IsNullOrWhiteSpace($tripId)) { Fail 'POST /rides returned no tripId.' }
    $script:TripId = $tripId
    $script:TripVersion = [long]$snapshot.statusVersion
    Write-Ok "Created test Trip $tripId (state=$($snapshot.state), version=$($script:TripVersion))"

    Write-Step "Waiting up to $SendTimeoutSeconds s for the backend-origin Notification job"
    $deadline = (Get-Date).AddSeconds($SendTimeoutSeconds)
    $job = $null
    while ((Get-Date) -lt $deadline) {
        $job = Get-NotificationJobState -TripId $tripId -Account $script:RiderSubjectValue
        if ($job -and ($job.State -ne 'Pending' -or $job.Attempts -gt 0)) { break }
        Start-Sleep -Seconds 2
    }
    $script:DeliveryState = if ($job) { $job.State } else { 'NoJob' }
    $script:DeliveryAttempts = if ($job) { $job.Attempts } else { 0 }

    if (-not $job) {
        $outbox = Get-TripOutboxState -TripId $tripId
        if ($outbox) {
            Write-Warn "No Notification job appeared. Trip outbox state=$($outbox.Status) attempts=$($outbox.Attempts) lastError=$($outbox.LastError)."
            if ($outbox.Status -ne 'Published' -and $outbox.Status -ne 'SENT') {
                Write-Warn 'Blocker: the Trip outbox did not publish NotificationRequested to notification.commands.v1.'
            } else {
                Write-Warn 'Blocker: the Notification worker did not enqueue a job (check registration active state, broker consume, and notification logs).'
            }
        } else {
            Write-Warn 'No Notification job appeared and the Trip outbox row could not be read.'
        }
    } else {
        Write-Ok "Backend-origin Notification job state=$($job.State) attempts=$($job.Attempts)"
        if ($job.State -eq 'Delivered') {
            Write-Ok 'Backend-origin FCM delivery is DELIVERED (real device token).'
        } elseif ($job.State -eq 'PermanentFailure' -and $script:RegisteredTokenKind -eq 'synthetic') {
            Write-Warn 'Backend-origin send was attempted, but FCM rejected the synthetic token (expected INVALID_ARGUMENT).'
            Write-Warn 'No delivery is claimed. Re-run with -DeviceToken <real FCM token> -RequireDelivery for a 200 proof.'
        } elseif ($job.State -eq 'PermanentFailure') {
            Write-Warn 'Backend-origin send reached FCM but the real device token was rejected or the payload was invalid.'
        } elseif ($job.State -eq 'Pending') {
            Write-Warn 'Backend-origin send is retryable (credential/network/5xx); no delivery is claimed yet.'
        }
    }

    if (-not $KeepTrip) {
        Stop-TestTrip
    }
}

function Complete-Cleanup {
    if ($script:RegistrationActive -and -not $KeepRegistration -and $script:RiderToken -and $script:InstallationValue) {
        $base = "$($script:NotificationUrl)/notifications/installations/$($script:InstallationValue)"
        $result = Invoke-Api -Method 'DELETE' -Uri $base -Headers @{ Authorization = "Bearer $($script:RiderToken)" }
        if ($result.Status -in @(200, 204)) {
            $script:RegistrationActive = $false
            Write-Ok 'Test installation deactivated'
        } else {
            Write-Warn "Cleanup DELETE registration returned HTTP $($result.Status); deactivate it manually if needed."
        }
    }
}

function Invoke-DryRun {
    Write-Step 'Dry run (-WhatIf): no containers started, no tokens minted, no APIs called'
    $status = Test-HttpStatus -Url "$($script:GatewayUrl)/health/ready"
    $gatewayText = if ($status -eq 200) { 'ready' } else { "not ready (HTTP $status)" }
    Write-Host "  Gateway            : $($script:GatewayUrl)/health/ready $gatewayText"
    Write-Host "  Notification       : $($script:NotificationUrl)/health/live (compose service notification, host port 8086)"
    Write-Host "  Project            : $ProjectId"
    Write-Host "  Credential         : $(if ($script:UsedServiceAccount) { 'service-account JSON (read-only directory mount)' } else { 'access-token fallback (read-only directory mount)' })"
    Write-Host "  Compose            : docker compose --env-file <temp> -p $ComposeProject -f compose.yaml -f compose.integration.yaml -f compose.notification.yaml up -d --no-deps$(if ($NoBuild) { '' } else { ' --build' }) notification"
    Write-Host "  Registration       : PUT 204 -> DELETE 204 -> anonymous PUT 401 -> PUT 204 (active)"
    Write-Host "  Device token       : $(if ($DeviceToken) { 'explicit -DeviceToken' } elseif ($UseDeviceTokenFromAdb) { "adb ($DeviceSerial), never printed" } else { 'synthetic (no delivery claim)' })"
    Write-Host "  Backend-origin     : POST /rides 201 -> Trip outbox NotificationRequested -> Notification job"
    Write-Host "  Expected outcome   : Delivered with -DeviceToken; otherwise PermanentFailure (synthetic token, FCM INVALID_ARGUMENT)"
    Write-Host "  RequireDelivery    : $([bool]$RequireDelivery)"
    if ($status -ne 200) {
        Write-Warn 'A real run would fail the main-stack readiness gate. Pass -GatewayBaseUrl if the gateway is on another port.'
    }
    Write-Step 'Validating compose configuration (read-only)'
    $configResult = Invoke-Compose -Arguments 'config --quiet' -Label 'compose config validation'
    if ($configResult.Output) { Write-Host $configResult.Output }
    Write-Ok 'Compose configuration is valid'
    Write-Host 'No containers, volumes, tokens or APIs were touched.'
}

function Invoke-Smoke {
    Write-Step 'Backend-origin FCM smoke test'
    Initialize-Prerequisites

    if ($script:WhatIf) {
        Invoke-DryRun
        return
    }

    if ($RegistrationOnly) {
        Write-Warn 'RegistrationOnly: skipping the main-stack readiness gate and the backend-origin Trip send.'
    } else {
        Assert-MainStackReady
    }
    try {
        Start-NotificationWorker
        Test-RegistrationContract
        if ($RegistrationOnly) {
            Write-Warn 'Backend-origin send was not exercised (RegistrationOnly). No delivery is claimed.'
            $script:DeliveryState = 'Skipped'
        } else {
            Invoke-BackendOriginSend
        }
    } finally {
        # Best-effort cleanup even when a probe fails midway. Both helpers are
        # no-ops when nothing was registered/created.
        Stop-TestTrip
        Complete-Cleanup
    }

    Write-Step 'Summary'
    Write-Host "  Notification worker : verified"
    Write-Host "  Registration        : $($script:PutStatus) / $($script:DeleteStatus) / $($script:AnonStatus) / $($script:RePutStatus)"
    Write-Host "  Backend-origin state: $($script:DeliveryState) (attempts $($script:DeliveryAttempts))"
    Write-Host "  Token kind          : $($script:RegisteredTokenKind)"
    if ($script:DeliveryState -eq 'Delivered') {
        Write-Ok 'Backend-origin FCM delivery confirmed.'
    } elseif ($script:DeliveryState -eq 'PermanentFailure' -and $script:RegisteredTokenKind -eq 'synthetic') {
        Write-Warn 'PARTIAL: backend-origin FCM call attempted; synthetic token rejected by FCM. No delivery claim.'
    } elseif ($script:DeliveryState -eq 'Skipped') {
        Write-Warn 'PARTIAL: registration contract only; backend-origin send not exercised.'
    } else {
        Write-Warn "PARTIAL: backend-origin state is '$($script:DeliveryState)'."
    }
    if ($RequireDelivery -and $script:DeliveryState -ne 'Delivered') {
        Fail "-RequireDelivery was set but the backend-origin outcome is '$($script:DeliveryState)'."
    }
}

try {
    Invoke-Smoke
} catch {
    Write-Host "ERROR: $(Protect-Output $_.Exception.Message)" -ForegroundColor Red
    $script:ExitCode = 1
} finally {
    if ($script:TempDir -and (Test-Path -LiteralPath $script:TempDir)) {
        try { [IO.Directory]::Delete($script:TempDir, $true) } catch { }
    }
}
exit $script:ExitCode
