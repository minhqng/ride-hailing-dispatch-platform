# D-W09-09 process-kill recovery proof (debug-only harness).
#
# What this proves:
#   - DataStore recovery marker survives a real `am force-stop`.
#   - Relaunch runs in a NEW PID, re-reads the marker, and re-runs the
#     canonical refetch through StartupRecoveryCoordinator.
#   - The recovered destination still identifies the same Trip and issues
#     zero CreateRide/CancelRide mutations.
#   - The production session path stays fail-closed (RequireAuthentication)
#     because production Identity is not wired.
#
# What this does NOT prove:
#   - System-initiated process death (LMK) rather than force-stop.
#   - Authenticated live-backend recovery. The "backend" here is a local
#     SharedPreferences fixture and the recovered session in fixture mode is
#     explicitly DEBUG-ONLY simulated.
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File android/scripts/w09-process-kill-proof.ps1
#   ... -SkipBuild   (reuse the currently installed debug APK)
#
# Requires: API 36 emulator/device (AVD Pixel_8), adb, debug build installed.

param(
    [string]$Adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    [switch]$SkipBuild
)

$ErrorActionPreference = "Stop"

$Package = "dev.ridehailing.mobile"
$Probe = "$Package/.debug.ProcessKillRecoveryProbeActivity"
$LogTag = "W09ProcessKillProbe"
$TripId = "00000000-0000-0000-0000-00000000c0de"
$TripState = "IN_PROGRESS"
$AndroidRoot = Split-Path $PSScriptRoot -Parent
$RepoRoot = Split-Path $AndroidRoot -Parent
$EvidenceDir = Join-Path $RepoRoot "evidence\member-d\w09-process-recovery\process-kill-artifacts"
$Stamp = Get-Date -Format "yyyyMMdd-HHmmss"

function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    # adb writes progress to stderr; do not turn that into a terminating
    # PowerShell error under ErrorActionPreference=Stop.
    $previous = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & $Adb @Arguments 2>&1 | Out-String
        $exit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
    if ($exit -ne 0) {
        throw "adb $($Arguments -join ' ') failed (exit $exit): $output"
    }
    return $output.Trim()
}

function Get-ProbeLog {
    return & $Adb logcat -d -s "${LogTag}:I" 2>&1 | Out-String
}

function Wait-ProbeLaunch {
    param([int]$Launch, [int]$TimeoutSeconds = 25)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $log = Get-ProbeLog
        if ($log -match "launch=$Launch\s") { return $log }
        Start-Sleep -Milliseconds 500
    }
    throw "Probe launch $Launch did not appear within $TimeoutSeconds s. Log:`n$(Get-ProbeLog)"
}

function Get-ProbePid {
    $raw = & $Adb shell pidof $Package 2>&1 | Out-String
    return $raw.Trim()
}

function Save-UiDump {
    param([string]$Name)
    $remote = "/data/local/tmp/$Name.xml"
    $local = Join-Path $EvidenceDir "$Name.xml"
    $dumpOutput = ""
    for ($attempt = 1; $attempt -le 5; $attempt++) {
        $dumpOutput = Invoke-Adb shell uiautomator dump $remote
        if ($dumpOutput -match "dumped") { break }
        Start-Sleep -Seconds 1
    }
    if ($dumpOutput -notmatch "dumped") {
        throw "uiautomator dump failed for $Name after 5 attempts: $dumpOutput"
    }
    Invoke-Adb pull $remote $local | Out-Null
    Invoke-Adb shell rm $remote | Out-Null
    $xml = Get-Content -Raw -LiteralPath $local
    $texts = [regex]::Matches($xml, 'text="([^"]*)"') |
        ForEach-Object { $_.Groups[1].Value } |
        Where-Object { $_ -ne "" }
    $texts | Set-Content -Encoding UTF8 (Join-Path $EvidenceDir "$Name.txt")
    return ($texts -join "`n")
}

function Assert-Contains {
    param([string]$Haystack, [string]$Needle, [string]$Label)
    if (-not $Haystack.Contains($Needle)) {
        throw "$Label missing expected text: $Needle`nActual:`n$Haystack"
    }
}

