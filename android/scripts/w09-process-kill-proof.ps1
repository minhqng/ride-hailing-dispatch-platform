# D-W09-09 process-kill recovery proof (debug-only harness), extended for the
# D-W13 rider-state scenarios (02: MATCHING, 03: RECOVERING).
#
# What this proves:
#   - DataStore recovery marker survives a real `am force-stop`.
#   - Relaunch runs in a NEW PID, re-reads the marker, and re-runs the
#     canonical refetch through StartupRecoveryCoordinator.
#   - The canonical refetch serves the seeded scenario state, not merely the
#     pre-seeded preference string (asserted from what the fixture repository
#     itself returned).
#   - The recovered destination still identifies the same Trip and issues
#     zero CreateRide/CancelRide mutations.
#   - The production session path stays fail-closed (RequireAuthentication)
#     because production Identity is not wired, and never touches a repository.
#
# Observation contract (negative scenarios, replayed against a fake-ADB
# fixture under android/scripts/test/w09-harness-contract/):
#   - A PID-absence observation is only NOT_RUNNING when the expected
#     `pidof` no-process outcome is established with a confirmed device
#     transport: exit 1, empty stdout, empty stderr. ADB offline, device
#     disconnect, unexpected stderr, malformed PID, unknown exit codes and
#     deadline timeouts are ERROR/UNCERTAINTY and never proof of death.
#   - A host call that exceeds its deadline is killed and is NEVER
#     reclassified as an ordinary successful read merely because the
#     terminated process afterwards yields exit code/output.
#   - Cleanup targets the selected serial only and verifies exit codes; a
#     failed restore is reported via exit code 2 (primary proof unaffected)
#     and never silently read as success.
#
# What this does NOT prove:
#   - System-initiated process death (LMK) rather than force-stop.
#   - Authenticated live-backend recovery. The "backend" here is a local
#     SharedPreferences fixture and the recovered session in fixture mode is
#     explicitly DEBUG-ONLY simulated.
#   - Server matching lifecycle for a MATCHING-seeded Trip (Member A owns the
#     transport semantics); no rescue signature is fabricated or verified for
#     a RECOVERING-seeded Trip.
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File android/scripts/w09-process-kill-proof.ps1
#   ... -SkipBuild   (reuse the currently installed debug APK)
#   ... -Scenario MATCHING | RECOVERING   (rider-state scenario probe)
#   ... -AdbSerial <serial>               (mandatory when >1 device is online)
#   ... -EvidencePath <dir>               (override artifact destination)
#   All scenarios (including the IN_PROGRESS control) record under the W13
#   evidence tree by default; the historical W09 evidence tree is never
#   appended to.
#
# Exit codes: 0 = proof passed and cleanup/restore verified;
#             1 = proof failed (honest failure, never an absence inference);
#             2 = proof passed but one or more cleanup/restore steps failed.
#
# Requires: API 36 emulator/device (AVD Pixel_8), adb, debug build installed.

param(
    [string]$Adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe",
    [switch]$SkipBuild,
    [ValidateSet(
        "IN_PROGRESS", "MATCHING", "RECOVERING",
        "DRIVER_AVAILABLE", "DRIVER_AVAILABLE_ACTIVE_FGS",
        "DRIVER_OFFER", "DRIVER_OFFER_UNAVAILABLE",
        "DRIVER_ACCEPTED", "DRIVER_READY_TO_START", "DRIVER_IN_PROGRESS",
        "DRIVER_SUPERSEDED", "DRIVER_MISSING_MARKER", "DRIVER_UNKNOWN_READ",
        "DRIVER_WRONG_ROLE"
    )]
    [string]$Scenario = "IN_PROGRESS",
    [string]$AdbSerial = "",
    [string]$EvidencePath = ""
)

$ErrorActionPreference = "Stop"

$Package = "dev.ridehailing.mobile"
$Probe = "$Package/.debug.ProcessKillRecoveryProbeActivity"
$LogTag = "W09ProcessKillProbe"
$TripId = "00000000-0000-0000-0000-00000000c0de"
$TripState = $Scenario
$AndroidRoot = Split-Path $PSScriptRoot -Parent
$RepoRoot = Split-Path $AndroidRoot -Parent
# Every scenario records under the W13 evidence tree by default; the
# historical W09 evidence tree is never appended to. An explicit
# -EvidencePath always wins.
if ($EvidencePath -ne "") {
    $EvidenceDir = $EvidencePath
} else {
    $EvidenceDir = Join-Path $RepoRoot "evidence\member-d\w13-rider-recovery\harness-artifacts"
}
$Stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$script:CleanupFailures = New-Object System.Collections.Generic.List[string]
$script:PrimaryProofPassed = $false
$script:TargetSelected = $false
$script:HideDialogsModified = $false
# While-in-use permissions the ACTIVE-FGS driver scenario grants for its
# DEBUG-ONLY fixture session; the shared cleanup revokes them after the run.
$script:DriverFixturePermissions = @(
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.POST_NOTIFICATIONS"
)
$script:RemoteUiPaths = New-Object System.Collections.Generic.List[string]

function Get-AdbSerialArgs {
    if ($AdbSerial -ne "") { return @("-s", $AdbSerial) }
    return @()
}

function ConvertTo-NativeArgument {
    param([AllowEmptyString()][string]$Value)
    # Preserve argument boundaries on Windows, including paths with spaces
    # and backslashes immediately before a quote or the closing delimiter.
    return '"' + [regex]::Replace([regex]::Replace($Value, '(\\*)"', '$1$1\"'), '(\\+)$', '$1$1') + '"'
}

function Invoke-AdbCaptured {
    # Bounded adb invocation that reports EVERY outcome dimension separately
    # so no caller conflates a timeout or transport failure with a valid
    # result:
    #   CompletedWithinDeadline -- the child finished inside the deadline.
    #   TimedOut / KilledByHarness / TerminatedAfterKill -- a call that ran
    #     past the deadline is killed; its exit code afterwards is a
    #     termination artifact (ExitCodeUsable = $false), not a command
    #     outcome, so it can never be read as success or as absence.
    #   StdoutOutcome/StderrOutcome -- output collection is bounded too; a
    #     surviving grandchild holding an inherited pipe cannot make the
    #     caller wait forever after process death.
    param(
        [Parameter(Position = 0, ValueFromRemainingArguments = $true)][string[]]$Arguments,
        [ValidateRange(1, 120)][int]$TimeoutSeconds = 20,
        [ValidateRange(1, 5000)][int]$OutputTimeoutMilliseconds = 1000
    )
    # adb writes progress to stderr; do not turn that into a terminating
    # PowerShell error under ErrorActionPreference=Stop.
    $previous = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $Adb
    $psi.Arguments = (@(Get-AdbSerialArgs) + $Arguments | ForEach-Object { ConvertTo-NativeArgument $_ }) -join " "
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $result = [pscustomobject]@{
        Arguments = (@(Get-AdbSerialArgs) + $Arguments) -join " "
        CompletedWithinDeadline = $false
        TimedOut = $false
        KilledByHarness = $false
        TerminatedAfterKill = $false
        TerminationError = ""
        ExitCode = $null
        ExitCodeUsable = $false
        Stdout = ""
        Stderr = ""
        StdoutOutcome = "NotCollected"
        StderrOutcome = "NotCollected"
    }
    $process = $null
    try {
        $process = [System.Diagnostics.Process]::Start($psi)
        $outTask = $process.StandardOutput.ReadToEndAsync()
        $errTask = $process.StandardError.ReadToEndAsync()
        $result.CompletedWithinDeadline = $process.WaitForExit($TimeoutSeconds * 1000)
        if (-not $result.CompletedWithinDeadline) {
            $result.TimedOut = $true
            # Kill only this invocation's process tree; a test shim can own a
            # child which otherwise keeps the redirected pipe open after exit.
            $killer = New-Object System.Diagnostics.Process
            $killer.StartInfo.FileName = "$env:SystemRoot\System32\taskkill.exe"
            $killer.StartInfo.Arguments = "/PID $($process.Id) /T /F"
            $killer.StartInfo.UseShellExecute = $false
            $killer.StartInfo.CreateNoWindow = $true
            $killer.StartInfo.RedirectStandardOutput = $true
            $killer.StartInfo.RedirectStandardError = $true
            try {
                $null = $killer.Start()
                if (-not $killer.WaitForExit(1000)) { $killer.Kill() }
                $result.KilledByHarness = $process.HasExited
                if (-not $result.KilledByHarness) { $process.Kill(); $result.KilledByHarness = $true }
            } catch { $result.TerminationError = $_.Exception.Message }
            finally { $killer.Dispose() }
            $result.TerminatedAfterKill = $process.WaitForExit(1000)
        }
        # ReadToEndAsync tasks are bounded separately; do not use the
        # parameterless WaitForExit overload to wait on inherited pipes.
        if ($result.CompletedWithinDeadline -or $result.TerminatedAfterKill) {
            try {
                $result.ExitCode = $process.ExitCode
                $result.ExitCodeUsable = $result.CompletedWithinDeadline -and -not $result.TimedOut
            } catch { }
        }
        # Bounded collection AFTER process exit: an inherited-pipe grandchild
        # can block ReadToEndAsync forever even though adb itself died;
        # treat that as Incomplete rather than waiting unbounded.
        $collected = [System.Threading.Tasks.Task]::WaitAll(@($outTask, $errTask), $OutputTimeoutMilliseconds)
        if ($collected) {
            try {
                $result.Stdout = $outTask.Result
                $result.Stderr = $errTask.Result
                $result.StdoutOutcome = "Captured"
                $result.StderrOutcome = "Captured"
            } catch {
                $result.StdoutOutcome = "CollectionFault"
                $result.StderrOutcome = "CollectionFault"
            }
        } else {
            $result.StdoutOutcome = "IncompleteAfterExit"
            $result.StderrOutcome = "IncompleteAfterExit"
        }
        if ($result.StdoutOutcome -ne "Captured" -or $result.StderrOutcome -ne "Captured") {
            $result.ExitCodeUsable = $false
        }
    } finally {
        $ErrorActionPreference = $previous
        try { $process.Dispose() } catch { }
    }
    return $result
}

function Invoke-Adb {
    param(
        [Parameter(Position = 0, ValueFromRemainingArguments = $true)][string[]]$Arguments,
        [int]$TimeoutSeconds = 20
    )
    $r = Invoke-AdbCaptured -Arguments $Arguments -TimeoutSeconds $TimeoutSeconds
    if ($r.TimedOut) {
        # A call that exceeded its deadline is never reclassified as an
        # ordinary successful (or empty-but-valid) read because the harness
        # afterwards killed the stuck process.
        throw "adb $($r.Arguments) exceeded ${TimeoutSeconds}s: the device read appeared wedged; the process was killed and the invocation failed honestly."
    }
    if (-not $r.ExitCodeUsable) {
        throw "adb $($r.Arguments) produced no usable exit code (timed out: $($r.TimedOut), killed: $($r.KilledByHarness), terminated after kill: $($r.TerminatedAfterKill))."
    }
    if ($r.ExitCode -ne 0) {
        throw "adb $($r.Arguments) failed (exit $($r.ExitCode)): $($r.Stdout) $($r.Stderr)"
    }
    return ($r.Stdout + $r.Stderr).Trim()
}

