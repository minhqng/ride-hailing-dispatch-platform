# TỚI demo one-shot: stack -> tunnel -> APK -> (optional) install on phone
#
# Usage:
#   pwsh -NoProfile -File scripts/demo/start-demo.ps1
#   pwsh -NoProfile -File scripts/demo/start-demo.ps1 -SkipBuild -GatewayUrl https://xxx.trycloudflare.com
#   pwsh -NoProfile -File scripts/demo/start-demo.ps1 -Serial emulator-5554
#
# Requires: WSL distro Ubuntu-24.04 with Docker installed, Android SDK (ANDROID_HOME or
# %USERPROFILE%\Android\Sdk), cloudflared at $CloudflaredPath, demo keystore at $KeystorePath.
[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [string]$GatewayUrl = '',
    [string]$Serial = '',
    [string]$WslDistro = 'Ubuntu-24.04',
    [string]$CloudflaredPath = (Join-Path $env:USERPROFILE 'toi-demo-tools\cloudflared.exe'),
    [string]$KeystorePath = (Join-Path $env:USERPROFILE 'toi-demo-keystore.jks'),
    [string]$KeystorePass = 'toi-demo-pass',
    [string]$KeystoreAlias = 'toi-demo',
    [string]$OutApk = (Join-Path $env:USERPROFILE 'toi-demo\TOI-demo.apk')
)

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$android = Join-Path $repo 'android'
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = Join-Path $env:USERPROFILE 'Android\Sdk' }
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$buildTools = Join-Path $env:ANDROID_HOME 'build-tools\37.0.0'

# WSL2 idles the VM down when no wsl.exe client is attached. That kills the
# containers mid-demo and makes the quick tunnel answer 502 for a few minutes
# until the next command restarts the VM. Pin a hidden keep-alive session.
if (-not (Get-CimInstance Win32_Process -Filter "Name='wsl.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match 'sleep 100000' })) {
    Start-Process -FilePath 'wsl.exe' `
        -ArgumentList @('-d', $WslDistro, '-u', 'root', '-e', 'bash', '-lc', 'sleep 100000') `
        -WindowStyle Hidden | Out-Null
}

function Say($m) { Write-Host "[demo] $m" }

# 1. Docker inside WSL
Say 'starting WSL docker'
wsl.exe -d $WslDistro -u root -e bash -lc "systemctl start docker docker-tcp; sleep 4; docker ps >/dev/null" | Out-Null
$wslIp = (wsl.exe -d $WslDistro -e bash -lc "hostname -I" 2>&1).Trim().Split(' ')[0]
if (-not $wslIp) { throw 'Could not read the WSL IP.' }
$env:DOCKER_HOST = "tcp://${wslIp}:2375"
$env:DOCKER_CONFIG = Join-Path $env:TEMP 'docker-config-wsl'

# 1b. Refresh integration service tokens (default mint TTL is 15 minutes, which
# kills matching mid-demo). Mint 12h tokens and write them back to .env first.
Say 'refreshing service tokens (12h)'
$envFile = Join-Path $repo '.env'
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        if ($_ -match '^([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
            [Environment]::SetEnvironmentVariable($matches[1], $matches[2], 'Process')
        }
    }
    $mint = Join-Path $repo 'scripts\local-integration\mint-token.py'
    $tripToken = (& python $mint --role TripService --subject trip-service --minutes 720 2>$null | Select-Object -Last 1)
    $driverToken = (& python $mint --role DriverService --subject driver-service --minutes 720 2>$null | Select-Object -Last 1)
    $matchingToken = (& python $mint --role MatchingService --subject matching-service --minutes 720 2>$null | Select-Object -Last 1)
    if ($tripToken -and $driverToken -and $matchingToken) {
        $lines = Get-Content $envFile
        $lines = $lines -replace '^INTEGRATION_TRIP_SERVICE_TOKEN=.*', "INTEGRATION_TRIP_SERVICE_TOKEN=$tripToken"
        $lines = $lines -replace '^INTEGRATION_DRIVER_SERVICE_TOKEN=.*', "INTEGRATION_DRIVER_SERVICE_TOKEN=$driverToken"
        $lines = $lines -replace '^INTEGRATION_MATCHING_SERVICE_TOKEN=.*', "INTEGRATION_MATCHING_SERVICE_TOKEN=$matchingToken"
        Set-Content $envFile -Value $lines -Encoding utf8
        Say 'service tokens refreshed (720 minutes)'
    } else {
        Say 'WARNING: could not mint service tokens; matching may fail after 15 minutes'
    }
}