function Parse-Field {
    param([string]$Line, [string]$Field)
    $match = [regex]::Match($Line, "(?:^|\s)$([regex]::Escape($Field))=([^\s]*)")
    if (-not $match.Success) { throw "Field $Field missing from: $Line" }
    return $match.Groups[1].Value
}

if (-not (Test-Path -LiteralPath $Adb)) {
    throw "adb not found at $Adb. Pass -Adb <path>."
}
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null

$devices = & $Adb devices 2>&1 | Out-String
if ($devices -notmatch "`tdevice") {
    throw "No attached device/emulator. Start AVD Pixel_8 first.`n$devices"
}
$sdk = Invoke-Adb shell getprop ro.build.version.sdk
if ($sdk -ne "36") {
    throw "Expected API 36 device, found API $sdk."
}
$previousHideDialogs = (Invoke-Adb shell settings get global hide_error_dialogs).Trim()
if ($previousHideDialogs -ne "1") {
    Invoke-Adb shell settings put global hide_error_dialogs 1 | Out-Null
}

Write-Host "D-W09-09 process-kill proof on API $sdk"
Write-Host "Evidence: $EvidenceDir"

try {
    if (-not $SkipBuild) {
        Push-Location $AndroidRoot
        try {
            & .\gradlew.bat :app:installDebug --console=plain --no-daemon
            if ($LASTEXITCODE -ne 0) { throw "installDebug failed with exit $LASTEXITCODE" }
        } finally {
            Pop-Location
        }
    }

    Write-Host "Resetting app data and log buffer..."
    Invoke-Adb shell pm clear $Package | Out-Null
    Invoke-Adb -Arguments @("logcat", "-c") | Out-Null

    Write-Host "Seed launch (fixture session, marker + fixture trip)..."
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe,
        "--es", "seed_marker", $TripId,
        "--es", "seed_fixture_trip", $TripId,
        "--es", "seed_fixture_state", $TripState,
        "--ez", "fixture_session", "true"
    ) | Out-Null
    $log1 = Wait-ProbeLaunch -Launch 1
    Start-Sleep -Seconds 1
    $beforePid = Get-ProbePid
    if ([string]::IsNullOrWhiteSpace($beforePid)) { throw "Before PID is empty" }
    $ui1 = Save-UiDump -Name "probe-before-$Stamp"
    $line1 = ($log1 -split "`n" | Where-Object { $_ -match "launch=1\s" } | Select-Object -Last 1).Trim()

    Write-Host "Force-stopping PID $beforePid (am force-stop, not system LMK)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 2
    $stoppedPid = Get-ProbePid
    if (-not [string]::IsNullOrWhiteSpace($stoppedPid)) {
        throw "Process still alive after force-stop: $stoppedPid"
    }

    Write-Host "Relaunch in a new process (fixture session, no reseeding)..."
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe, "--ez", "fixture_session", "true"
    ) | Out-Null
    $log2 = Wait-ProbeLaunch -Launch 2
    Start-Sleep -Seconds 1
    $afterPid = Get-ProbePid
    if ([string]::IsNullOrWhiteSpace($afterPid)) { throw "After PID is empty" }
    if ($beforePid -eq $afterPid) { throw "PID did not change across force-stop: $beforePid" }
    $ui2 = Save-UiDump -Name "probe-after-$Stamp"
    $line2 = ($log2 -split "`n" | Where-Object { $_ -match "launch=2\s" } | Select-Object -Last 1).Trim()

    Write-Host "Production-session launch (fail-closed check, fresh PID)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 1
    Invoke-Adb -Arguments @("shell", "am", "start", "-W", "-n", $Probe) | Out-Null
    $log3 = Wait-ProbeLaunch -Launch 3
    Start-Sleep -Seconds 1
    $line3 = ($log3 -split "`n" | Where-Object { $_ -match "launch=3\s" } | Select-Object -Last 1).Trim()
    $ui3 = Save-UiDump -Name "probe-production-$Stamp"

    # Structural assertions from the probe's own log lines.
    Assert-Contains $line1 "mode=fixture_session" "Seed launch mode"
    Assert-Contains $line1 "markerBefore=$TripId" "Seed launch markerBefore"
    Assert-Contains $line1 "plan=RiderActiveTrip(tripId=$TripId)" "Seed launch plan"
    Assert-Contains $line1 "canonical=$TripId" "Seed launch canonical"
    Assert-Contains $line1 "fixture=$TripId" "Seed launch fixture"
    Assert-Contains $line1 "creates=0" "Seed launch create counter"
    Assert-Contains $line1 "cancels=0" "Seed launch cancel counter"
    Assert-Contains $line1 "session=Authenticated(role=RIDER)" "Seed launch simulated session"

    Assert-Contains $line2 "mode=fixture_session" "Relaunch mode"
    Assert-Contains $line2 "markerBefore=$TripId" "Relaunch persisted marker"
    Assert-Contains $line2 "markerAfter=$TripId" "Relaunch marker retention"
    Assert-Contains $line2 "plan=RiderActiveTrip(tripId=$TripId)" "Relaunch plan"
    Assert-Contains $line2 "canonical=$TripId" "Relaunch canonical refetch"
    Assert-Contains $line2 "fixture=$TripId" "Relaunch fixture pre-state"
    Assert-Contains $line2 "creates=0" "Relaunch create counter"
    Assert-Contains $line2 "cancels=0" "Relaunch cancel counter"

    Assert-Contains $line3 "mode=production_session" "Production mode"
    Assert-Contains $line3 "session=Unauthenticated" "Production session"
    Assert-Contains $line3 "plan=RequireAuthentication" "Production fail-closed plan"
    Assert-Contains $line3 "markerBefore=$TripId" "Production marker retention"
    Assert-Contains $line3 "creates=0" "Production create counter"
    Assert-Contains $line3 "cancels=0" "Production cancel counter"

    Assert-Contains $ui2 "PROBE_COMPLETE" "Relaunch UI"
    Assert-Contains $ui2 "Canonical trip: $TripId" "Relaunch UI canonical trip"
    Assert-Contains $ui2 "Plan: RiderActiveTrip(tripId=$TripId)" "Relaunch UI plan"
    Assert-Contains $ui2 "Marker after: $TripId" "Relaunch UI marker"
    Assert-Contains $ui2 "Mutation calls: create=0 cancel=0" "Relaunch UI mutation counters"
    Assert-Contains $ui3 "Plan: RequireAuthentication" "Production UI fail-closed plan"

    $fullLog = Get-ProbeLog
    $fullLog | Set-Content -Encoding UTF8 (Join-Path $EvidenceDir "probe-log-$Stamp.txt")

    $summary = @"