function Get-LocationFgsObservation {
    # Classifies a bounded package-scoped `dumpsys activity services` capture
    # for the app's location foreground service. Every failure dimension gets
    # its own label so no caller can mistake a dead transport, a deadline
    # kill, a truncated pipe or a malformed payload for a verified absence:
    #   FGS_PRESENT / FGS_ABSENT_VERIFIED / ADB_ERROR / COMMAND_TIMEOUT /
    #   MALFORMED_OUTPUT / INCOMPLETE_OUTPUT
    # Presence is matched only against the target service's own ServiceRecord
    # line as observed on a real API 36 device:
    #   * ServiceRecord{1d0ca39 u0 dev.ridehailing.mobile/.service.LocationForegroundService c:...
    param(
        [Parameter(Mandatory)][pscustomobject]$Capture,
        [Parameter(Mandatory)][string]$Package
    )
    if ($Capture.TimedOut) {
        return @{ State = "COMMAND_TIMEOUT"; Detail = "dumpsys exceeded its deadline and was killed; no absence inference is possible" }
    }
    if ($Capture.StdoutOutcome -ne "Captured" -or $Capture.StderrOutcome -ne "Captured") {
        return @{ State = "INCOMPLETE_OUTPUT"; Detail = "stream collection incomplete (stdout=$($Capture.StdoutOutcome), stderr=$($Capture.StderrOutcome))" }
    }
    if (-not $Capture.ExitCodeUsable) {
        return @{ State = "ADB_ERROR"; Detail = "exit code not usable (timedOut=$($Capture.TimedOut), killedByHarness=$($Capture.KilledByHarness), terminatedAfterKill=$($Capture.TerminatedAfterKill))" }
    }
    if ($Capture.ExitCode -ne 0) {
        return @{ State = "ADB_ERROR"; Detail = "dumpsys exit $($Capture.ExitCode): $(($Capture.Stderr + ' ' + $Capture.Stdout).Trim())" }
    }
    $body = ($Capture.Stdout + $Capture.Stderr).Trim()
    if (-not $body.Contains("ACTIVITY MANAGER SERVICES (dumpsys activity services)")) {
        return @{ State = "MALFORMED_OUTPUT"; Detail = "dumpsys body lacks the services header; payload is not interpretable" }
    }
    $withoutHeader = $body.Replace("ACTIVITY MANAGER SERVICES (dumpsys activity services)", "").Trim()
    if ($withoutHeader.Length -eq 0) {
        # A header with no body at all (neither "(nothing)" nor any record)
        # is an unverifiable truncation, not a proof of absence.
        return @{ State = "MALFORMED_OUTPUT"; Detail = "dumpsys body has the services header but no interpretable content" }
    }
    $component = [regex]::Escape("$Package/.service.LocationForegroundService")
    if ($body -match "(?m)^\s*\*\s*ServiceRecord\{[^{}\r\n]*$component") {
        return @{ State = "FGS_PRESENT"; Detail = "location foreground service ServiceRecord observed" }
    }
    return @{ State = "FGS_ABSENT_VERIFIED"; Detail = "services header validated; no location foreground service ServiceRecord in the package-scoped read" }
}

function Get-LocationFgsForegroundFacts {
    # Legality detail for an FGS_PRESENT observation: within the TARGET
    # service's own ServiceRecord block, confirm the OS actually recorded the
    # service as foreground AND with the location foreground-service type.
    # isForeground / types lines carrying a different ServiceRecord (any
    # other component) never satisfy this check, so an unrelated service
    # cannot prove location-capture legality.
    param(
        [Parameter(Mandatory)][pscustomobject]$Capture,
        [Parameter(Mandatory)][string]$Package
    )
    $body = ($Capture.Stdout + $Capture.Stderr).Trim()
    if (-not $body.Contains("ACTIVITY MANAGER SERVICES (dumpsys activity services)")) {
        return @{ ForegroundConfirmed = $false; LocationTypeConfirmed = $false; Detail = "capture body lacks the services header; payload is not interpretable" }
    }
    $lines = @($body -split "\r?\n")
    $target = [regex]::Escape("$Package/.service.LocationForegroundService")
    $blockLines = New-Object System.Collections.Generic.List[string]
    $inBlock = $false
    foreach ($line in $lines) {
        if ($line -match "(?m)^\s*\*\s*ServiceRecord\{[^{}\r\n]*$target") {
            $inBlock = $true
            $blockLines.Add($line)
            continue
        }
        if ($inBlock) {
            if ($line -match "(?m)^\s*\*\s*ServiceRecord\{") {
                # A different service's record ends the target block.
                $inBlock = $false
                continue
            }
            $blockLines.Add($line)
        }
    }
    $block = ($blockLines -join "`n")
    $foregroundConfirmed = $block -match "isForeground=true"
    $locationTypeConfirmed = $false
    if ($block -match "types=0x([0-9a-fA-F]+)") {
        $typeMask = [Convert]::ToInt64($Matches[1], 16)
        # ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION == 0x00000008
        $locationTypeConfirmed = (($typeMask -band 0x8) -ne 0)
    }
    $detail = "target ServiceRecord block: $blockLines.Count lines; foreground=$foregroundConfirmed; locationType=$locationTypeConfirmed"
    return @{ ForegroundConfirmed = $foregroundConfirmed; LocationTypeConfirmed = $locationTypeConfirmed; Detail = $detail }
}

function Wait-LocationFgsObservation {
    # Bounded poll of ONLY the requested OS-level FGS outcome for one proof
    # phase ($Label names the phase so a failure receipt says WHERE the
    # observation died: PRE-KILL / POST-RELAUNCH / POST-CLEANUP). Absence is
    # returned verbatim once observed; presence that never appears fails the
    # call instead of converting a deadline into a verified absence.
    param(
        [ValidateSet("FGS_PRESENT", "FGS_ABSENT_VERIFIED")][Parameter(Mandatory)][string]$Desired,
        [Parameter(Mandatory)][ValidateNotNullOrEmpty()][string]$Label,
        [int]$TimeoutSeconds = 15
    )
    $watch = [System.Diagnostics.Stopwatch]::StartNew()
    $last = $null
    while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
        $capture = Invoke-AdbCaptured -Arguments @("shell", "dumpsys", "activity", "services", $Package) -TimeoutSeconds 20
        $observation = Get-LocationFgsObservation -Capture $capture -Package $Package
        if ($observation.State -eq $Desired) {
            $observation["Capture"] = $capture
            return $observation
        }
        $last = @{ State = $observation.State; Detail = $observation.Detail }
        Start-Sleep -Milliseconds 500
    }
    throw "$Label FGS_PROOF = FAIL / NOT_VERIFIED: expected $Desired within ${TimeoutSeconds}s; last observation was $($last.State)"
}

function Get-ProbeLog {
    # Empty successful reads may be polled; transport and pipe failures fail closed.
    param([int]$TimeoutSeconds = 20)
    $r = Invoke-AdbCaptured -Arguments @("logcat", "-d", "-s", "${LogTag}:I") -TimeoutSeconds $TimeoutSeconds
    if ($r.TimedOut) { throw "COMMAND_TIMEOUT: logcat exceeded its deadline" }
    if (-not $r.ExitCodeUsable) { throw "ADB_ERROR: incomplete logcat output" }
    if ($r.ExitCode -ne 0) { throw "ADB_ERROR: logcat exit $($r.ExitCode): $($r.Stderr)" }
    return $r.Stdout.Trim()
}

function Wait-ProbeLaunch {
    param([int]$Launch, [int]$TimeoutSeconds = 25)
    $watch = [System.Diagnostics.Stopwatch]::StartNew()
    $lastEmpty = $true
    $lastRead = ""
    while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
        $remaining = [Math]::Max(1, [Math]::Ceiling($TimeoutSeconds - $watch.Elapsed.TotalSeconds))
        $log = Get-ProbeLog -TimeoutSeconds ([Math]::Min(20, $remaining))
        if ($log -match "launch=$Launch\s") { return $log }
        if ($log -ne "") { $lastEmpty = $false; $lastRead = $log }
        Start-Sleep -Milliseconds 500
    }
    $state = "deadline"
    if ($lastEmpty) {
        $state = "every successful poll read empty"
    } else {
        $state = "log content observed but launch=$Launch never appeared"
    }
    throw "Probe launch $Launch did not appear within $TimeoutSeconds s ($state). Last log tail:`n$lastRead"
}

function Get-ProbePidState {
    param([int]$TimeoutSeconds = 20)
    $t = Invoke-AdbCaptured -Arguments @("get-state") -TimeoutSeconds $TimeoutSeconds
    if ($t.TimedOut) { throw "COMMAND_TIMEOUT: get-state exceeded its deadline; never an absence inference" }
    if (-not ($t.ExitCodeUsable -and $t.ExitCode -eq 0 -and $t.Stdout.Trim() -eq "device" -and $t.Stderr.Trim() -eq "")) {
        throw "ADB_ERROR: transport not confirmed: $($t.Stderr.Trim()); never an absence inference"
    }
    $q = Invoke-AdbCaptured -Arguments @("shell", "pidof", $Package) -TimeoutSeconds $TimeoutSeconds
    if ($q.TimedOut) { throw "COMMAND_TIMEOUT: pidof exceeded its deadline; never an absence inference" }
    if (-not $q.ExitCodeUsable) { throw "ADB_ERROR: incomplete pidof output; never an absence inference" }
    if ($q.Stderr.Trim() -ne "") { throw "ADB_ERROR: pidof exit $($q.ExitCode): $($q.Stderr.Trim()); never an absence inference" }
    if ($q.ExitCode -eq 0) {
        $tokens = @($q.Stdout.Trim() -split "\s+")
        if ($q.Stdout.Trim() -eq "" -or @($tokens | Where-Object { $_ -notmatch '^[1-9][0-9]*$' }).Count -gt 0) {
            throw "MALFORMED_OUTPUT: pidof exit 0 returned '$($q.Stdout.Trim())'; never an absence inference"
        }
        return [pscustomobject]@{ Status = "RUNNING"; Pid = $tokens[0]; Detail = "PID_FOUND: pidof exit 0; pids: $($tokens -join ' ')" }
    }
    if ($q.ExitCode -eq 1 -and $q.Stdout.Trim() -eq "") {
        # A transport can disconnect between the first health read and pidof.
        $after = Invoke-AdbCaptured -Arguments @("get-state") -TimeoutSeconds $TimeoutSeconds
        if ($after.TimedOut) { throw "COMMAND_TIMEOUT: post-pidof transport check; never an absence inference" }
        if (-not ($after.ExitCodeUsable -and $after.ExitCode -eq 0 -and $after.Stdout.Trim() -eq "device" -and $after.Stderr.Trim() -eq "")) {
            throw "ADB_ERROR: transport lost after pidof; never an absence inference"
        }
        return [pscustomobject]@{ Status = "NOT_RUNNING"; Pid = ""; Detail = "PID_NOT_FOUND: pidof exit 1, empty stdout/stderr, transport healthy before and after query" }
    }
    throw "ADB_ERROR: unexpected pidof exit $($q.ExitCode), stdout '$($q.Stdout.Trim())'; never an absence inference"
}

<#
.SYNOPSIS
    D-W13-04 driver-AVAILABLE process-death proof (debug-only harness).