# 2. Compose up
$repoLinux = $repo.Replace('C:\', '/mnt/c/').Replace('\', '/')
Say 'compose up'
wsl.exe -d $WslDistro -u root -e bash -lc "cd '$repoLinux' && docker compose -p ride-hailing-mobile-integration -f compose.yaml -f compose.integration.yaml up -d" | Out-Null

# 2b. Ensure the demo driver row exists (idempotent)
Say 'checking demo driver row'
$pg = (& docker ps --filter 'label=com.docker.compose.service=postgres' --format '{{.ID}}' | Select-Object -First 1)
if ($pg) {
    $count = (& docker exec $pg psql -U postgres -d driver_db -tAc "select count(*) from drivers where driver_id='driver-demo@toi.local'" 2>$null | Select-Object -First 1)
    if ([int]$count -eq 0) {
        Say 'seeding driver-demo'
        & pwsh -NoProfile -File (Join-Path $PSScriptRoot 'seed-demo.ps1') -DriverId 'driver-demo@toi.local' -PostgresContainer $pg -WslDistro ''
    }
}

# 3. Wait for gateway
Say 'waiting for gateway :8090'$ready = $false
for ($i = 0; $i -lt 40; $i++) {
    try {
        $r = Invoke-WebRequest 'http://127.0.0.1:8090/health/ready' -TimeoutSec 3 -UseBasicParsing
        if ($r.StatusCode -eq 200) { $ready = $true; break }
    } catch { }
    Start-Sleep -Seconds 2
}
if (-not $ready) { throw 'Gateway did not become ready. Check: wsl -d Ubuntu-24.04 -u root -e docker ps' }

# 4. Tunnel
if ([string]::IsNullOrWhiteSpace($GatewayUrl)) {
    Say 'starting cloudflared quick tunnel'
    Get-Process cloudflared -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    $log = Join-Path $env:TEMP "toi-tunnel-$(Get-Date -Format HHmmss).log"
    Start-Process -FilePath $CloudflaredPath -ArgumentList @(
        'tunnel', '--url', 'http://127.0.0.1:8090', '--no-autoupdate', '--logfile', $log
    ) -WindowStyle Hidden | Out-Null
    for ($i = 0; $i -lt 30; $i++) {
        Start-Sleep -Seconds 2
        if (Test-Path $log) {
            $m = Select-String -Path $log -Pattern 'https://[a-z0-9-]+\.trycloudflare\.com' | Select-Object -Last 1
            if ($m) { $GatewayUrl = $m.Matches.Value; break }
            if (Select-String -Path $log -Pattern '429|Tunnelstore request failed' -Quiet) {
                throw 'Cloudflare quick tunnel is rate-limited (429). Retry in ~30-60 minutes, or pass -GatewayUrl with an existing tunnel.'
            }
        }
    }
    if ([string]::IsNullOrWhiteSpace($GatewayUrl)) { throw "Tunnel URL not found. Log: $log" }
}
Say "gateway url: $GatewayUrl"
$health = (Invoke-WebRequest "$GatewayUrl/health/ready" -TimeoutSec 20 -UseBasicParsing).StatusCode
if ($health -ne 200) { throw "Tunnel health check failed: $health" }

# 5. Build + sign
if (-not $SkipBuild) {
    Say 'building qaRelease (this takes ~3 minutes)'
    Push-Location $android
    try {
        & .\gradlew.bat :app:assembleQaRelease `
            "-PqaGatewayBaseUrl=$GatewayUrl/" `
            "-PqaIdentityBaseUrl=$GatewayUrl/" `
            --no-daemon --max-workers=1 `
            '-Dorg.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=768m' `
            --console=plain
        if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed.' }
    } finally { Pop-Location }

    $apkDir = Join-Path $android 'app\build\outputs\apk\qaRelease'
    $unsigned = Join-Path $apkDir 'app-qaRelease-unsigned.apk'
    $aligned = Join-Path $apkDir 'app-qaRelease-aligned.apk'
    Say 'aligning + signing'
    & (Join-Path $buildTools 'zipalign.exe') -f -p 4 $unsigned $aligned | Out-Null
    & (Join-Path $buildTools 'apksigner.bat') sign `
        --ks $KeystorePath --ks-pass "pass:$KeystorePass" `
        --key-pass "pass:$KeystorePass" --ks-key-alias $KeystoreAlias `
        --out $OutApk $aligned | Out-Null
    Say "apk: $OutApk"
    Say ("sha256: " + (Get-FileHash $OutApk -Algorithm SHA256).Hash.ToLower())
}

# 6. Install on device if present
$devices = & $adb devices | Select-String 'device$'
if ($Serial) {
    Say "installing on $Serial"
    & $adb -s $Serial install -r $OutApk | Select-Object -Last 1
    foreach ($p in 'ACCESS_FINE_LOCATION', 'ACCESS_COARSE_LOCATION', 'POST_NOTIFICATIONS') {
        & $adb -s $Serial shell pm grant dev.ridehailing.mobile.qa "android.permission.$p" 2>$null
    }
    & $adb -s $Serial shell am start -n 'dev.ridehailing.mobile.qa/dev.ridehailing.mobile.MainActivity' | Out-Null
} elseif ($devices) {
    Say 'device detected; re-run with -Serial <id> to install automatically'
}

# 7. Summary
Say ''
Say 'READY'
Say "  gateway : $GatewayUrl"
Say '  rider   : rider-demo@toi.local / RiderDemo123!'
Say '  driver  : driver-demo@toi.local / DriverDemo123!'
Say '  apk     : ' + $OutApk
Say '  tips    : driver must be seeded in driver_db (scripts/demo/seed-demo.ps1)'
