# Fake ADB fixture -- wrapper-contract tests ONLY (never Android proof).
#
# Emulates the adb surface the w09-process-kill-proof.ps1 harness exercises,
# scripted per scenario through environment variables set by the runner:
#   W09_FAKE_SCENE      scenario key
#   W09_FAKE_STATEFILE  JSON state file persisting launch/force-stop counters
#                       across invocations (each fake-adb call is a fresh host)
#   W09_FAKE_LOG        appended with the recorded argv of every call
#   W09_FAKE_SELECTED   the serial the runner selected (for -s scoping:
#                       device-side commands answer only for this serial)
#
# The fixture deliberately answers with WRONG results for the wrong serial
# (pm path: not installed), so target-isolation failures surface honestly.
# Wedged calls and inherited pipes exercise host deadlines. The runner owns
# and removes any pipe-holder child recorded in its temporary directory.

param()
$ErrorActionPreference = "Stop"

$scene = if ($env:W09_FAKE_SCENE) { $env:W09_FAKE_SCENE } else { "HAPPY" }
$stateFile = $env:W09_FAKE_STATEFILE
$logPath = $env:W09_FAKE_LOG
$selected = $env:W09_FAKE_SELECTED

$argv = @($args)
Add-Content -LiteralPath $logPath -Value ($argv -join " ") -Encoding UTF8
Add-Content -LiteralPath ($logPath + '.jsonl') -Value (ConvertTo-Json -InputObject $argv -Compress) -Encoding UTF8

if ($argv.Count -ge 2 -and $argv[0] -eq "-s") {
    $serial = $argv[1]
    $cmd = @($argv[2..($argv.Count - 1)])
} else {
    $serial = $null
    $cmd = $argv
}

# Wrong-target isolation: every device-side command must have selected the
# right serial; for anything else the fixture honestly owns nothing.
if (($null -eq $serial -and $cmd[0] -ne 'devices') -or ($null -ne $serial -and $serial -ne $selected)) {
    if ($cmd[0] -eq "shell" -and $cmd[1] -eq "pm" -and $cmd[2] -eq "path") {
        exit 1
    }
    [Console]::Error.WriteLine("error: device '$serial' not found")
    exit 1
}

$state = @{ starts = 0; forceStops = 0; settingsPuts = 0; settingsDeletes = 0; running = $false; setting = "null"; logReads = 0; grants = 0; revokes = 0 }
if ($scene -eq "HIDE_DIALOGS_ORIG_ZERO") { $state.setting = "0" }
if ($scene -eq "HIDE_DIALOGS_ORIG_ONE") { $state.setting = "1" }
if (Test-Path -LiteralPath $stateFile) {
    $loaded = Get-Content -Raw -LiteralPath $stateFile | ConvertFrom-Json
    foreach ($key in @($state.Keys)) {
        if ($null -ne $loaded.$key) { $state[$key] = $loaded.$key }
    }
}

function Save-State {
    $state | ConvertTo-Json -Compress | Set-Content -LiteralPath $stateFile -Encoding UTF8
}

if ($cmd.Count -eq 0) { exit 0 }