.DESCRIPTION
    Proves the full Driver AVAILABLE recovery chain on a real API 36 target
    with an actual process termination, while keeping every observation an
    explicitly verified device-side fact (never an inference from app code):

      1. Seed:       fixture DRIVER session (AVAILABLE, epoch 1) via
                     seed_driver_state / seed_driver_id probe extras.
      2. Launch 1:   canonical DRIVER plan, tracking Stopped, no FGS.
      3. Kill:       `adb shell am force-stop` -- confirmed NOT_RUNNING via
                     pidof (transport-verified, never assumed).
      4. Launch 2:   new PID; DriverDefault(driverStateValidated=true) with
                     assignedTripId=null; persisted driver-seed keys
                     (SharedPreferences) survive; no
                     CreateRide/CancelRide/GoOnline/GoOffline/Accept/Start/
                     Complete mutation (all counters 0).
      5. Launch 3:   production fail-closed: unauthenticated session, plans
                     RequireAuthentication, canonical consult yields null.

    This is NOT a system-LMK proof and NOT an authenticated backend E2E:
    the "backend" is the debug SharedPreferences fixture repository, and the
    matching lifecycle/reservation semantics inside the round remain Member B
    ownership. Uploader/venue/send behavior is out of scope here (D-W05 seam).

.NOTES
    Writes process-kill-summary-DRIVER_AVAILABLE-<stamp>.md and sets
    $script:PrimaryProofPassed on success. Cleanup/restore failures are
    recorded uniformly in $script:CleanupFailures and never masked.
#>
function Invoke-DriverAvailableProof {
    # Driver-side fixture identity for the D-W13-04 scenario (DEBUG-ONLY).
    $DriverState = "AVAILABLE"
    $DriverId = "driver-fixture-d-w13-04"
    # Device identity recorded with the receipt so serial drift across AVD
    # reboots cannot silently re-target later comparisons.
    $DeviceModel = (Invoke-Adb shell getprop ro.product.model).Trim()
    $WmSize = (Invoke-Adb shell wm size).Trim()
    $WmDensity = (Invoke-Adb shell wm density).Trim()
    $NavMode = (Invoke-Adb shell settings get secure navigation_mode).Trim()
    Write-Host "D-W13-04 driver-AVAILABLE process-death proof (scenario $Scenario)"
    Write-Host "Seed launch (DRIVER fixture session, status AVAILABLE)..."

    $PidBefore = $null
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe,
        "--es", "seed_driver_state", $DriverState,
        "--es", "seed_driver_id", $DriverId,
        "--ez", "fixture_session", "true"
    ) | Out-Null
    $log1 = Wait-ProbeLaunch -Launch 1
    Start-Sleep -Seconds 1
    $beforeState = Get-ProbePidState
    if ($beforeState.Status -ne "RUNNING") {
        throw "Before force-stop the probe must be RUNNING; observed $($beforeState.Status). $($beforeState.Detail)"
    }
    $PidBefore = $beforeState.Pid
    $ui1 = Save-UiDump -Name "probe-driver-available-before-$Scenario-$Stamp"
    $line1 = ($log1 -split "`n" | Where-Object { $_ -match "launch=1\s" } | Select-Object -Last 1).Trim()

    # Structural assertions for the seeded driver launch (launch=1).
    Assert-Contains $line1 "mode=driver_session" "Driver seed launch mode"
    Assert-Contains $line1 "driverId=$DriverId" "Driver seed driverId"
    Assert-Contains $line1 "driverState=$DriverState" "Driver seed driverState"
    Assert-Contains $line1 "served=$DriverState" "Driver seed state served by canonical refetch"
    Assert-Contains $line1 "driverReads=1" "Driver seed: exactly one canonical repository read observed"
    Assert-Contains $line1 "epoch=1" "Driver seed session epoch"
    Assert-Contains $line1 "canonical=null" "Driver seed canonical is fail-closed null before refetch"
    Assert-Contains $line1 "session=Authenticated(role=DRIVER)" "Driver seed simulated session"
    Assert-Contains $line1 "tracking=Stopped" "Driver AVAILABLE seeds no active tracking"
    Assert-Contains $line1 "creates=0" "Driver seed creates no ride"
    Assert-Contains $line1 "cancels=0" "Driver seed cancels nothing"

    Write-Host "Force-stopping PID $PidBefore (am force-stop, not system LMK)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 2
    $stopState = Get-ProbePidState
    if ($stopState.Status -ne "NOT_RUNNING") {
        throw "After force-stop the probe must be NOT_RUNNING; observed $($stopState.Status), pid '$($stopState.Pid)'. $($stopState.Detail)"
    }

    $PidAfterTermination = if ($stopState.Pid -ne "") { $stopState.Pid } else { "NOT_RUNNING" }

    Write-Host "Relaunch in a new process (driver session, no reseeding)..."
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe, "--ez", "fixture_session", "true"
    ) | Out-Null
    $log2 = Wait-ProbeLaunch -Launch 2
    Start-Sleep -Seconds 1
    $afterState = Get-ProbePidState
    if ($afterState.Status -ne "RUNNING") {
        throw "After relaunch the probe must be RUNNING; observed $($afterState.Status). $($afterState.Detail)"
    }
    $PidAfterRelaunch = $afterState.Pid
    if ($PidBefore -eq $PidAfterRelaunch) { throw "PID did not change across force-stop: $PidBefore" }
    $ui2 = Save-UiDump -Name "probe-driver-available-after-$Scenario-$Stamp"
    $line2 = ($log2 -split "`n" | Where-Object { $_ -match "launch=2\s" } | Select-Object -Last 1).Trim()

    Write-Host "Production-session launch (fail-closed check, fresh PID)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 1
    Invoke-Adb -Arguments @("shell", "am", "start", "-W", "-n", $Probe) | Out-Null
    $log3 = Wait-ProbeLaunch -Launch 3
    Start-Sleep -Seconds 1
    $line3 = ($log3 -split "`n" | Where-Object { $_ -match "launch=3\s" } | Select-Object -Last 1).Trim()
    $ui3 = Save-UiDump -Name "probe-driver-production-$Scenario-$Stamp"

    Assert-Contains $line2 "mode=driver_session" "Driver relaunch mode"
    Assert-Contains $line2 "driverId=$DriverId" "Driver relaunch driverId retained"
    Assert-Contains $line2 "driverState=$DriverState" "Driver relaunch driverState re-reported from persisted keys"
    Assert-Contains $line2 "served=$DriverState" "Driver relaunch state served by canonical refetch"
    Assert-Contains $line2 "driverReads=1" "Driver relaunch: exactly one canonical repository read in the new process"
    Assert-Contains $line2 "epoch=1" "Driver relaunch session epoch"
    Assert-Contains $line2 "canonical=null" "Driver relaunch: no canonical rider Trip exists"
    Assert-Contains $line2 "tracking=Stopped" "Driver relaunch: relaunched coordinator is Stopped (no ghost capture)"
    Assert-Contains $line2 "goOnline=0" "Driver relaunch: zero GoOnline from recovery"
    Assert-Contains $line2 "goOffline=0" "Driver relaunch: zero GoOffline from recovery"
    Assert-Contains $line2 "creates=0" "Driver relaunch create counter"
    Assert-Contains $line2 "cancels=0" "Driver relaunch cancel counter"

    Assert-Contains $line3 "mode=production_session" "Driver production mode"
    Assert-Contains $line3 "session=Unauthenticated" "Driver production session"
    Assert-Contains $line3 "canonical=null" "Driver production: no repository consulted"
    Assert-Contains $line3 "driverReads=0" "Driver production: zero driver repository reads"
    Assert-Contains $line3 "served=null" "Driver production: no fabricated canonical driver state"
    Assert-Contains $line3 "creates=0" "Driver production create counter"
    Assert-Contains $line3 "cancels=0" "Driver production cancel counter"
    if ($line3 -match "refetched=(IN_PROGRESS|MATCHING|RECOVERING)") {
        throw "Production fail-closed launch unexpectedly served a canonical driver state: $line3"
    }

    # Persisted-driver-seed durability proof for the driver mode: the DRIVER
    # seed state itself persists across force-stop and relaunch (the
    # relaunched probe re-reports driverId/driverState from the probe's
    # SharedPreferences seed keys -- NOT the rider DataStore recovery
    # pointer, which is a separate repository and NOT in scope for D-W13-04;
    # in driver mode that pointer stays null).
    if ($line2 -notmatch [regex]::Escape("driverState=$DriverState")) {
        throw "D-W13-04: relaunched probe did not re-report persisted driver state ${DriverState}: $line2"
    }
    if ($line2 -notmatch [regex]::Escape("markerBefore=null markerAfter=null")) {
        throw "D-W13-04: driver mode must not fabricate a rider Trip pointer: $line2"
    }

    # OS-level foreground-service proof for D-W13-04. Ghost-FGS absence is
    # only admissible from a bounded, successful, package-scoped dumpsys read
    # whose body is interpretable. A transport failure, escalation-free
    # rejection, deadline overrun, truncated pipe or unrecognized payload
    # fails the gate; it is never reclassified as absence. Only the app's own
    # LocationForegroundService ServiceRecord proves a foreground service:
    # a ProcessRecord line also appears for the relaunched app itself and for
    # unrelated service blocks, so ProcessRecord text alone detects nothing.
    $fgsCapture = Invoke-AdbCaptured -Arguments @("shell", "dumpsys", "activity", "services", $Package) -TimeoutSeconds 20
    $fgsObservation = Get-LocationFgsObservation -Capture $fgsCapture -Package $Package
    $osFgsState = $fgsObservation.State
    if ($osFgsState -ne "FGS_ABSENT_VERIFIED") {
        throw "OS_FGS_PROOF = FAIL / NOT_VERIFIED ($osFgsState): ghost location foreground service absence is not established (D-W13-04): $($fgsObservation.Detail)"
    }

    $summary = @"
# D-W13-04 driver-AVAILABLE process-death proof, scenario $Scenario - $Stamp

- Device API: $sdk
- ADB serial: $AdbSerial
- DEVICE_MODEL: $DeviceModel
- WM_SIZE: $WmSize
- WM_DENSITY: $WmDensity
- NAVIGATION_MODE: $NavMode
- Package: $Package
- Probe component: $Probe
- Scenario: $Scenario (driver AVAILABLE process death)
- AUTHORITY_FIXTURE: FixtureDriverRepository + FixtureDriverSessionProvider (DEBUG-ONLY)
- CANONICAL_PRE_STATE: DriverStatus.AVAILABLE, version=1
- DRIVER_ID: $DriverId
- TRIP_ID: NOT_APPLICABLE
- RESERVATION_ID: NOT_APPLICABLE
- MATCHING_ROUND: NOT_APPLICABLE
- SESSION_EPOCH: 1
- RECOVERY_MARKER: driver fixture seed keys (SharedPreferences) survived force-stop and relaunch (driverState=$DriverState re-reported from persisted keys in launch 2); rider DataStore activeTripId pointer = null, NOT_APPLICABLE for D-W13-04
- PID_BEFORE: $PidBefore
- PID_AFTER_TERMINATION: $PidAfterTermination
- PID_AFTER_RELAUNCH: $PidAfterRelaunch
- CANONICAL_POST_REFETCH: DriverDefault(driverStateValidated=True, assignedTripId=null)
- PICKUP_VERIFICATION_STATE: NOT_APPLICABLE
- LOCAL_TRACKING_STATE: Stopped (relaunched fresh coordinator; capture never requested)
- OS_FGS_STATE: $osFgsState (bounded package-scoped dumpsys, exit 0, header-validated; no location ServiceRecord)
- GO_ONLINE_COUNT / GO_OFFLINE_COUNT: 0 (fixture-backed counters)
- ACCEPT_COUNT / START_COUNT / COMPLETE_COUNT: NOT_INSTRUMENTED_OFFER_WIRE (fail-closed; no command path exists in this scenario)
- Kill method: adb shell am force-stop $Package
- LOCAL_QUERY/RECOVERY_PROOF: PASS
- LIVE_BACKEND_ACCEPT_E2E: WAITING_TEAM_DEPENDENCY
- Limitation: NOT a system-LMK proof; NOT an authenticated live-backend E2E.