# D-W09-09 process-kill proof - $Stamp

- Device API: $sdk
- Package: $Package
- Probe component: $Probe
- Session mode for recovery: DEBUG-ONLY fixture Rider session
- Backend: local SharedPreferences fixture (NOT a live backend)
- Kill method: adb shell am force-stop $Package (explicit force-stop, not system LMK)
- Before PID: $beforePid
- Stopped PID after force-stop: (empty)
- After PID: $afterPid
- Marker before: $TripId
- Marker after: $TripId
- Fixture pre-state: $TripId / $TripState
- Canonical refetched Trip: $TripId
- Recovered plan: RiderActiveTrip(tripId=$TripId)
- CreateRide calls: 0
- CancelRide calls: 0
- Production-session plan: RequireAuthentication (Identity fail-closed)

## Seed launch

$line1

## Relaunch after force-stop

$line2

## Production-session launch

$line3

## Interpretation

DataStore survived the force-stop, the relaunch used a different PID, the
canonical refetch still resolved the same Trip, and no business mutation was
issued. This is force-stop durability, not a system-LMK proof, and the fixture
session is not production authentication. See the W09 evidence document for
the exact limitation statement.
"@
    $summaryPath = Join-Path $EvidenceDir "process-kill-summary-$Stamp.md"
    $summary | Set-Content -Encoding UTF8 $summaryPath
    Write-Host ""
    Write-Host $summary
    Write-Host "Summary written to $summaryPath"
} finally {
    Write-Host "Cleaning probe app data (marker + fixture)..."
    try { & $Adb shell pm clear $Package | Out-Null } catch { Write-Warning "Cleanup failed: $_" }
    if ($previousHideDialogs -ne "1") {
        try { & $Adb shell settings put global hide_error_dialogs 0 | Out-Null }
        catch { Write-Warning "hide_error_dialogs cleanup failed: $_" }
    }
}