switch ($cmd[0]) {
    "devices" {
        if ($scene -like "MULTI_DEVICE*") {
            Write-Output ("$selected`tdevice`r`n")
            Write-Output ("emulator-9999`tdevice`r`n")
        } else {
            Write-Output ("$selected`tdevice`r`n")
        }
    }
    "get-state" {
        if ($scene -eq "OFFLINE_AT_STOP" -and $state.forceStops -ge 1) {
            [Console]::Error.WriteLine("error: device '$selected' not found")
            exit 1
        }
        Write-Output "device"
    }
    "shell" {
        switch ($cmd[1]) {
            "getprop" { Write-Output "36" }
            "wm" {
                # Canned resolution matching the recorded API 36 tablet shape.
                Write-Output "Physical size: 2560x1600"
            }
            "settings" {
                if ($cmd[2] -eq "get" -and $cmd[4] -eq "hide_error_dialogs") {
                    Write-Output $state.setting
                } elseif ($cmd[2] -eq "put" -and $cmd[4] -eq "hide_error_dialogs") {
                    # record the toggle for restore assertions
                    $state.settingsPuts = 1 + $state.settingsPuts
                    $state.setting = $cmd[5]
                    Save-State
                    if ($scene -eq "SETTING_PUT_ERROR") { [Console]::Error.WriteLine("setting write outcome unknown"); exit 7 }
                } elseif ($cmd[2] -eq "delete" -and $cmd[4] -eq "hide_error_dialogs") {
                    if ($scene -eq "RESTORE_FAIL") { [Console]::Error.WriteLine("setting restore failed"); exit 7 }
                    $state.settingsDeletes = 1 + $state.settingsDeletes
                    if ($scene -ne "RESTORE_MISMATCH") { $state.setting = "null" }
                    Save-State
                }
            }
            "pm" {
                if ($cmd[2] -eq "path") {
                    Write-Output "package:/data/app/~~Fw09/dev.ridehailing.mobile-AbCdEf==/base.apk"
                } elseif ($cmd[2] -eq "grant" -or $cmd[2] -eq "revoke") {
                    # D-W13-04 ACTIVE-FGS fixture grants: recorded for
                    # cleanup-path assertions; the fake grants nothing real.
                    if ($cmd[2] -eq "grant") { $state.grants = 1 + $state.grants } else { $state.revokes = 1 + $state.revokes }
                    Save-State
                } elseif ($cmd[2] -eq "clear") {
                    if ($scene -eq "CLEANUP_PMCLEAR_FAIL" -and $state.forceStops -ge 2) {
                        [Console]::Error.WriteLine("simulated pm clear failure")
                        exit 7
                    }
                    $state.running = $false
                    $state.starts = 0
                    $state.forceStops = 0
                    Save-State
                    Write-Output "Success"
                } elseif ($cmd[2] -eq "list" -or $cmd[2] -eq "uninstall") {
                    # unused by the harness
                }
            }
            "am" {
                if ($cmd[2] -eq "start") { $state.starts = 1 + $state.starts; $state.running = $true; Save-State }
                if ($cmd[2] -eq "force-stop") { $state.forceStops = 1 + $state.forceStops; $state.running = $false; Save-State }
            }
            "pidof" {
                if ($scene -eq "PIPE_HOLD") {
                    $psi = New-Object System.Diagnostics.ProcessStartInfo
                    $psi.FileName = "$PSHOME\powershell.exe"
                    $psi.Arguments = '-NoProfile -Command "Start-Sleep -Seconds 15"'
                    $psi.UseShellExecute = $false
                    $psi.CreateNoWindow = $true
                    $holder = [System.Diagnostics.Process]::Start($psi)
                    Set-Content -LiteralPath ($stateFile + '.child-pid') -Value $holder.Id
                    $holder.Dispose()
                    Write-Output '4242'
                    exit 0
                }
                if ($state.forceStops -ge 1) {
                    if ($scene -eq "PIDOF_UNEXPECTED_EXIT") { [Console]::Error.WriteLine("simulated adb server version mismatch"); exit 42 }
                    if ($scene -eq "PIDOF_WEDGE_AT_STOP") { Start-Sleep -Seconds 30 }
                }
                if ($scene -eq "PIDOF_EMPTY_ZERO") { exit 0 }
                if ($scene -eq "PIDOF_STDERR") { [Console]::Error.WriteLine("transport error"); Write-Output "4242"; exit 0 }
                $alive = $state.running
                if (-not $alive) {
                    # the established no-process outcome: exit 1, empty stdout,
                    # empty stderr, transport confirmed by the harness first
                    exit 1
                }
                switch ($scene) {
                    "PIDOF_MALFORMED" { Write-Output "expired-$($state.starts)" }
                    default {
                        $pids = @(4242, 9876, 18765)
                        Write-Output ("$($pids[$state.starts - 1])")
                    }
                }
            }
            "uiautomator" { Write-Output ("UI hierarchy dumped to: " + $cmd[$cmd.Count - 1]) }
            "dumpsys" {
                # Only the driver proof's package-scoped services query exists.
                # Scenes replay the shapes recorded from a real API 36 emulator:
                #   absent:  header + "  (nothing)"
                #   present: header + "  * ServiceRecord{<id> u0 <pkg>/.service.LocationForegroundService ...}"
                if ($cmd[2] -ne "activity" -or $cmd[3] -ne "services") {
                    [Console]::Error.WriteLine("fake adb: unhandled dumpsys target")
                    exit 42
                }
                $dumpsysScene = $env:W09_FAKE_DUMPSYS
                if ([string]::IsNullOrEmpty($dumpsysScene)) {
                    # DRIVER_ACTIVE_FGS derives the phase-correct ServiceRecord
                    # shape itself: the RUNNING process (before any force-stop)
                    # holds the location FGS, and after a force-stop it cannot.
                    # Unset scenes in other variants keep the plain ABSENT body.
                    if ($env:W09_FAKE_VARIANT -eq "DRIVER_ACTIVE_FGS") {
                        $dumpsysScene = if ($state.running -and $state.forceStops -eq 0) { "PRESENT" } else { "ABSENT" }
                    } else {
                        $dumpsysScene = "ABSENT"
                    }
                } elseif ($dumpsysScene -eq "FORCE_ABSENT_PREKILL") {
                    # Explicit negative injection: no FGS even before the kill.
                    $dumpsysScene = "ABSENT"
                } elseif ($dumpsysScene -eq "FORCE_PRESENT_POSTKILL") {
                    # Explicit ghost injection: FGS reported even after the kill.
                    $dumpsysScene = "PRESENT"
                }
                if ($dumpsysScene -eq "WEDGE") { Start-Sleep -Seconds 30 }
                if ($dumpsysScene -eq "HOLDER") {
                    $psi = New-Object System.Diagnostics.ProcessStartInfo
                    $psi.FileName = "$PSHOME\powershell.exe"
                    $psi.Arguments = '-NoProfile -Command "Start-Sleep -Seconds 15"'
                    $psi.UseShellExecute = $false
                    $psi.CreateNoWindow = $true
                    $holder = [System.Diagnostics.Process]::Start($psi)
                    Set-Content -LiteralPath ($stateFile + '.child-pid') -Value $holder.Id
                    $holder.Dispose()
                }
                if ($dumpsysScene -eq "OFFLINE") {
                    [Console]::Error.WriteLine("error: device '$selected' not found")
                    exit 1
                }
                if ($dumpsysScene -eq "EXIT") {
                    [Console]::Error.WriteLine("simulated dumpsys failure")
                    exit 7
                }
                if ($dumpsysScene -eq "EMPTY") { exit 0 }
                if ($dumpsysScene -eq "HEADERONLY") {
                    # Truncated-but-valid-header payload: no "(nothing)", no records.
                    Write-Output "ACTIVITY MANAGER SERVICES (dumpsys activity services)"
                    exit 0
                }
                if ($dumpsysScene -eq "GARBAGE") {
                    Write-Output "some unexpected payload without the services header"
                    exit 0
                }
                Write-Output "ACTIVITY MANAGER SERVICES (dumpsys activity services)"
                if ($dumpsysScene -eq "PRESENT") {
                    Write-Output "  * ServiceRecord{1d0ca39 u0 dev.ridehailing.mobile/.service.LocationForegroundService c:dev.ridehailing.mobile}"
                    Write-Output "    intent={act=dev.ridehailing.mobile.service.START_TRACKING cmp=dev.ridehailing.mobile/.service.LocationForegroundService}"
                    Write-Output "    packageName=dev.ridehailing.mobile"
                    Write-Output "    processName=dev.ridehailing.mobile"
                    Write-Output "    app=ProcessRecord{39a37b5 20746:dev.ridehailing.mobile/u0a237}"
                    Write-Output "    isForeground=true foregroundId=4001 types=0x00000008"
                    Write-Output "    startRequested=true delayedStop=false stopIfKilled=true callStart=true lastStartId=1"
                } else {
                    Write-Output "  (nothing)"
                }
                exit 0
            }
            "rm" { }
            default { [Console]::Error.WriteLine("fake adb: unhandled shell command"); exit 42 }
        }
    }
    "logcat" {
        if ($cmd[1] -eq "-d" -and $scene -eq "LOGCAT_WEDGE") { Start-Sleep -Seconds 30 }
        if ($cmd[1] -eq "-c") { exit 0 }
        $state.logReads = 1 + $state.logReads
        Save-State
        if ($scene -eq "LOGCAT_EMPTY" -or ($scene -eq "LOGCAT_DELAYED" -and $state.logReads -lt 3)) { exit 0 }
        # Phase-gated canned buffer: only launches that already started land
        # in the device log, exactly as a real buffer behaves.
        $Pids = @(4242, 9876, 18765)
        $started = $state.starts
        $trip = "00000000-0000-0000-0000-00000000c0de"
        $fixtureState = $env:W09_FAKE_STATE
        if ($env:W09_FAKE_VARIANT -eq "DRIVER_ACTIVE_FGS") {
            # D-W13-04 ACTIVE-FGS canned driver lines: launch 1 carries the
            # RUNNING coordinator receipt (with a consumed fixture sample and
            # an accepted FGS start); launch 2 is the relaunched process which
            # reports Stopped truthfully; launch 3 stays fail-closed.
            for ($launch = 1; $launch -le $started; $launch++) {
                $probePid = $Pids[$launch - 1]
                if ($launch -eq 3) {
                    Write-Output ("11-18 00:00:03.000 $probePid $probePid I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=production_session (fail-closed) pid=$probePid launch=3 session=Unauthenticated markerBefore=null markerAfter=null plan=RequireAuthentication canonical=null fixture=null driverId=null driverState=null served=null driverReads=0 epoch=null tracking= fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=null refetched=null creates=0 cancels=0 recordedAt=2026-11-18T00:00:03Z")
                } elseif ($launch -eq 1) {
                    Write-Output ("11-18 00:00:01.000 $probePid $probePid I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=driver_session (DEBUG-ONLY simulated driver auth) pid=$probePid launch=1 session=Authenticated(role=DRIVER) markerBefore=null markerAfter=null plan=DriverDefault(driverStateValidated=true, assignedTripId=null) canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1 tracking=Running(sessionId=3f2504e0-4f89-4d3a-9a0c-0305e82c3301, startedAt=1795074478145) fgs=true fgsFailure=null lastSample=true goOnline=0 goOffline=0 state=null refetched=null creates=0 cancels=0 recordedAt=2026-11-18T00:00:01Z")
                } else {
                    Write-Output ("11-18 00:00:02.000 $probePid $probePid I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=driver_session (DEBUG-ONLY simulated driver auth) pid=$probePid launch=2 session=Authenticated(role=DRIVER) markerBefore=null markerAfter=null plan=DriverDefault(driverStateValidated=true, assignedTripId=null) canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1 tracking=Stopped fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=null refetched=null creates=0 cancels=0 recordedAt=2026-11-18T00:00:02Z")
                }
            }
            exit 0
        }
        if ($env:W09_FAKE_VARIANT -eq "DRIVER") {
            # D-W13-04 canned driver lines, matching the probe's receipt
            # format: driverReads counts the getDriverState invocations the
            # coordinator resolution actually executed; the production launch
            # reports zero reads and no served state (fail-closed).
            for ($launch = 1; $launch -le $started; $launch++) {
                $probePid = $Pids[$launch - 1]
                if ($launch -eq 3) {
                    Write-Output ("11-18 00:00:03.000 $probePid $probePid I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=production_session (fail-closed) pid=$probePid launch=3 session=Unauthenticated markerBefore=null markerAfter=null plan=RequireAuthentication canonical=null fixture=null driverId=null driverState=null served=null driverReads=0 epoch=null tracking= goOnline=0 goOffline=0 state=null refetched=null creates=0 cancels=0 recordedAt=2026-11-18T00:00:03Z")
                } else {
                    Write-Output ("11-18 00:00:0$launch.000 $probePid $probePid I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=driver_session (DEBUG-ONLY simulated driver auth) pid=$probePid launch=$launch session=Authenticated(role=DRIVER) markerBefore=null markerAfter=null plan=DriverDefault(driverStateValidated=true, assignedTripId=null) canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1 tracking=Stopped goOnline=0 goOffline=0 state=null refetched=null creates=0 cancels=0 recordedAt=2026-11-18T00:00:0$launch`Z")
                }
            }
            exit 0
        }
        for ($launch = 1; $launch -le $started; $launch++) {
            $probePid = $Pids[$launch - 1]
            if ($launch -eq 3) {
                Write-Output ("11-18 00:00:03.000 $probePid $probePid I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=production_session (fail-closed) pid=$probePid launch=3 session=Unauthenticated markerBefore=$trip markerAfter=$trip plan=RequireAuthentication canonical=null fixture=$trip state=$fixtureState refetched=null creates=0 cancels=0 recordedAt=2026-11-18T00:00:03Z")
            } else {
                Write-Output ("11-18 00:00:0$launch.000 $probePid $probePid I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=fixture_session (DEBUG-ONLY simulated auth) pid=$probePid launch=$launch session=Authenticated(role=RIDER) markerBefore=$trip markerAfter=$trip plan=RiderActiveTrip(tripId=$trip) canonical=$trip fixture=$trip state=$fixtureState refetched=$fixtureState creates=0 cancels=0 recordedAt=2026-11-18T00:00:0$launch`Z")
            }
        }
    }
    "pull" {
        # Write the canned UI hierarchy to the LOCAL path the caller asked for.
        $local = $cmd[$cmd.Count - 1]
        $trip = "00000000-0000-0000-0000-00000000c0de"
        $fixtureState = $env:W09_FAKE_STATE
        $probePid = "18765"
        $xml = @(
            "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=`"0`">",
            "<node text=`"W09 Process-Kill Probe`" />",
            "<node text=`"Mode: fixture_session (DEBUG-ONLY simulated auth)`" />",
            "<node text=`"PID: $probePid`" />",
            "<node text=`"Session: Authenticated(role=RIDER)`" />",
            "<node text=`"Marker before: $trip`" />",
            "<node text=`"Marker after: $trip`" />",
            "<node text=`"Plan: $(if ($state.starts -eq 3) { 'RequireAuthentication' } else { "RiderActiveTrip(tripId=$trip)" })`" />",
            "<node text=`"Canonical trip: $trip`" />",
            "<node text=`"Fixture trip: $trip`" />",
            "<node text=`"Fixture state: $fixtureState`" />",
            "<node text=`"Refetched state: $fixtureState`" />",
            "<node text=`"Mutation calls: create=0 cancel=0`" />",
            "<node text=`"Fixture source: local SharedPreferences (non-authoritative; not a live backend)`" />",
            "<node text=`"PROBE_COMPLETE`" />",
            "</hierarchy>"
        ) -join ""
        Set-Content -LiteralPath $local -Value $xml -Encoding UTF8
        Write-Output "/data/local/tmp/x.xml: 1 file pulled, 15 KB"
    }
    "uiautomator" { Write-Output ("UI hierchary dumped to: " + $cmd[$cmd.Count - 1]) }
    "install" { Write-Output "Success" }
    default { [Console]::Error.WriteLine("fake adb: unhandled command"); exit 42 }
}
exit 0