## Seed launch

$line1

## Relaunch after force-stop

$line2

## Production-session launch

$line3
"@
    Write-Host $summary
    $summaryPath = Join-Path $EvidenceDir "process-kill-summary-$Scenario-$Stamp.md"
    $summary | Set-Content -Encoding UTF8 $summaryPath
    Write-Host "Summary written to $summaryPath"
    # Same durable probe-log artifact as the rider flow:
    # every asserted logline remains in evidence for independent re-verification.
    $fullLog = Get-ProbeLog
    $fullLog | Set-Content -Encoding UTF8 (Join-Path $EvidenceDir "probe-log-$Scenario-$Stamp.txt")
    $script:PrimaryProofPassed = $true
}

<#
.SYNOPSIS
    D-W13-04 driver-AVAILABLE ACTIVE-FGS boundary proof (debug-only harness).

.DESCRIPTION
    Proves the running-to-dead boundary the stopped-control scenario cannot:
    a debug-only DRIVER fixture (AVAILABLE) starts REAL local capture on a
    fresh DriverTrackingCoordinator and the REAL production
    LocationForegroundService from the foreground probe activity, the OS
    ServiceRecord is observed as foreground/location-typed via bounded
    dumpsys, then the process is force-stopped and the relaunched process
    must converge truthfully:

      1. Pre-kill:   PID alive; coordinator Running(sessionId) with a
                     consumed fixture sample; fgs=true; zero business
                     mutations; OS records the location FGS foreground.
      2. Kill:       `adb shell am force-stop` with the ACTIVE FGS;
                     NOT_RUNNING via the strict pidof contract.
      3. Relaunch:   new PID; canonical fixture refetch (driverReads=1);
                     tracking Stopped; NO ghost FGS (FGS_ABSENT_VERIFIED);
                     zero GoOnline/GoOffline/CreateRide/CancelRide.
      4. Production: unauthenticated launch stays fail-closed.

    This is NOT a system-LMK proof, NOT an authenticated backend E2E, and
    the pre-kill tracking session is a DEBUG-ONLY fixture identity, not a
    production driver session. The stopped-before-kill control
    (DRIVER_AVAILABLE) remains a separate scenario.

.NOTES
    Writes process-kill-summary-DRIVER_AVAILABLE_ACTIVE_FGS-<stamp>.md and
    sets $script:PrimaryProofPassed on success. Cleanup/restore failures are
    recorded uniformly in $script:CleanupFailures and never masked.
#>
function Invoke-DriverAvailableActiveFgsProof {
    # Driver-side fixture identity for the D-W13-04 scenario (DEBUG-ONLY).
    $DriverState = "AVAILABLE"
    $DriverId = "driver-fixture-d-w13-04"
    $DeviceModel = (Invoke-Adb shell getprop ro.product.model).Trim()
    $WmSize = (Invoke-Adb shell wm size).Trim()
    $WmDensity = (Invoke-Adb shell wm density).Trim()
    $NavMode = (Invoke-Adb shell settings get secure navigation_mode).Trim()
    Write-Host "D-W13-04 driver-AVAILABLE ACTIVE-FGS boundary proof (scenario $Scenario)"
    Write-Host "Granting while-in-use location permissions for the DEBUG fixture session..."
    foreach ($perm in $script:DriverFixturePermissions) {
        # Idempotent; the shared cleanup revokes below so the modification
        # never outlives the harness.
        Invoke-Adb shell pm grant $Package $perm | Out-Null
    }

    Write-Host "Pre-kill seed launch (DRIVER fixture + start_tracking=true)..."
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe,
        "--es", "seed_driver_state", $DriverState,
        "--es", "seed_driver_id", $DriverId,
        "--ez", "fixture_session", "true",
        "--ez", "start_tracking", "true"
    ) | Out-Null
    $log1 = Wait-ProbeLaunch -Launch 1
    Start-Sleep -Seconds 1
    $beforeState = Get-ProbePidState
    if ($beforeState.Status -ne "RUNNING") {
        throw "Before force-stop the probe must be RUNNING; observed $($beforeState.Status). $($beforeState.Detail)"
    }
    $PidBefore = $beforeState.Pid
    $ui1 = Save-UiDump -Name "probe-driver-activefgs-before-$Scenario-$Stamp"
    $line1 = ($log1 -split "`n" | Where-Object { $_ -match "launch=1\s" } | Select-Object -Last 1).Trim()

    Assert-Contains $line1 "mode=driver_session" "Active-FGS seed launch mode"
    Assert-Contains $line1 "driverId=$DriverId" "Active-FGS seed driverId"
    Assert-Contains $line1 "driverState=$DriverState" "Active-FGS seed driverState"
    Assert-Contains $line1 "served=$DriverState" "Active-FGS seed state served by canonical refetch"
    Assert-Contains $line1 "driverReads=1" "Active-FGS seed: exactly one canonical repository read observed"
    Assert-Contains $line1 "epoch=1" "Active-FGS seed session epoch"
    Assert-Contains $line1 "session=Authenticated(role=DRIVER)" "Active-FGS seed simulated session"
    Assert-Contains $line1 "tracking=Running(sessionId=" "Active-FGS seed: coordinator is genuinely Running before the kill"
    Assert-Contains $line1 "fgs=true" "Active-FGS seed: production foreground service start accepted by the app's own service"
    Assert-Contains $line1 "fgsFailure=null" "Active-FGS seed: no service-start failure recorded"
    Assert-Contains $line1 "lastSample=true" "Active-FGS seed: collector genuinely consumed a fixture sample"
    Assert-Contains $line1 "goOnline=0" "Active-FGS seed: zero GoOnline from recovery"
    Assert-Contains $line1 "goOffline=0" "Active-FGS seed: zero GoOffline from recovery"
    Assert-Contains $line1 "creates=0" "Active-FGS seed creates no ride"
    Assert-Contains $line1 "cancels=0" "Active-FGS seed cancels nothing"

    Write-Host "Pre-kill OS FGS observation (bounded package-scoped dumpsys poll)..."
    $preFgs = Wait-LocationFgsObservation -Desired "FGS_PRESENT" -Label "PRE-KILL" -TimeoutSeconds 15
    $fgsFacts = Get-LocationFgsForegroundFacts -Capture $preFgs.Capture -Package $Package
    if (-not $fgsFacts.ForegroundConfirmed -or -not $fgsFacts.LocationTypeConfirmed) {
        throw "PRE-KILL FGS legality NOT_VERIFIED: the observed ServiceRecord did not confirm isForeground=true with the location FGS type (D-W13-04): $($fgsFacts.Detail)"
    }
    ($preFgs.Capture.Stdout + $preFgs.Capture.Stderr).Trim() |
        Set-Content -Encoding UTF8 (Join-Path $EvidenceDir "fgs-dump-prekill-$Scenario-$Stamp.txt")

    Write-Host "Force-stopping PID $PidBefore with an ACTIVE location FGS (am force-stop, not system LMK)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 2
    $stopState = Get-ProbePidState
    if ($stopState.Status -ne "NOT_RUNNING") {
        throw "After force-stop the probe must be NOT_RUNNING; observed $($stopState.Status), pid '$($stopState.Pid)'. $($stopState.Detail)"
    }
    $PidAfterTermination = if ($stopState.Pid -ne "") { $stopState.Pid } else { "NOT_RUNNING" }

    Write-Host "Relaunch in a new process (fixture session, capture NOT requested)..."
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe, "--ez", "fixture_session", "true"
    ) | Out-Null
    $log2 = Wait-ProbeLaunch -Launch 2
    Start-Sleep -Seconds 1
    $afterState = Get-ProbePidState
    if ($afterState.Status -ne "RUNNING") {
        throw "After relaunch the probe must be RUNNING; observed $($afterState.Status). $($afterState.Detail)"
    }
    $PidAfterRelaunch = $afterState.Pid
    if ($PidBefore -eq $PidAfterRelaunch) { throw "PID did not change across force-stop: $PidBefore" }
    $ui2 = Save-UiDump -Name "probe-driver-activefgs-after-$Scenario-$Stamp"
    $line2 = ($log2 -split "`n" | Where-Object { $_ -match "launch=2\s" } | Select-Object -Last 1).Trim()

    Assert-Contains $line2 "mode=driver_session" "Active-FGS relaunch mode"
    Assert-Contains $line2 "driverId=$DriverId" "Active-FGS relaunch driverId re-reported from persisted keys"
    Assert-Contains $line2 "driverState=$DriverState" "Active-FGS relaunch driverState re-reported from persisted keys"
    Assert-Contains $line2 "served=$DriverState" "Active-FGS relaunch state served by canonical fixture refetch"
    Assert-Contains $line2 "driverReads=1" "Active-FGS relaunch: exactly one canonical repository read in the new process"
    Assert-Contains $line2 "epoch=1" "Active-FGS relaunch session epoch"
    Assert-Contains $line2 "tracking=Stopped" "Active-FGS relaunch: fresh coordinator is Stopped"
    Assert-Contains $line2 "fgs=false" "Active-FGS relaunch: process-local service state reports no FGS start"
    Assert-Contains $line2 "lastSample=false" "Active-FGS relaunch: no fabricated retained sample in the new process"
    Assert-Contains $line2 "goOnline=0" "Active-FGS relaunch: zero GoOnline from recovery"
    Assert-Contains $line2 "goOffline=0" "Active-FGS relaunch: zero GoOffline from recovery"
    Assert-Contains $line2 "creates=0" "Active-FGS relaunch create counter"
    Assert-Contains $line2 "cancels=0" "Active-FGS relaunch cancel counter"

    Write-Host "Post-relaunch OS FGS absence observation (bounded package-scoped dumpsys poll)..."
    $osFgsObservation = Wait-LocationFgsObservation -Desired "FGS_ABSENT_VERIFIED" -Label "POST-RELAUNCH" -TimeoutSeconds 15
    $osFgsState = $osFgsObservation.State
    ($osFgsObservation.Capture.Stdout + $osFgsObservation.Capture.Stderr).Trim() |
        Set-Content -Encoding UTF8 (Join-Path $EvidenceDir "fgs-dump-after-relaunch-$Scenario-$Stamp.txt")

    Write-Host "Production-session launch (fail-closed check, fresh PID)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 1
    Invoke-Adb -Arguments @("shell", "am", "start", "-W", "-n", $Probe) | Out-Null
    $log3 = Wait-ProbeLaunch -Launch 3
    Start-Sleep -Seconds 1
    $line3 = ($log3 -split "`n" | Where-Object { $_ -match "launch=3\s" } | Select-Object -Last 1).Trim()
    $ui3 = Save-UiDump -Name "probe-driver-activefgs-production-$Scenario-$Stamp"

    Assert-Contains $line3 "mode=production_session" "Active-FGS production mode"
    Assert-Contains $line3 "session=Unauthenticated" "Active-FGS production session"
    Assert-Contains $line3 "canonical=null" "Active-FGS production: no repository consulted"
    Assert-Contains $line3 "driverReads=0" "Active-FGS production: zero driver repository reads"
    Assert-Contains $line3 "served=null" "Active-FGS production: no fabricated canonical driver state"
    Assert-Contains $line3 "fgs=false" "Active-FGS production: no FGS start attempt"
    Assert-Contains $line3 "creates=0" "Active-FGS production create counter"
    Assert-Contains $line3 "cancels=0" "Active-FGS production cancel counter"

    $summary = @"
# D-W13-04 driver-AVAILABLE ACTIVE-FGS boundary proof, scenario $Scenario - $Stamp

- Device API: $sdk
- ADB serial: $AdbSerial
- DEVICE_MODEL: $DeviceModel
- WM_SIZE: $WmSize
- WM_DENSITY: $WmDensity
- NAVIGATION_MODE: $NavMode
- Package: $Package
- Probe component: $Probe
- Scenario: $Scenario (driver AVAILABLE with an ACTIVE location FGS before force-stop)
- AUTHORITY_FIXTURE: FixtureDriverRepository + FixtureDriverSessionProvider (DEBUG-ONLY)
- CANONICAL_PRE_STATE: DriverStatus.AVAILABLE, version=1
- DRIVER_ID: $DriverId
- TRIP_ID: NOT_APPLICABLE
- RESERVATION_ID: NOT_APPLICABLE
- MATCHING_ROUND: NOT_APPLICABLE
- SESSION_EPOCH: 1
- RECOVERY_MARKER: driver fixture seed keys (SharedPreferences) re-reported in launch 2 (driverState=$DriverState); rider activeTripId DataStore pointer = null, NOT_APPLICABLE for D-W13-04
- PID_BEFORE: $PidBefore
- PID_AFTER_TERMINATION: $PidAfterTermination
- PID_AFTER_RELAUNCH: $PidAfterRelaunch
- PRE_KILL_LOCAL_TRACKING: coordinator Running with a consumed fixture sample (receipt: fgs=true fgsFailure=null lastSample=true)
- PRE_KILL_OS_FGS_STATE: FGS_PRESENT (bounded package-scoped dumpsys, header-validated; target ServiceRecord isForeground=true with location FGS type)
- CANONICAL_POST_REFETCH: DriverDefault(driverStateValidated=True, assignedTripId=null); driverReads=1 in the new process
- PICKUP_VERIFICATION_STATE: NOT_APPLICABLE
- LOCAL_TRACKING_STATE_POST_RELAUNCH: Stopped (fresh process-local coordinator; capture not requested; receipt: fgs=false lastSample=false)
- OS_FGS_STATE_POST_RELAUNCH: $osFgsState (bounded package-scoped dumpsys, exit 0, header-validated; no location ServiceRecord)
- GO_ONLINE_COUNT / GO_OFFLINE_COUNT: 0 (fixture-backed counters)
- ACCEPT_COUNT / START_COUNT / COMPLETE_COUNT: NOT_INSTRUMENTED_OFFER_WIRE (fail-closed; no command path exists in this scenario)
- Kill method: adb shell am force-stop $Package (with an ACTIVE location FGS)
- LOCAL_QUERY/RECOVERY_PROOF: PASS
- LIVE_BACKEND_ACCEPT_E2E: WAITING_TEAM_DEPENDENCY
- Limitation: NOT a system-LMK proof; NOT an authenticated live-backend E2E; the pre-kill tracking session is a DEBUG-ONLY fixture session, not production tracking.
- Pre-kill dumpsys capture: fgs-dump-prekill-$Scenario-$Stamp.txt
- Post-relaunch dumpsys capture: fgs-dump-after-relaunch-$Scenario-$Stamp.txt

## Pre-kill seed launch (tracking + foreground service active)

$line1

## Relaunch after force-stop (fresh process, capture not requested)

$line2

## Production-session launch

$line3
"@
    Write-Host $summary
    $summaryPath = Join-Path $EvidenceDir "process-kill-summary-$Scenario-$Stamp.md"
    $summary | Set-Content -Encoding UTF8 $summaryPath
    Write-Host "Summary written to $summaryPath"
    # Same durable probe-log artifact as the rider flow:
    # every asserted logline remains in evidence for independent re-verification.
    $fullLog = Get-ProbeLog
    $fullLog | Set-Content -Encoding UTF8 (Join-Path $EvidenceDir "probe-log-$Scenario-$Stamp.txt")
    $script:PrimaryProofPassed = $true
}

function Wait-ProbeFocused {
    param([int]$TimeoutSeconds = 20)
    $watch = [System.Diagnostics.Stopwatch]::StartNew()
    $last = ""
    while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
        $focus = (Invoke-Adb shell dumpsys window | Select-String -Pattern "mCurrentFocus" | Select-Object -First 1)
        $last = if ($null -eq $focus) { "" } else { $focus.ToString() }
        if ($last -match [regex]::Escape($Package)) { return }
        Invoke-Adb shell input keyevent KEYCODE_WAKEUP | Out-Null
        Start-Sleep -Milliseconds 500
    }
    throw "Probe activity never became the focused window within ${TimeoutSeconds}s; last focus: $last"
}

function Get-UiEditTextCenter {
    param([string]$UiXmlPath)
    $xml = Get-Content -Raw -LiteralPath $UiXmlPath
    $node = [regex]::Match($xml, '<node[^>]*class="android\.widget\.EditText"[^>]*>')
    if (-not $node.Success) { throw "PIN EditText not present in UI dump $UiXmlPath" }
    $bounds = [regex]::Match($node.Value, 'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $bounds.Success) { throw "PIN EditText bounds not found in $UiXmlPath" }
    $left = [int]$bounds.Groups[1].Value
    $top = [int]$bounds.Groups[2].Value
    $right = [int]$bounds.Groups[3].Value
    $bottom = [int]$bounds.Groups[4].Value
    return @{ X = [int](($left + $right) / 2); Y = [int](($top + $bottom) / 2) }
}

<#
.SYNOPSIS
    D-W13-05A/05B/06/07 Driver Trip and Offer process-death proofs.

.DESCRIPTION
    Uses the debug-only DriverRecoveryProbeActivity, which runs the REAL
    DriverTripViewModel / DriverOfferViewModel / StartupRecoveryCoordinator
    against a persisted local fixture that models canonical authority.

    Per scenario:
      1. Seed launch: clear fixture, seed scenario, record PID/plan/state.
      2. Optional READY_TO_START: enter a deterministic synthetic PIN into
         the production PickupPinEntry component (6 of 6 digits).
      3. `am force-stop`, then a transport-confirmed NOT_RUNNING observation.
      4. Relaunch in a NEW PID: the production coordinator refetches Driver
         and Trip state; the ViewModel state is asserted and all business
         mutation counters must stay zero.
      5. Negative controls: SUPERSEDED, MISSING_MARKER, UNKNOWN_READ and
         WRONG_ROLE must fail closed or be rejected as recovery.

    Limitations recorded in the summary: fixture authority, NOT system LMK,
    NOT authenticated backend, no Accept/Reject wire.
#>
function Invoke-DriverTripRecoveryProof {
    $DriverId = "driver-fixture-d-w13"
    $TripId = "00000000-0000-0000-0000-00000000d013"
    $ReservationId = "reservation-fixture-d-w13"
    $Role = if ($Scenario -eq "DRIVER_WRONG_ROLE") { "RIDER" } else { "DRIVER" }
    $ProbeScenario = switch ($Scenario) {
        "DRIVER_OFFER" { "OFFER" }
        "DRIVER_OFFER_UNAVAILABLE" { "OFFER_UNAVAILABLE" }
        "DRIVER_ACCEPTED" { "ACCEPTED" }
        "DRIVER_READY_TO_START" { "READY_TO_START" }
        "DRIVER_IN_PROGRESS" { "IN_PROGRESS" }
        "DRIVER_SUPERSEDED" { "ACCEPTED_SUPERSEDED" }
        "DRIVER_MISSING_MARKER" { "ACCEPTED_MISSING_MARKER" }
        "DRIVER_UNKNOWN_READ" { "ACCEPTED_UNKNOWN_READ" }
        "DRIVER_WRONG_ROLE" { "ACCEPTED" }
    }
    $ExpectedUi = switch ($ProbeScenario) {
        "OFFER" { "OfferReady" }
        "OFFER_UNAVAILABLE" { "Error" }
        "ACCEPTED" { "Accepted" }
        "READY_TO_START" { "ReadyToStart" }
        "IN_PROGRESS" { "InProgress" }
        "ACCEPTED_SUPERSEDED" { "Superseded" }
        "ACCEPTED_MISSING_MARKER" { "Accepted" }
        "ACCEPTED_UNKNOWN_READ" { "Error" }
    }
    if ($Role -eq "RIDER") { $ExpectedUi = "RoleMismatch(RiderDefault)" }
    $RecoversTrip = $ProbeScenario -in @("ACCEPTED", "READY_TO_START", "IN_PROGRESS")
    $ExpectedAssigned = if ($Role -eq "RIDER" -or -not $RecoversTrip) { "none" } else { $TripId }
    $ExpectedDestination = if ($Role -eq "RIDER") { "RiderGraph" } elseif ($RecoversTrip) { "DriverTrip($TripId)" } else { "DriverHome" }
    $ExpectedDriverReads = if ($Role -eq "RIDER") { 0 } else { 1 }
    $ExpectedTripReads = if ($Role -eq "RIDER" -or $ProbeScenario -like "OFFER*") { 0 } else { 1 }
    $ExpectedAssignment = switch ($ProbeScenario) {
        "ACCEPTED_SUPERSEDED" { "replacement-driver" }
        "OFFER" { "none" }
        "OFFER_UNAVAILABLE" { "none" }
        default { $DriverId }
    }
    $ExpectedDriverStatus = switch ($ProbeScenario) {
        "ACCEPTED" { "RESERVED" }
        "READY_TO_START" { "RESERVED" }
        "IN_PROGRESS" { "ON_TRIP" }
        default { "AVAILABLE" }
    }
    $ExpectedTripState = switch ($ProbeScenario) {
        "OFFER" { "none" }
        "OFFER_UNAVAILABLE" { "none" }
        "ACCEPTED" { "DRIVER_ACCEPTED" }
        "READY_TO_START" { "READY_TO_START" }
        "IN_PROGRESS" { "IN_PROGRESS" }
        "ACCEPTED_SUPERSEDED" { "DRIVER_ACCEPTED" }
        "ACCEPTED_MISSING_MARKER" { "DRIVER_ACCEPTED" }
        "ACCEPTED_UNKNOWN_READ" { "DRIVER_ACCEPTED" }
    }
    $ExpectedTripVersion = if ($ProbeScenario -like "OFFER*") { "none" } else { "12" }
    $ExpectedEpoch = if ($Role -eq "RIDER") { "none" } else { "2" }
    $ExpectedVerificationSeed = switch ($ProbeScenario) {
        "READY_TO_START" { "Verified" }
        "ACCEPTED" { "Unverified" }
        "ACCEPTED_MISSING_MARKER" { "Unverified" }
        default { "none" }
    }
    $ExpectedVerificationRelaunch = switch ($ProbeScenario) {
        "READY_TO_START" { "Unverified" }
        "ACCEPTED" { "Unverified" }
        "ACCEPTED_MISSING_MARKER" { "Unverified" }
        default { "none" }
    }
    $ExpectedCanStartSeed = if ($ProbeScenario -eq "READY_TO_START") { "true" } else { "false" }
    if ($Role -eq "RIDER") {
        $ExpectedVerificationSeed = "none"
        $ExpectedVerificationRelaunch = "none"
    }
    $ExpectedMode = if ($Role -eq "RIDER") { "rider_fixture_session" } else { "driver_fixture_session" }

    $DeviceModel = (Invoke-Adb shell getprop ro.product.model).Trim()
    $WmSize = (Invoke-Adb shell wm size).Trim()
    $WmDensity = (Invoke-Adb shell wm density).Trim()
    $NavMode = (Invoke-Adb shell settings get secure navigation_mode).Trim()
    Write-Host "D-W13 driver-trip process-death proof (scenario $Scenario, probe $ProbeScenario, role $Role)"

    # Negative control: the assertion machinery must reject a missing token.
    $assertionRejected = $false
    try { Assert-Contains "probe harness" "definitely-absent-token" "NEGATIVE_CONTROL" | Out-Null }
    catch { $assertionRejected = $true }
    if (-not $assertionRejected) { throw "NEGATIVE_CONTROL: Assert-Contains accepted a missing token." }

    $SeedArgs = @(
        "shell", "am", "start", "-W", "-n", $Probe,
        "--ez", "clear", "true",
        "--ez", "seed", "true",
        "--es", "scenario", $ProbeScenario,
        "--ez", "fixture_session", "true",
        "--es", "fixture_role", $Role
    )
    if ($ProbeScenario -eq "READY_TO_START") { $SeedArgs += @("--ez", "seed_verified", "true") }
    Invoke-Adb shell input keyevent KEYCODE_WAKEUP | Out-Null
    Invoke-Adb -Arguments $SeedArgs | Out-Null
    $log1 = Wait-ProbeLaunch -Launch 1
    Start-Sleep -Seconds 1
    Wait-ProbeFocused
    $beforeState = Get-ProbePidState
    if ($beforeState.Status -ne "RUNNING") {
        throw "Before force-stop the probe must be RUNNING; observed $($beforeState.Status). $($beforeState.Detail)"
    }
    $beforePid = $beforeState.Pid
    $ui1 = Save-UiDump -Name "probe-driver-$Scenario-before-$Stamp"
    $line1 = ($log1 -split "`n" | Where-Object { $_ -match "launch=1\s" } | Select-Object -Last 1).Trim()

    Assert-Contains $line1 "scenario=$ProbeScenario" "Seed scenario"
    Assert-Contains $line1 "role=$Role" "Seed role"
    Assert-Contains $line1 "mode=$ExpectedMode" "Seed mode"
    Assert-Contains $line1 "launch=1" "Seed launch number"
    Assert-Contains $line1 "assigned=$ExpectedAssigned" "Seed recovery assignment"
    Assert-Contains $line1 "driverReads=$ExpectedDriverReads" "Seed driver canonical reads"
    Assert-Contains $line1 "tripReads=$ExpectedTripReads" "Seed trip canonical reads"
    Assert-Contains $line1 "driverStatus=$ExpectedDriverStatus" "Seed Driver status"
    Assert-Contains $line1 "assignment=$ExpectedAssignment" "Seed Trip assignment identity"
    Assert-Contains $line1 "tripState=$ExpectedTripState" "Seed Trip state identity"
    Assert-Contains $line1 "tripVersion=$ExpectedTripVersion" "Seed Trip version identity"
    Assert-Contains $line1 "sessionEpoch=$ExpectedEpoch" "Seed session epoch identity"
    Assert-Contains $line1 "ui=$ExpectedUi" "Seed UI state"
    Assert-Contains $line1 "verification=$ExpectedVerificationSeed" "Seed verification state"
    Assert-Contains $line1 "seedVerified=$(if ($ProbeScenario -eq 'READY_TO_START') { 'true' } else { 'false' })" "Seed verified seam"
    Assert-Contains $line1 "canStart=$ExpectedCanStartSeed" "Seed Start gating"
    Assert-Contains $line1 "start=0 complete=0 unable=0 online=0 offline=0" "Seed mutation counters"
    Assert-Contains $line1 "accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED" "Offer wire honesty"
    Assert-Contains $line1 "pinSubmissions=0" "Seed PIN dispatch"
    Assert-Contains $line1 "destination=$ExpectedDestination" "Seed destination"
    if ($ProbeScenario -like "OFFER*") {
        Assert-Contains $line1 "offerState=$ExpectedUi" "Seed offer state"
        Assert-Contains $line1 "offerReads=1" "Seed offer canonical read"
    }
    if ($ProbeScenario -eq "READY_TO_START") {
        Assert-Contains $ui1 "0 of 6 digits entered" "Seed PIN entry empty"
        $center = Get-UiEditTextCenter -UiXmlPath (Join-Path $EvidenceDir "probe-driver-$Scenario-before-$Stamp.xml")
        Invoke-Adb -Arguments @("shell", "input", "tap", "$($center.X)", "$($center.Y)") | Out-Null
        Invoke-Adb -Arguments @("shell", "input", "text", "482915") | Out-Null
        Start-Sleep -Seconds 1
        $pinUi = Save-UiDump -Name "probe-driver-$Scenario-pin-$Stamp"
        Assert-Contains $pinUi "6 of 6 digits entered" "Transient PIN entered before force-stop"

        # D-W12-09 privacy: the deterministic synthetic PIN must not appear in
        # logcat, app-private storage, or the captured UI artifacts.
        if ($pinUi -match "482915") { throw "PRIVACY: the clear PIN appeared in the UI dump." }
        $uiXmlPath = Join-Path $EvidenceDir "probe-driver-$Scenario-pin-$Stamp.xml"
        if ((Get-Content -Raw -LiteralPath $uiXmlPath) -match "482915") {
            throw "PRIVACY: the clear PIN appeared in the raw UI XML artifact."
        }
        $logLeak = Invoke-AdbCaptured -Arguments @("logcat", "-d") -TimeoutSeconds 20
        if ($logLeak.TimedOut -or -not $logLeak.ExitCodeUsable) { throw "PRIVACY: logcat read was not established." }
        if ($logLeak.Stdout -match "482915") { throw "PRIVACY: the clear PIN appeared in logcat." }
        $storageProbe = Invoke-AdbCaptured -Arguments @("shell", "run-as", $Package, "grep", "-r", "482915", "files", "shared_prefs", "databases") -TimeoutSeconds 20
        if ($storageProbe.TimedOut -or -not $storageProbe.ExitCodeUsable) { throw "PRIVACY: run-as storage read was not established." }
        if ($storageProbe.Stdout -match "482915") { throw "PRIVACY: the clear PIN was persisted in app-private storage." }
        Write-Host "Privacy checks passed: no clear PIN in logcat, storage or UI artifacts."
    }

    Write-Host "Force-stopping PID $beforePid (am force-stop, not system LMK)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 2
    $stopState = Get-ProbePidState
    if ($stopState.Status -ne "NOT_RUNNING") {
        throw "After force-stop the probe must be NOT_RUNNING; observed $($stopState.Status), pid '$($stopState.Pid)'. $($stopState.Detail)"
    }
    $PidAfterTermination = if ($stopState.Pid -ne "") { $stopState.Pid } else { "NOT_RUNNING" }

    Write-Host "Relaunch in a new process (no reseeding)..."
    Invoke-Adb shell input keyevent KEYCODE_WAKEUP | Out-Null
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe,
        "--ez", "fixture_session", "true",
        "--es", "fixture_role", $Role
    ) | Out-Null
    $log2 = Wait-ProbeLaunch -Launch 2
    Start-Sleep -Seconds 1
    Wait-ProbeFocused
    $afterState = Get-ProbePidState
    if ($afterState.Status -ne "RUNNING") {
        throw "After relaunch the probe must be RUNNING; observed $($afterState.Status). $($afterState.Detail)"
    }
    $afterPid = $afterState.Pid
    if ($beforePid -eq $afterPid) { throw "PID did not change across force-stop: $beforePid" }
    $ui2 = Save-UiDump -Name "probe-driver-$Scenario-after-$Stamp"
    $line2 = ($log2 -split "`n" | Where-Object { $_ -match "launch=2\s" } | Select-Object -Last 1).Trim()

    Assert-Contains $line2 "scenario=$ProbeScenario" "Relaunch scenario"
    Assert-Contains $line2 "role=$Role" "Relaunch role"
    Assert-Contains $line2 "launch=2" "Relaunch launch number"
    Assert-Contains $line2 "assigned=$ExpectedAssigned" "Relaunch recovery assignment"
    Assert-Contains $line2 "driverReads=$ExpectedDriverReads" "Relaunch driver canonical reads"
    Assert-Contains $line2 "tripReads=$ExpectedTripReads" "Relaunch trip canonical reads"
    Assert-Contains $line2 "driverStatus=$ExpectedDriverStatus" "Relaunch Driver status identity"
    Assert-Contains $line2 "assignment=$ExpectedAssignment" "Relaunch assignment identity"
    Assert-Contains $line2 "tripState=$ExpectedTripState" "Relaunch Trip state identity"
    Assert-Contains $line2 "tripVersion=$ExpectedTripVersion" "Relaunch Trip version identity"
    Assert-Contains $line2 "sessionEpoch=$ExpectedEpoch" "Relaunch session epoch identity"
    Assert-Contains $line2 "ui=$ExpectedUi" "Relaunch UI state"
    Assert-Contains $line2 "verification=$ExpectedVerificationRelaunch" "Relaunch verification state"
    Assert-Contains $line2 "seedVerified=false" "Relaunch must not reuse the seed seam"
    Assert-Contains $line2 "canStart=false" "Relaunch Start must be disabled without canonical verification"
    Assert-Contains $line2 "start=0 complete=0 unable=0 online=0 offline=0" "Relaunch mutation replay counters"
    Assert-Contains $line2 "accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED" "Relaunch offer wire honesty"
    Assert-Contains $line2 "pinSubmissions=0" "Relaunch PIN dispatch"
    Assert-Contains $line2 "destination=$ExpectedDestination" "Relaunch destination"
    if ($ProbeScenario -like "OFFER*") {
        Assert-Contains $line2 "offerState=$ExpectedUi" "Relaunch offer refetch state"
        Assert-Contains $line2 "offerReads=1" "Relaunch offer read in the new process"
    }
    Assert-Contains $ui2 "PROBE_COMPLETE" "Relaunch UI completion marker"
    Assert-Contains $ui2 "PROBE_SCENARIO=$ProbeScenario" "Relaunch UI scenario"
    Assert-Contains $ui2 "PROBE_UI_STATE=$ExpectedUi" "Relaunch UI state marker"
    Assert-Contains $ui2 "PROBE_DESTINATION=$ExpectedDestination" "Relaunch UI destination"
    $ExpectedUiVerification = if ($ExpectedVerificationRelaunch -eq "none") { "NOT_APPLICABLE" } else { $ExpectedVerificationRelaunch }
    Assert-Contains $ui2 "PROBE_VERIFICATION=$ExpectedUiVerification" "Relaunch UI verification"
    Assert-Contains $ui2 "PROBE_CAN_START=false" "Relaunch UI Start disabled"
    if ($ProbeScenario -eq "READY_TO_START") {
        Assert-Contains $ui2 "0 of 6 digits entered" "Clear PIN did not survive process destruction"
        if ($ui2 -match "6 of 6 digits entered") { throw "Clear PIN survived process destruction." }
    }

    # OS FGS absence must be established, not assumed: recovery never starts capture.
    $fgsCapture = Invoke-AdbCaptured -Arguments @("shell", "dumpsys", "activity", "services", $Package) -TimeoutSeconds 20
    $fgsObservation = Get-LocationFgsObservation -Capture $fgsCapture -Package $Package
    if ($fgsObservation.State -ne "FGS_ABSENT_VERIFIED") {
        throw "OS_FGS_PROOF = FAIL / NOT_VERIFIED ($($fgsObservation.State)): $($fgsObservation.Detail)"
    }

    $negativeControl = switch ($Scenario) {
        "DRIVER_SUPERSEDED" { "superseded_assignment_not_recovered" }
        "DRIVER_MISSING_MARKER" { "missing_recovery_marker_not_recovered" }
        "DRIVER_UNKNOWN_READ" { "unknown_canonical_read_fails_closed" }
        "DRIVER_WRONG_ROLE" { "wrong_role_rejected" }
        "DRIVER_OFFER_UNAVAILABLE" { "offer_unavailable_never_no_offer" }
        default { "n/a" }
    }
    if ($Scenario -eq "DRIVER_MISSING_MARKER" -and $line2 -notmatch "assigned=none") {
        throw "NEGATIVE_CONTROL: a missing recovery marker was treated as a recovered Trip."
    }
    if ($Scenario -eq "DRIVER_SUPERSEDED" -and $line2 -notmatch "ui=Superseded") {
        throw "NEGATIVE_CONTROL: a superseded assignment was not rejected."
    }
    if ($Scenario -eq "DRIVER_UNKNOWN_READ" -and $line2 -notmatch "ui=Error") {
        throw "NEGATIVE_CONTROL: an unknown canonical read did not fail closed."
    }
    if ($Scenario -eq "DRIVER_WRONG_ROLE" -and $line2 -notmatch "role=RIDER") {
        throw "NEGATIVE_CONTROL: a Rider session executed the Driver recovery proof."
    }
    if ($Scenario -eq "DRIVER_OFFER_UNAVAILABLE" -and $line2 -match "ui=NoCurrentOffer") {
        throw "NEGATIVE_CONTROL: offer unavailability was misclassified as no current offer."
    }

    $fullLog = Get-ProbeLog
    $fullLog | Set-Content -Encoding UTF8 (Join-Path $EvidenceDir "probe-log-$Scenario-$Stamp.txt")

    $verificationSummary = if ($ProbeScenario -eq "READY_TO_START") {
        "Verified in launch 1 via the DEBUG-ONLY test seam; Unverified in the relaunched process; the entered clear PIN reset to 0 of 6 digits"
    } else {
        $ExpectedVerificationRelaunch
    }
    $summary = @"
# D-W13 Driver process-death proof, scenario $Scenario - $Stamp

- Device API: $sdk
- ADB serial: $AdbSerial
- DEVICE_MODEL: $DeviceModel
- WM_SIZE: $WmSize
- WM_DENSITY: $WmDensity
- NAVIGATION_MODE: $NavMode
- Package: $Package
- Probe component: $Probe
- Probe scenario: $ProbeScenario
- AUTHORITY_FIXTURE: FixtureTripRepository + FixtureDriverRepository + DEBUG-ONLY simulated $Role session
- AUTHENTICATED_BACKEND_AUTHORITY: NO
- ACTIVITY_RECREATION: NO
- PROCESS_FORCE_STOP: YES
- SYSTEM_LMK: NOT_PROVEN
- FIXTURE_AUTHORITY: YES
- Kill method: adb shell am force-stop $Package
- PID_BEFORE: $beforePid
- PID_AFTER_TERMINATION: $PidAfterTermination
- PID_AFTER_RELAUNCH: $afterPid
- SESSION_ROLE: $Role
- TRIP_ID: $(if ($ProbeScenario -like "OFFER*") { "NOT_APPLICABLE" } else { $TripId })
- RESERVATION_ID: $(if ($ProbeScenario -like "OFFER*") { "NOT_APPLICABLE" } else { $ReservationId })
- MATCHING_ROUND: $(if ($ProbeScenario -like "OFFER*") { "NOT_APPLICABLE" } else { "2" })
- RECOVERY_MARKER: DriverState.currentTripId (persisted fixture); recovered assignment = $ExpectedAssigned
- CANONICAL_POST_REFETCH: driverReads=$ExpectedDriverReads tripReads=$ExpectedTripReads ui=$ExpectedUi
- PICKUP_VERIFICATION_STATE: $verificationSummary
- LOCAL_TRACKING_STATE: $(if ($ProbeScenario -like "OFFER*") { "NOT_APPLICABLE" } else { "Stopped (fresh coordinator; recovery never starts capture)" })
- OS_FGS_STATE: $($fgsObservation.State) (bounded package-scoped dumpsys, no location ServiceRecord)
- START_COUNT / COMPLETE_COUNT / UNABLE_COUNT: 0 / 0 / 0 (fixture-backed counters; recovery issued none)
- GO_ONLINE_COUNT / GO_OFFLINE_COUNT: 0 / 0
- ACCEPT_COUNT / REJECT_COUNT: NOT_INSTRUMENTED_OFFER_WIRE (the production Offer port is query-only)
- OFFER_EXPIRY: NOT_IN_PORT (DriverOfferRef carries no expiry field; no local expiration is invented)
- NEGATIVE_CONTROL: $negativeControl
- PRIVACY_CHECKS: $(if ($ProbeScenario -eq "READY_TO_START") { "PASS (no clear PIN in logcat, app-private storage or UI artifacts; submit not dispatched)" } else { "NOT_APPLICABLE" })
- LOCAL_RECOVERY_PROOF: PASS
- LIVE_BACKEND_ACCEPT_E2E: WAITING_TEAM_DEPENDENCY
- Limitation: fixture authority; not a system-LMK proof; not an authenticated backend E2E.

## Seed launch

$line1

## Relaunch after force-stop

$line2
"@
    $summaryPath = Join-Path $EvidenceDir "process-kill-summary-$Scenario-$Stamp.md"
    $summary | Set-Content -Encoding UTF8 $summaryPath
    Write-Host $summary
    Write-Host "Summary written to $summaryPath"
    $script:PrimaryProofPassed = $true
}

function Invoke-AdbCleanupStep {
    # Cleanup runs against the selected serial (serial args are prepended by
    # Invoke-AdbCaptured) and verifies the exit code; failures are collected
    # and reported separately instead of being read as success.
    param([string]$Label, [string[]]$Cmd)
    try {
        $r = Invoke-AdbCaptured -Arguments $Cmd
        if ($r.TimedOut) {
            $script:CleanupFailures.Add("$Label exceeded 20s and was killed; restoration NOT verified (stdout outcome: $($r.StdoutOutcome))")
        } elseif (-not $r.ExitCodeUsable) {
            $script:CleanupFailures.Add("$Label produced no usable exit code; restoration NOT verified (timed out: $($r.TimedOut), terminated after kill: $($r.TerminatedAfterKill))")
        } elseif ($r.ExitCode -ne 0) {
            $script:CleanupFailures.Add("$Label failed (exit $($r.ExitCode)): $($r.Stdout.Trim()) $($r.Stderr.Trim())")
        } elseif ($Cmd.Count -ge 3 -and $Cmd[0] -eq 'shell' -and $Cmd[1] -eq 'pm' -and $Cmd[2] -eq 'clear' -and $r.Stdout.Trim() -ne 'Success') {
            $script:CleanupFailures.Add("$Label did not confirm Success: $($r.Stdout.Trim())")
        } else {
            Write-Host "Cleanup ok: $Label"
            return $r
        }
    } catch {
        $script:CleanupFailures.Add("$Label raised: $($_.Exception.Message)")
    }
    return $null
}

function Save-UiDump {
    param([string]$Name)
    $remote = "/data/local/tmp/$Name.xml"
    $script:RemoteUiPaths.Add($remote)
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
    $script:RemoteUiPaths.Remove($remote) | Out-Null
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

$devices = Invoke-Adb devices
# Select the proof target explicitly: never guess when more than one device
# is online, and never proof against an ambiguous everyday device.
$onlineSerials = @($devices -split "`n" | Where-Object { $_ -match "`tdevice" } | ForEach-Object { ($_ -split "`t")[0].Trim() })
if ($AdbSerial -ne "") {
    if ($onlineSerials -notcontains $AdbSerial) {
        throw "Requested ADB serial '$AdbSerial' is not online. Online: $($onlineSerials -join ', ').`n$devices"
    }
} elseif ($onlineSerials.Count -eq 0) {
    throw "No attached device/emulator. Start AVD Pixel_8 first.`n$devices"
} elseif ($onlineSerials.Count -gt 1) {
    throw "Multiple online devices; pass -AdbSerial explicitly to avoid proofing the wrong target: $($onlineSerials -join ', ')`n$devices"
} else {
    $AdbSerial = $onlineSerials[0]
}
$sdk = Invoke-Adb shell getprop ro.build.version.sdk
if ($sdk -ne "36") {
    throw "Expected API 36 device, found API $sdk."
}
$previousHideDialogs = (Invoke-Adb shell settings get global hide_error_dialogs).Trim()
$script:TargetSelected = $true

Write-Host "D-W09-09 process-kill proof, scenario $Scenario, on API $sdk, serial $AdbSerial"
Write-Host "Evidence: $EvidenceDir"

try {
    if ($previousHideDialogs -ne "1") {
        $script:HideDialogsModified = $true
        Invoke-Adb shell settings put global hide_error_dialogs 1 | Out-Null
    }
    if (-not $SkipBuild) {
        Push-Location $AndroidRoot
        try {
            & .\gradlew.bat :app:assembleDebug --console=plain --no-daemon
            if ($LASTEXITCODE -ne 0) { throw "assembleDebug failed with exit $LASTEXITCODE" }
            # Build without a device; install only through the selected ADB target.
            $apk = Join-Path $AndroidRoot "app\build\outputs\apk\debug\app-debug.apk"
            Invoke-Adb install -r $apk | Out-Null
        } finally {
            Pop-Location
        }
    }
    # Explicit device-selection verification: the debug APK must be installed
    # on the SELECTED serial; this device is the only install/execution target.
    $apkPath = Invoke-Adb shell pm path $Package
    if ($apkPath -notmatch "^package:") {
        throw "App $Package not installed on the selected device $AdbSerial (pm path: '$apkPath')."
    }
    Write-Host "Installed on ${AdbSerial}: $apkPath"

    Write-Host "Resetting app data and log buffer..."
    Invoke-Adb shell pm clear $Package | Out-Null
    Invoke-Adb -Arguments @("logcat", "-c") | Out-Null

    if ($Scenario -eq "DRIVER_AVAILABLE") {
        Invoke-DriverAvailableProof
        # Same summary contract as the rider flow: the shared cleanup tail is
        # the single writer of the cleanup-result line.
        $summaryPath = Join-Path $EvidenceDir "process-kill-summary-$Scenario-$Stamp.md"
        return
    }

    if ($Scenario -like "DRIVER_*" -and $Scenario -notin @("DRIVER_AVAILABLE", "DRIVER_AVAILABLE_ACTIVE_FGS")) {
        # D-W13-05A/05B/06/07 use the Driver Trip/Offer recovery probe.
        $LogTag = "W13DriverRecoveryProbe"
        $Probe = "$Package/.debug.DriverRecoveryProbeActivity"
        Invoke-DriverTripRecoveryProof
        $summaryPath = Join-Path $EvidenceDir "process-kill-summary-$Scenario-$Stamp.md"
        return
    }

    if ($Scenario -eq "DRIVER_AVAILABLE_ACTIVE_FGS") {
        Invoke-DriverAvailableActiveFgsProof
        $summaryPath = Join-Path $EvidenceDir "process-kill-summary-$Scenario-$Stamp.md"
        return
    }

    Write-Host "Seed launch (fixture session, marker + fixture trip in state $Scenario)..."
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe,
        "--es", "seed_marker", $TripId,
        "--es", "seed_fixture_trip", $TripId,
        "--es", "seed_fixture_state", $Scenario,
        "--ez", "fixture_session", "true"
    ) | Out-Null
    $log1 = Wait-ProbeLaunch -Launch 1
    Start-Sleep -Seconds 1
    $beforeState = Get-ProbePidState
    if ($beforeState.Status -ne "RUNNING") {
        throw "Before force-stop the probe must be RUNNING; observed $($beforeState.Status). $($beforeState.Detail)"
    }
    $beforePid = $beforeState.Pid
    $ui1 = Save-UiDump -Name "probe-before-$Scenario-$Stamp"
    $line1 = ($log1 -split "`n" | Where-Object { $_ -match "launch=1\s" } | Select-Object -Last 1).Trim()

    Write-Host "Force-stopping PID $beforePid (am force-stop, not system LMK)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 2
    # Death is only asserted from a CONFIRMED no-process observation
    # (NOT_RUNNING); a transport error or timeout here fails honestly.
    $stopState = Get-ProbePidState
    if ($stopState.Status -ne "NOT_RUNNING") {
        throw "After force-stop the probe must be NOT_RUNNING (established no-process observation); observed $($stopState.Status), pid '$($stopState.Pid)'. $($stopState.Detail)"
    }

    Write-Host "Relaunch in a new process (fixture session, no reseeding)..."
    Invoke-Adb -Arguments @(
        "shell", "am", "start", "-W", "-n", $Probe, "--ez", "fixture_session", "true"
    ) | Out-Null
    $log2 = Wait-ProbeLaunch -Launch 2
    Start-Sleep -Seconds 1
    $afterState = Get-ProbePidState
    if ($afterState.Status -ne "RUNNING") {
        throw "After relaunch the probe must be RUNNING; observed $($afterState.Status). $($afterState.Detail)"
    }
    $afterPid = $afterState.Pid
    if ($beforePid -eq $afterPid) { throw "PID did not change across force-stop: $beforePid" }
    $ui2 = Save-UiDump -Name "probe-after-$Scenario-$Stamp"
    $line2 = ($log2 -split "`n" | Where-Object { $_ -match "launch=2\s" } | Select-Object -Last 1).Trim()

    Write-Host "Production-session launch (fail-closed check, fresh PID)..."
    Invoke-Adb shell am force-stop $Package | Out-Null
    Start-Sleep -Seconds 1
    Invoke-Adb -Arguments @("shell", "am", "start", "-W", "-n", $Probe) | Out-Null
    $log3 = Wait-ProbeLaunch -Launch 3
    Start-Sleep -Seconds 1
    $line3 = ($log3 -split "`n" | Where-Object { $_ -match "launch=3\s" } | Select-Object -Last 1).Trim()
    $ui3 = Save-UiDump -Name "probe-production-$Scenario-$Stamp"

    # Structural assertions from the probe's own log lines.
    Assert-Contains $line1 "mode=fixture_session" "Seed launch mode"
    Assert-Contains $line1 "markerBefore=$TripId" "Seed launch markerBefore"
    Assert-Contains $line1 "plan=RiderActiveTrip(tripId=$TripId)" "Seed launch plan"
    Assert-Contains $line1 "canonical=$TripId" "Seed launch canonical"
    Assert-Contains $line1 "state=$Scenario" "Seed launch seeded fixture state"
    Assert-Contains $line1 "refetched=$Scenario" "Seed launch state served by canonical refetch"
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
    Assert-Contains $line2 "state=$Scenario" "Relaunch seeded fixture state"
    Assert-Contains $line2 "refetched=$Scenario" "Relaunch state served by canonical refetch"
    Assert-Contains $line2 "creates=0" "Relaunch create counter"
    Assert-Contains $line2 "cancels=0" "Relaunch cancel counter"

    Assert-Contains $line3 "mode=production_session" "Production mode"
    Assert-Contains $line3 "session=Unauthenticated" "Production session"
    Assert-Contains $line3 "plan=RequireAuthentication" "Production fail-closed plan"
    Assert-Contains $line3 "canonical=null" "Production fail-closed consults no repository"
    Assert-Contains $line3 "markerBefore=$TripId" "Production marker retention"
    Assert-Contains $line3 "creates=0" "Production create counter"
    Assert-Contains $line3 "cancels=0" "Production cancel counter"
    # Fail-closed must also mean no canonical fetch happened: the unauthenticated
    # plan short-circuits before any repository is consulted.
    if ($line3 -match "refetched=(IN_PROGRESS|MATCHING|RECOVERING)") {
        throw "Production fail-closed launch unexpectedly served a canonical state: $line3"
    }

    Assert-Contains $ui2 "PROBE_COMPLETE" "Relaunch UI"
    Assert-Contains $ui2 "Canonical trip: $TripId" "Relaunch UI canonical trip"
    Assert-Contains $ui2 "Plan: RiderActiveTrip(tripId=$TripId)" "Relaunch UI plan"
    Assert-Contains $ui2 "Fixture state: $Scenario" "Relaunch UI seeded state"
    Assert-Contains $ui2 "Refetched state: $Scenario" "Relaunch UI refetched state"
    Assert-Contains $ui2 "Marker after: $TripId" "Relaunch UI marker"
    Assert-Contains $ui2 "Mutation calls: create=0 cancel=0" "Relaunch UI mutation counters"
    Assert-Contains $ui3 "Plan: RequireAuthentication" "Production UI fail-closed plan"

    $fullLog = Get-ProbeLog
    $fullLog | Set-Content -Encoding UTF8 (Join-Path $EvidenceDir "probe-log-$Scenario-$Stamp.txt")

    $summary = @"
# D-W09-09 process-kill proof, scenario $Scenario - $Stamp

- Device API: $sdk
- ADB serial: $AdbSerial
- Package: $Package
- Probe component: $Probe
- Scenario: $Scenario
- Session mode for recovery: DEBUG-ONLY fixture Rider session
- Backend: local SharedPreferences fixture (NOT a live backend)
- Kill method: adb shell am force-stop $Package (explicit force-stop, not system LMK)
- Before PID: $beforePid ($($beforeState.Detail))
- Stop observation: NOT_RUNNING ($($stopState.Detail))
- After PID: $afterPid ($($afterState.Detail))
- Marker before: $TripId
- Marker after: $TripId
- Fixture pre-state: $TripId / $TripState
- Canonical refetched Trip: $TripId
- State served by the canonical refetch: $Scenario (asserted from what the fixture repository returned)
- Recovered plan: RiderActiveTrip(tripId=$TripId)
- CreateRide calls: 0
- CancelRide calls: 0
- Install verification: pm path on $AdbSerial confirmed the debug APK on the selected device before the run
- Production-session plan: RequireAuthentication (Identity fail-closed)
- Production-session canonical fetch: none (fail-closed short-circuits before any repository)

## Seed launch

$line1

## Relaunch after force-stop

$line2

## Production-session launch

$line3

## Interpretation

DataStore survived the force-stop, the relaunch used a different PID, the
canonical refetch still resolved the same Trip in state $Scenario, and no
business mutation was issued. PID absence after force-stop was established
only as NOT_RUNNING (confirmed pidof no-process outcome with online
transport) -- never from a timeout, transport error or malformed response.
This is force-stop durability, not a system-LMK proof, and the fixture
session is not production authentication. A MATCHING fixture state proves
app-side recovery only (server matching lifecycle is a Member A dependency);
a RECOVERING fixture state proves no rescue signature and fabricates none.
See the W13 rider-recovery evidence document for the exact limitation
statement.
"@
    $summaryPath = Join-Path $EvidenceDir "process-kill-summary-$Scenario-$Stamp.md"
    $summary | Set-Content -Encoding UTF8 $summaryPath
    Write-Host ""
    Write-Host $summary
    Write-Host "Summary written to $summaryPath"
    $script:PrimaryProofPassed = $true
} finally {
    if (-not $script:TargetSelected) {
        # Selection failed before any device command ran; nothing was modified
        # on any device, and no serial-free cleanup may fire against a
        # different online device.
        Write-Host "No confirmed device target; skipping device cleanup (nothing was modified)."
    } else {
        Write-Host "Cleaning probe app data (marker + fixture) on $AdbSerial..."
        Invoke-AdbCleanupStep -Label "pm clear $Package" -Cmd @("shell", "pm", "clear", $Package) | Out-Null
        if ($Scenario -eq "DRIVER_AVAILABLE_ACTIVE_FGS") {
            # The ACTIVE-FGS scenario granted while-in-use permissions for its
            # DEBUG-ONLY fixture session. pm clear above already resets
            # runtime permissions to install default; the explicit revoke
            # makes the restoration an executed, verifiable step.
            foreach ($perm in $script:DriverFixturePermissions) {
                Invoke-AdbCleanupStep -Label "pm revoke $perm (DEBUG-ONLY fixture grant)" -Cmd @("shell", "pm", "revoke", $Package, $perm) | Out-Null
            }
            # A debug tracking FGS must never survive the harness -- including
            # failed-proof paths. Absence after process teardown is verified
            # with the same strict classifier, never assumed.
            try {
                Write-Host "Verifying no location FGS survived on $AdbSerial..."
                $postCleanupFgs = Wait-LocationFgsObservation -Desired "FGS_ABSENT_VERIFIED" -Label "POST-CLEANUP" -TimeoutSeconds 10
                Write-Host "Cleanup ok: post-clear OS FGS observation $($postCleanupFgs.State)"
            } catch {
                $script:CleanupFailures.Add("post-cleanup FGS absence NOT verified: $($_.Exception.Message)")
            }
        }
        foreach ($remote in $script:RemoteUiPaths) {
            Invoke-AdbCleanupStep -Label "remove temporary UI dump" -Cmd @('shell', 'rm', '-f', $remote) | Out-Null
        }
        if ($script:HideDialogsModified) {
            # Restore the exact original value: `settings put ... null` would set a
            # literal "null" string, so an originally unset setting is deleted.
            if ($previousHideDialogs -eq "null" -or $previousHideDialogs -eq "") {
                $restore = Invoke-AdbCleanupStep -Label "settings delete global hide_error_dialogs (originally unset)" -Cmd @("shell", "settings", "delete", "global", "hide_error_dialogs")
            } else {
                $restore = Invoke-AdbCleanupStep -Label "settings put global hide_error_dialogs $previousHideDialogs (exact original)" -Cmd @("shell", "settings", "put", "global", "hide_error_dialogs", $previousHideDialogs)
            }
            # Verify the restoration by readback; the expected readback equals the
            # captured original ("null" for an originally unset setting). Part of
            # the cleanup-failure channel: it must never mask the primary proof
            # result with a late throw.
            if ($null -ne $restore) {
                try {
                    $readback = (Invoke-Adb shell settings get global hide_error_dialogs).Trim()
                    if ($readback -ne $previousHideDialogs) {
                        $script:CleanupFailures.Add("hide_error_dialogs restoration NOT verified: readback '$readback' != original '$previousHideDialogs'")
                    }
                } catch {
                    $script:CleanupFailures.Add("hide_error_dialogs readback raised: $($_.Exception.Message)")
                }
            }
        }
    }
    foreach ($failure in $script:CleanupFailures) {
        Write-Warning "CLEANUP FAILURE: $failure"
    }
    $cleanupResult = if ($script:CleanupFailures.Count -eq 0) { "PASS" } else { "FAIL" }
    Write-Host "CLEANUP_RESULT=$cleanupResult"
    if ($script:PrimaryProofPassed) {
        Add-Content -Encoding UTF8 -LiteralPath $summaryPath -Value "`n- Cleanup result: $cleanupResult"
    }
}

if ($script:CleanupFailures.Count -gt 0 -and $script:PrimaryProofPassed) {
    Write-Host "One or more cleanup steps failed; exiting 2 so a failed restoration is never read as success."
    exit 2
}
