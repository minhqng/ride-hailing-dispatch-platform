# Host wrapper contracts only. Android force-stop proof runs separately.
param([string]$Harness = '', [string]$EvidenceDir = '', [string]$Case = 'ALL', [switch]$Worker)
$ErrorActionPreference = 'Stop'
$repo = (Get-Item (Join-Path $PSScriptRoot '..\..\..\..')).FullName
if ($Harness -eq '') { $Harness = Join-Path $repo 'android\scripts\w09-process-kill-proof.ps1' }
if ($EvidenceDir -eq '') { $EvidenceDir = Join-Path $repo 'evidence\member-d\w13-rider-recovery\wrapper-contract' }
$EvidenceDir = [IO.Path]::GetFullPath($EvidenceDir)
New-Item -ItemType Directory -Force -Path $EvidenceDir | Out-Null
if (-not $Worker) {
    # An independent outer deadline also catches a broken deadline in the wrapper.
    $names = @([regex]::Matches((Get-Content -Raw -LiteralPath $PSCommandPath), "(?m)^\s+Run-Contract '([^']+)'") | ForEach-Object { $_.Groups[1].Value })
    if ($Case -ne 'ALL') { $names = @($names | Where-Object { $_ -eq $Case }) }
    if ($names.Count -eq 0) { throw "Unknown case '$Case'" }
    $all = New-Object System.Collections.Generic.List[object]
    foreach ($name in $names) {
        $dest = Join-Path $EvidenceDir $name
        $start = New-Object Diagnostics.ProcessStartInfo
        $start.FileName = "$PSHOME\powershell.exe"
        $parts = @('-NoProfile','-ExecutionPolicy','Bypass','-File',$PSCommandPath,'-Worker','-Case',$name,'-Harness',$Harness,'-EvidenceDir',$dest)
        $start.Arguments = ($parts | ForEach-Object { '"' + $_ + '"' }) -join ' '
        $start.UseShellExecute = $false; $start.CreateNoWindow = $true
        $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
        $child = [Diagnostics.Process]::Start($start)
        $stdout = $child.StandardOutput.ReadToEndAsync(); $stderr = $child.StandardError.ReadToEndAsync()
        try {
            if (-not $child.WaitForExit(100000)) {
                $stop = New-Object Diagnostics.ProcessStartInfo
                $stop.FileName = "$env:SystemRoot\System32\taskkill.exe"
                $stop.Arguments = "/PID $($child.Id) /T /F"
                $stop.UseShellExecute = $false; $stop.CreateNoWindow = $true
                $killer = [Diagnostics.Process]::Start($stop)
                try { if (-not $killer.WaitForExit(2000)) { $killer.Kill() } } finally { $killer.Dispose() }
                throw "TEST_RUNNER_DEADLINE: $name exceeded 100 seconds"
            }
            if (-not [Threading.Tasks.Task]::WaitAll(@($stdout,$stderr),2000)) { throw "TEST_RUNNER_PIPE_DEADLINE: $name" }
            Write-Host ($stdout.Result + $stderr.Result).Trim()
            $file = Join-Path $dest 'results.json'
            if (-not (Test-Path -LiteralPath $file)) { throw "Missing receipt for $name (exit $($child.ExitCode))" }
            foreach ($row in @(Get-Content -Raw -LiteralPath $file | ConvertFrom-Json)) { $all.Add($row) }
            if ($child.ExitCode -ne 0) { break }
        } finally { $child.Dispose() }
    }
    $all | ConvertTo-Json -Depth 5 | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $EvidenceDir 'results.json')
    if ($all.Count -ne $names.Count -or @($all | Where-Object {$_.Result -ne 'PASS'}).Count) { exit 1 }
    Write-Host "All $($all.Count) supervised wrapper contracts passed."
    exit 0
}
$work = Join-Path ([IO.Path]::GetTempPath()) ('w09-contract-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $work | Out-Null
$Adb = Join-Path $PSScriptRoot 'fake-adb.cmd'
$AdbSerial = 'emulator-5554'
$Package = 'dev.ridehailing.mobile'
$LogTag = 'W09ProcessKillProbe'
$tokens = $null; $errors = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile($Harness, [ref]$tokens, [ref]$errors)
if ($errors.Count) { throw ($errors | Out-String) }
# Load the exact wrapper definitions without executing destructive device setup.
foreach ($fn in $ast.FindAll({ param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] }, $false)) {
    . ([scriptblock]::Create($fn.Extent.Text))
}
$results = New-Object System.Collections.Generic.List[object]
$envNames = @('W09_FAKE_SCENE','W09_FAKE_STATEFILE','W09_FAKE_LOG','W09_FAKE_SELECTED','W09_FAKE_STATE','W09_FAKE_DUMPSYS','W09_FAKE_VARIANT')
$savedEnv = @{}
foreach ($name in $envNames) { $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
function Assert { param([bool]$Condition, [string]$Message) if (-not $Condition) { throw $Message } }
function Expect-Error {
    param([scriptblock]$Action, [string]$Classification)
    $observed = ''
    try { & $Action | Out-Null } catch { $observed = $_.Exception.Message }
    Assert ($observed.Contains($Classification)) "Expected $Classification, got '$observed'"
}
function Assert-Scoped {
    $calls = @(Get-Content -LiteralPath $env:W09_FAKE_LOG | Where-Object { $_ -ne '' })
    Assert ($calls.Count -gt 0) 'No recorded calls'
    foreach ($call in $calls) {
        Assert ($call -eq 'devices' -or $call.StartsWith('-s emulator-5554 ')) "Wrong target: $call"
    }
}
function Run-Contract {
    param([string]$Name, [string]$Scene, [string]$Expected, [scriptblock]$Action)
    if ($Case -ne 'ALL' -and $Case -ne $Name) { return }
    $dir = Join-Path $work $Name
    New-Item -ItemType Directory -Path $dir | Out-Null
    $env:W09_FAKE_SCENE = $Scene
    $env:W09_FAKE_STATEFILE = Join-Path $dir 'state.json'
    $env:W09_FAKE_LOG = Join-Path $dir 'argv.log'
    $env:W09_FAKE_SELECTED = $AdbSerial
    $env:W09_FAKE_STATE = 'MATCHING'
    $env:W09_FAKE_DUMPSYS = ''
    $env:W09_FAKE_VARIANT = ''
    $script:ObservedExit = $null
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $passed = $false; $detail = ''
    try { & $Action; $passed = $true } catch { $detail = $_.Exception.Message }
    finally {
        $childFile = $env:W09_FAKE_STATEFILE + '.child-pid'
        if (Test-Path -LiteralPath $childFile) {
            $childId = [int](Get-Content -LiteralPath $childFile)
            $child = Get-Process -Id $childId -ErrorAction SilentlyContinue
            if ($null -ne $child) { Stop-Process -Id $childId; $null = $child.WaitForExit(2000); $child.Dispose() }
        }
    }
    $results.Add([pscustomobject]@{ Name=$Name; Expected=$Expected; Result=$(if ($passed) {'PASS'} else {'FAIL'}); TestExit=$(if ($passed) {0} else {1}); ObservedCommandExit=$script:ObservedExit; Seconds=[Math]::Round($watch.Elapsed.TotalSeconds,2); Detail=$detail })
    Write-Host "$Name $(if ($passed) {'PASS'} else {'FAIL'}) $detail"
}
function Seed-Running {
    param([int]$Stops = 0)
    @{starts=1; forceStops=$Stops; running=$true; setting='null'; settingsPuts=0; settingsDeletes=0; logReads=0} | ConvertTo-Json | Set-Content -Encoding UTF8 -LiteralPath $env:W09_FAKE_STATEFILE
}
function Run-Harness {
    param([int]$ExpectedExit, [string[]]$Extra = @(), [string[]]$Contains = @(), [string[]]$Absent = @(), [string]$Scenario = 'MATCHING')
    $dir = Split-Path $env:W09_FAKE_STATEFILE
    $psi = New-Object Diagnostics.ProcessStartInfo
    $psi.FileName = "$PSHOME\powershell.exe"
    $parts = @('-NoProfile','-ExecutionPolicy','Bypass','-File',$Harness,'-Adb',$Adb,'-Scenario',$Scenario,'-SkipBuild','-EvidencePath',$dir) + $Extra
    $psi.Arguments = ($parts | ForEach-Object { ConvertTo-NativeArgument $_ }) -join ' '
    $psi.UseShellExecute = $false; $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
    $proc = [Diagnostics.Process]::Start($psi)
    $out = $proc.StandardOutput.ReadToEndAsync(); $err = $proc.StandardError.ReadToEndAsync()
    try {
        if (-not $proc.WaitForExit(90000)) {
            & "$env:SystemRoot\System32\taskkill.exe" /PID $proc.Id /T /F | Out-Null
            throw 'TEST_RUNNER_DEADLINE: harness exceeded 90 seconds'
        }
        Assert ([Threading.Tasks.Task]::WaitAll(@($out,$err),2000)) 'TEST_RUNNER_PIPE_DEADLINE'
        $script:ObservedExit = $proc.ExitCode
        $output = $out.Result + $err.Result
        $output.Replace($repo,'<repo>').Replace($work,'<temporary-output>') | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $dir 'harness-output.log')
        Assert ($script:ObservedExit -eq $ExpectedExit) "Expected harness exit $ExpectedExit, observed $script:ObservedExit; see harness-output.log"
        foreach ($text in $Contains) { Assert ($output.Contains($text)) "Missing '$text'" }
        foreach ($text in $Absent) { Assert (-not $output.Contains($text)) "Unexpected '$text'" }
        Assert-Scoped
    } finally { $proc.Dispose() }
}
try {
    Run-Contract 'SMOKE' 'HAPPY' 'devices/start/state/logcat/pidof coherent' {
        $d = Invoke-AdbCaptured -Arguments @('devices'); $script:ObservedExit = $d.ExitCode
        Assert ($d.ExitCodeUsable -and $d.Stdout.Contains('emulator-5554')) 'devices failed'
        Invoke-Adb shell am start -n dev.ridehailing.mobile/.debug.ProcessKillRecoveryProbeActivity | Out-Null
        $state = Get-Content -Raw $env:W09_FAKE_STATEFILE | ConvertFrom-Json
        Assert ($state.starts -eq 1 -and $state.running) 'am start did not persist state'
        Assert ((Get-ProbeLog).Contains('launch=1 ')) 'launch=1 missing'
        Assert ((Get-ProbePidState).Pid -eq '4242') 'running PID mismatch'
        Assert-Scoped
    }
    Run-Contract 'PID_FOUND' 'HAPPY' 'PID_FOUND / RUNNING' {
        Seed-Running; $p=Get-ProbePidState; Assert ($p.Status -eq 'RUNNING' -and $p.Pid -eq '4242') 'Wrong PID classification'
    }
    Run-Contract 'PID_NOT_FOUND' 'HAPPY' 'PID_NOT_FOUND / NOT_RUNNING; healthy transport' {
        $p=Get-ProbePidState; Assert ($p.Status -eq 'NOT_RUNNING' -and $p.Pid -eq '') 'Wrong absence classification'
        $calls = @(Get-Content $env:W09_FAKE_LOG); Assert (@($calls | Where-Object {$_ -like '*get-state'}).Count -eq 2) 'Missing post-query transport check'
    }
    Run-Contract 'ADB_OFFLINE' 'OFFLINE_AT_STOP' 'ADB_ERROR' { Seed-Running 1; Expect-Error { Get-ProbePidState } 'ADB_ERROR' }
    Run-Contract 'UNEXPECTED_EXIT' 'PIDOF_UNEXPECTED_EXIT' 'ADB_ERROR; pidof exit 42' { Seed-Running 1; Expect-Error { Get-ProbePidState } 'pidof exit 42' }
    Run-Contract 'MALFORMED_PID' 'PIDOF_MALFORMED' 'MALFORMED_OUTPUT' { Seed-Running; Expect-Error { Get-ProbePidState } 'MALFORMED_OUTPUT' }
    Run-Contract 'EMPTY_EXIT_ZERO' 'PIDOF_EMPTY_ZERO' 'MALFORMED_OUTPUT' { Seed-Running; Expect-Error { Get-ProbePidState } 'MALFORMED_OUTPUT' }
    Run-Contract 'PID_STDERR' 'PIDOF_STDERR' 'ADB_ERROR despite exit 0 / numeric stdout' { Seed-Running; Expect-Error { Get-ProbePidState } 'ADB_ERROR' }
    Run-Contract 'COMMAND_TIMEOUT' 'PIDOF_WEDGE_AT_STOP' 'TIMED_OUT, unusable exit, terminated' {
        Seed-Running 1
        $r=Invoke-AdbCaptured -Arguments @('shell','pidof',$Package) -TimeoutSeconds 1
        $script:ObservedExit=$r.ExitCode
        $r | ConvertTo-Json | Set-Content -Encoding UTF8 -LiteralPath ($env:W09_FAKE_STATEFILE + '.result.json')
        Assert ($r.TimedOut -and -not $r.CompletedWithinDeadline -and -not $r.ExitCodeUsable -and $r.TerminatedAfterKill) 'Timeout reclassified or child survived'
    }
    Run-Contract 'PID_TIMEOUT' 'PIDOF_WEDGE_AT_STOP' 'COMMAND_TIMEOUT; never process absence' { Seed-Running 1; Expect-Error { Get-ProbePidState -TimeoutSeconds 1 } 'COMMAND_TIMEOUT' }
    Run-Contract 'INHERITED_PIPE' 'PIPE_HOLD' 'completed child; incomplete stdout/stderr; unusable result' {
        Seed-Running
        $r=Invoke-AdbCaptured -Arguments @('shell','pidof',$Package) -OutputTimeoutMilliseconds 100
        $script:ObservedExit=$r.ExitCode
        $r | ConvertTo-Json | Set-Content -Encoding UTF8 -LiteralPath ($env:W09_FAKE_STATEFILE + '.result.json')
        Assert ($r.CompletedWithinDeadline -and -not $r.TimedOut -and -not $r.ExitCodeUsable -and $r.StdoutOutcome -eq 'IncompleteAfterExit') 'Incomplete pipe accepted or unbounded'
    }
    Run-Contract 'LOGCAT_DELAYED' 'LOGCAT_DELAYED' 'only third valid read satisfies launch=1' {
        Seed-Running; $l=Wait-ProbeLaunch -Launch 1 -TimeoutSeconds 5
        Assert ($l.Contains('launch=1 ')) 'Delayed log missing'
        $state=Get-Content -Raw $env:W09_FAKE_STATEFILE | ConvertFrom-Json
        Assert ($state.logReads -eq 3) 'Empty log produced false launch success'
    }
    Run-Contract 'LOGCAT_EMPTY' 'LOGCAT_EMPTY' 'poll deadline; no false launch' { Seed-Running; Expect-Error {Wait-ProbeLaunch -Launch 1 -TimeoutSeconds 2} 'did not appear within 2 s' }
    Run-Contract 'LOGCAT_TIMEOUT' 'LOGCAT_WEDGE' 'COMMAND_TIMEOUT' { Seed-Running; Expect-Error {Wait-ProbeLaunch -Launch 1 -TimeoutSeconds 1} 'COMMAND_TIMEOUT' }
    Run-Contract 'ARGUMENT_SPACE' 'HAPPY' 'pull local path with spaces remains one argv element' {
        $dest=Join-Path (Split-Path $env:W09_FAKE_STATEFILE) 'output with spaces.xml'
        Invoke-Adb pull /data/local/tmp/probe.xml $dest | Out-Null
        Assert (Test-Path -LiteralPath $dest) 'Space-containing argument split'
        $argv=Get-Content ($env:W09_FAKE_LOG+'.jsonl') | Select-Object -Last 1 | ConvertFrom-Json
        Assert ($argv.Count -eq 5 -and $argv[4] -eq $dest) 'argv boundaries lost'
    }
    Run-Contract 'INSTALL_SERIAL' 'HAPPY' 'install scoped to selected serial; APK path one argument' {
        Invoke-Adb install -r 'debug output\app-debug.apk' | Out-Null; Assert-Scoped
        $argv=Get-Content ($env:W09_FAKE_LOG+'.jsonl') | Select-Object -Last 1 | ConvertFrom-Json
        Assert ($argv.Count -eq 5 -and $argv[2] -eq 'install' -and $argv[4] -eq 'debug output\app-debug.apk') 'Install argv incorrect'
    }
    Run-Contract 'HAPPY' 'HAPPY' 'harness exit 0, process restart and cleanup PASS' { Run-Harness 0 -Contains @('Before PID: 4242','After PID: 9876','Stop observation: NOT_RUNNING','refetched=MATCHING','CLEANUP_RESULT=PASS') }
    Run-Contract 'MULTI_AMBIGUOUS' 'MULTI_DEVICE' 'harness exit 1, no device-side call' {
        Run-Harness 1 -Contains @('Multiple online devices')
        $calls=@(Get-Content $env:W09_FAKE_LOG); Assert ($calls.Count -eq 1 -and $calls[0] -eq 'devices') 'Ambiguity modified device'
    }
    Run-Contract 'MULTI_SELECTED' 'MULTI_DEVICE' 'harness exit 0, every operation on selected serial' { Run-Harness 0 -Extra @('-AdbSerial',$AdbSerial) -Contains @('CLEANUP_RESULT=PASS') }
    Run-Contract 'RESTORE_ZERO' 'HIDE_DIALOGS_ORIG_ZERO' 'harness exit 0; exact original 0 read back' { Run-Harness 0 -Contains @('settings put global hide_error_dialogs 0 (exact original)','CLEANUP_RESULT=PASS') }
    Run-Contract 'RESTORE_ONE' 'HIDE_DIALOGS_ORIG_ONE' 'harness exit 0; existing 1 never mutated' {
        Run-Harness 0 -Contains @('CLEANUP_RESULT=PASS')
        $calls=Get-Content $env:W09_FAKE_LOG; Assert (@($calls | Where-Object {$_ -match 'settings (put|delete)'}).Count -eq 0) 'Original 1 changed'
    }
    Run-Contract 'CLEANUP_FAILURE' 'CLEANUP_PMCLEAR_FAIL' 'harness exit 2; explicit cleanup FAIL' { Run-Harness 2 -Contains @('CLEANUP FAILURE','CLEANUP_RESULT=FAIL') }
    Run-Contract 'RESTORE_FAILURE' 'RESTORE_FAIL' 'harness exit 2; restore command fails' { Run-Harness 2 -Contains @('CLEANUP FAILURE','CLEANUP_RESULT=FAIL') }
    Run-Contract 'RESTORE_MISMATCH' 'RESTORE_MISMATCH' 'harness exit 2; successful command, wrong readback' { Run-Harness 2 -Contains @('restoration NOT verified','CLEANUP_RESULT=FAIL') }
    Run-Contract 'SETUP_WRITE_ERROR' 'SETTING_PUT_ERROR' 'harness exit 1; restoration runs after uncertain setup write' { Run-Harness 1 -Contains @('setting write outcome unknown','settings delete global hide_error_dialogs','CLEANUP_RESULT=PASS') }

    # Fail-closed FGS-observation contracts (D-W13-04): a ghost-FGS absence
    # claim is only admissible from a bounded, successful, package-scoped,
    # header-validated dumpsys read. Every degraded observation keeps its own
    # label and fails the driver gate instead of becoming "no ServiceRecord".
    # Bodies below replay the shapes captured from a real API 36 emulator.
    function New-Capture {
        param(
            [string]$Stdout = '', [string]$Stderr = '', [int]$ExitCode = 0,
            [string]$StdoutOutcome = 'Captured', [string]$StderrOutcome = 'Captured',
            [bool]$TimedOut = $false, [bool]$ExitCodeUsable = $true
        )
        [pscustomobject]@{
            Arguments = 'shell dumpsys activity services dev.ridehailing.mobile'
            TimedOut = $TimedOut; KilledByHarness = $false; TerminatedAfterKill = $false
            ExitCode = $ExitCode; ExitCodeUsable = $ExitCodeUsable
            Stdout = $Stdout; Stderr = $Stderr
            StdoutOutcome = $StdoutOutcome; StderrOutcome = $StderrOutcome
        }
    }
    $dumpsysHeader = 'ACTIVITY MANAGER SERVICES (dumpsys activity services)'
    $absentBody = "$dumpsysHeader`r`n  (nothing)"
    $presentBody = "$dumpsysHeader`r`n  * ServiceRecord{1d0ca39 u0 dev.ridehailing.mobile/.service.LocationForegroundService c:dev.ridehailing.mobile}`r`n    intent={act=dev.ridehailing.mobile.service.START_TRACKING cmp=dev.ridehailing.mobile/.service.LocationForegroundService}`r`n    packageName=dev.ridehailing.mobile`r`n    processName=dev.ridehailing.mobile`r`n    app=ProcessRecord{39a37b5 20746:dev.ridehailing.mobile/u0a237}`r`n    isForeground=true foregroundId=4001 types=0x00000008"
    $unrelatedBody = "$dumpsysHeader`r`n  * ServiceRecord{9f21aa u0 com.android.systemui/.some.Service}`r`n    app=ProcessRecord{abcd 20747:dev.ridehailing.mobile/u0a237}"

    Run-Contract 'FGS_ABSENT_BODY' 'HAPPY' 'valid empty-services body verifies absence' {
        $o = Get-LocationFgsObservation -Capture (New-Capture -Stdout $absentBody) -Package $Package
        Assert ($o.State -eq 'FGS_ABSENT_VERIFIED') "Expected FGS_ABSENT_VERIFIED, got $($o.State)"
    }
    Run-Contract 'FGS_PRESENT_BODY' 'HAPPY' 'target location ServiceRecord is FGS_PRESENT' {
        $o = Get-LocationFgsObservation -Capture (New-Capture -Stdout $presentBody) -Package $Package
        Assert ($o.State -eq 'FGS_PRESENT') "Expected FGS_PRESENT, got $($o.State)"
    }
    Run-Contract 'FGS_UNRELATED_PROCESSRECORD' 'HAPPY' 'unrelated ProcessRecord line never proves a location FGS' {
        $o = Get-LocationFgsObservation -Capture (New-Capture -Stdout $unrelatedBody) -Package $Package
        Assert ($o.State -eq 'FGS_ABSENT_VERIFIED') "Over-broad match returned $($o.State)"
    }
    Run-Contract 'FGS_DUMPSYS_OFFLINE' 'HAPPY' 'offline transport on dumpsys is ADB_ERROR, never absence' {
        $env:W09_FAKE_DUMPSYS = 'OFFLINE'
        $r = Invoke-AdbCaptured -Arguments @('shell','dumpsys','activity','services',$Package)
        $o = Get-LocationFgsObservation -Capture $r -Package $Package
        Assert ($o.State -eq 'ADB_ERROR' -and $o.Detail.Contains('not found')) "Expected ADB_ERROR offline detail, got $($o.State) ($($o.Detail))"
    }
    Run-Contract 'FGS_DUMPSYS_EXIT_NONZERO' 'HAPPY' 'nonzero dumpsys exit is ADB_ERROR with the code visible' {
        $env:W09_FAKE_DUMPSYS = 'EXIT'
        $r = Invoke-AdbCaptured -Arguments @('shell','dumpsys','activity','services',$Package)
        $o = Get-LocationFgsObservation -Capture $r -Package $Package
        Assert ($o.State -eq 'ADB_ERROR' -and $o.Detail.Contains('exit 7')) "Expected ADB_ERROR exit 7, got $($o.State) ($($o.Detail))"
    }
    Run-Contract 'FGS_DUMPSYS_TIMEOUT' 'HAPPY' 'wedged dumpsys is COMMAND_TIMEOUT, never absence' {
        $env:W09_FAKE_DUMPSYS = 'WEDGE'
        $r = Invoke-AdbCaptured -Arguments @('shell','dumpsys','activity','services',$Package) -TimeoutSeconds 1
        $o = Get-LocationFgsObservation -Capture $r -Package $Package
        Assert ($o.State -eq 'COMMAND_TIMEOUT') "Expected COMMAND_TIMEOUT, got $($o.State)"
    }
    Run-Contract 'FGS_DUMPSYS_INCOMPLETE' 'HAPPY' 'inherited pipe holding the stream is INCOMPLETE_OUTPUT' {
        $env:W09_FAKE_DUMPSYS = 'HOLDER'
        $r = Invoke-AdbCaptured -Arguments @('shell','dumpsys','activity','services',$Package) -OutputTimeoutMilliseconds 100
        $o = Get-LocationFgsObservation -Capture $r -Package $Package
        Assert ($o.State -eq 'INCOMPLETE_OUTPUT') "Expected INCOMPLETE_OUTPUT, got $($o.State)"
    }
    Run-Contract 'FGS_DUMPSYS_MALFORMED_EMPTY' 'HAPPY' 'exit 0 with empty body is MALFORMED_OUTPUT, never absence' {
        $env:W09_FAKE_DUMPSYS = 'EMPTY'
        $r = Invoke-AdbCaptured -Arguments @('shell','dumpsys','activity','services',$Package)
        $o = Get-LocationFgsObservation -Capture $r -Package $Package
        Assert ($o.State -eq 'MALFORMED_OUTPUT') "Expected MALFORMED_OUTPUT, got $($o.State)"
    }
    Run-Contract 'FGS_DUMPSYS_MALFORMED_PAYLOAD' 'HAPPY' 'exit 0 without the services header is MALFORMED_OUTPUT' {
        $env:W09_FAKE_DUMPSYS = 'GARBAGE'
        $r = Invoke-AdbCaptured -Arguments @('shell','dumpsys','activity','services',$Package)
        $o = Get-LocationFgsObservation -Capture $r -Package $Package
        Assert ($o.State -eq 'MALFORMED_OUTPUT') "Expected MALFORMED_OUTPUT, got $($o.State)"
    }
    Run-Contract 'FGS_DUMPSYS_HEADERONLY_TRUNCATED' 'HAPPY' 'header-only body after truncation is MALFORMED_OUTPUT, never absence' {
        $env:W09_FAKE_DUMPSYS = 'HEADERONLY'
        $r = Invoke-AdbCaptured -Arguments @('shell','dumpsys','activity','services',$Package)
        $o = Get-LocationFgsObservation -Capture $r -Package $Package
        Assert ($o.State -eq 'MALFORMED_OUTPUT') "Expected MALFORMED_OUTPUT for header-only truncation, got $($o.State)"
    }
    Run-Contract 'DRIVER_FGS_MULTI_SELECTED' 'MULTI_DEVICE' 'full driver harness incl. dumpsys scoped to the selected serial' {
        $env:W09_FAKE_VARIANT = 'DRIVER'
        $env:W09_FAKE_DUMPSYS = 'ABSENT'
        Run-Harness 0 -Scenario 'DRIVER_AVAILABLE' -Extra @('-AdbSerial',$AdbSerial) -Contains @('driverReads=1','OS_FGS_STATE: FGS_ABSENT_VERIFIED','CLEANUP_RESULT=PASS')
    }
    Run-Contract 'DRIVER_FGS_PRESENT_FAILS' 'HAPPY' 'observed location FGS fails the driver gate, cleanup still runs' {
        $env:W09_FAKE_VARIANT = 'DRIVER'
        $env:W09_FAKE_DUMPSYS = 'PRESENT'
        Run-Harness 1 -Scenario 'DRIVER_AVAILABLE' -Contains @('OS_FGS_PROOF = FAIL / NOT_VERIFIED (FGS_PRESENT)','CLEANUP_RESULT=PASS')
    }
    Run-Contract 'DRIVER_FGS_DUMPSYS_TIMEOUT_FAILS' 'HAPPY' 'wedged dumpsys fails the driver gate as COMMAND_TIMEOUT' {
        $env:W09_FAKE_VARIANT = 'DRIVER'
        $env:W09_FAKE_DUMPSYS = 'WEDGE'
        Run-Harness 1 -Scenario 'DRIVER_AVAILABLE' -Contains @('OS_FGS_PROOF = FAIL / NOT_VERIFIED (COMMAND_TIMEOUT)')
    }

    # ACTIVE-FGS boundary contracts (D-W13-04): the running-to-dead proof is
    # only admissible when the OS ServiceRecord is observed as foreground with
    # the location FGS type BEFORE the kill, and as verifiably absent in the
    # relaunched process AFTER it. Both legality facts come from the target
    # service's own ServiceRecord block; any forced deviation fails the gate.
    Run-Contract 'FGS_FOREGROUND_FACTS_PRESENT' 'HAPPY' 'target ServiceRecord block confirms foreground + location type' {
        $o = Get-LocationFgsForegroundFacts -Capture (New-Capture -Stdout $presentBody) -Package $Package
        Assert ($o.ForegroundConfirmed -and $o.LocationTypeConfirmed) "Facts wrong: $($o.Detail)"
    }
    Run-Contract 'FGS_FOREGROUND_FACTS_NON_FOREGROUND' 'HAPPY' 'ServiceRecord without isForeground=true never confirms legality' {
        $body = $presentBody.Replace('isForeground=true', 'isForeground=false')
        $o = Get-LocationFgsForegroundFacts -Capture (New-Capture -Stdout $body) -Package $Package
        Assert (-not $o.ForegroundConfirmed) 'Non-foreground ServiceRecord accepted'
    }
    Run-Contract 'FGS_FOREGROUND_FACTS_WRONG_TYPE' 'HAPPY' 'non-location FGS type never confirms legality' {
        $body = $presentBody.Replace('types=0x00000008', 'types=0x00000002')
        $o = Get-LocationFgsForegroundFacts -Capture (New-Capture -Stdout $body) -Package $Package
        Assert (-not $o.LocationTypeConfirmed) 'Wrong FGS type accepted'
    }
    Run-Contract 'FGS_FOREGROUND_FACTS_HEADERLESS' 'HAPPY' 'headerless payload never confirms legality' {
        $o = Get-LocationFgsForegroundFacts -Capture (New-Capture -Stdout 'unrelated output') -Package $Package
        Assert (-not $o.ForegroundConfirmed -and -not $o.LocationTypeConfirmed) 'Headerless payload accepted'
    }
    Run-Contract 'DRIVER_ACTIVE_FGS_MULTI_SELECTED' 'MULTI_DEVICE' 'active-FGS harness: pre-kill presence, post-kill absence, selected serial' {
        $env:W09_FAKE_VARIANT = 'DRIVER_ACTIVE_FGS'
        Run-Harness 0 -Scenario 'DRIVER_AVAILABLE_ACTIVE_FGS' -Extra @('-AdbSerial',$AdbSerial) -Contains @('PRE_KILL_OS_FGS_STATE: FGS_PRESENT','PRE_KILL_LOCAL_TRACKING: coordinator Running','PID_AFTER_TERMINATION: NOT_RUNNING','OS_FGS_STATE_POST_RELAUNCH: FGS_ABSENT_VERIFIED','CLEANUP_RESULT=PASS')
    }
    Run-Contract 'DRIVER_ACTIVE_FGS_NO_PREKILL_FGS' 'HAPPY' 'harness fails honestly when no FGS is observed before the kill' {
        $env:W09_FAKE_VARIANT = 'DRIVER_ACTIVE_FGS'
        $env:W09_FAKE_DUMPSYS = 'FORCE_ABSENT_PREKILL'
        Run-Harness 1 -Scenario 'DRIVER_AVAILABLE_ACTIVE_FGS' -Contains @('PRE-KILL FGS_PROOF = FAIL / NOT_VERIFIED','CLEANUP_RESULT=PASS')
    }
    Run-Contract 'DRIVER_ACTIVE_FGS_GHOST_POSTKILL' 'HAPPY' 'post-kill ghost FGS fails the gate as FGS_PRESENT' {
        $env:W09_FAKE_VARIANT = 'DRIVER_ACTIVE_FGS'
        $env:W09_FAKE_DUMPSYS = 'FORCE_PRESENT_POSTKILL'
        Run-Harness 1 -Scenario 'DRIVER_AVAILABLE_ACTIVE_FGS' -Contains @('POST-RELAUNCH FGS_PROOF = FAIL / NOT_VERIFIED: expected FGS_ABSENT_VERIFIED','last observation was FGS_PRESENT')
    }
    Assert ($results.Count -gt 0) "Unknown case '$Case'"
} finally {
    foreach ($name in $envNames) { [Environment]::SetEnvironmentVariable($name,$savedEnv[$name],'Process') }
    $results | ConvertTo-Json -Depth 5 | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $EvidenceDir 'results.json')
    $lines=@('# Host wrapper contract results','','Runtime: '+$PSVersionTable.PSVersion.ToString(),'', 'Fake ADB only; no Android lifecycle or backend proof.','', '| Case | Expected | Result | Test exit | Harness/native exit | Seconds |','| --- | --- | --- | ---: | ---: | ---: |')
    foreach ($r in $results) { $lines += "| $($r.Name) | $($r.Expected) | $($r.Result) | $($r.TestExit) | $($r.ObservedCommandExit) | $($r.Seconds) |"; if ($r.Detail) {$lines += "Failure: $($r.Detail)"} }
    $lines | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $EvidenceDir 'results.md')
    # Retain diagnostics with portable path placeholders; keep runtime state outside the repo.
    Get-ChildItem -LiteralPath $work -Recurse -File | Where-Object {$_.Extension -in @('.log','.json','.jsonl')} | ForEach-Object {
        $relative=$_.FullName.Substring($work.Length+1)
        $dest=Join-Path $EvidenceDir $relative
        New-Item -ItemType Directory -Force -Path (Split-Path $dest) | Out-Null
        (Get-Content -Raw -LiteralPath $_.FullName).Replace($repo.Replace('\','\\'),'<repo>').Replace($work.Replace('\','\\'),'<temporary-output>').Replace($repo,'<repo>').Replace($work,'<temporary-output>') | Set-Content -Encoding UTF8 -LiteralPath $dest
    }
    $resolved=[IO.Path]::GetFullPath($work)
    Assert ($resolved.StartsWith([IO.Path]::GetFullPath([IO.Path]::GetTempPath()),[StringComparison]::OrdinalIgnoreCase) -and [IO.Path]::GetFileName($resolved).StartsWith('w09-contract-')) 'Unsafe temporary cleanup path'
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
if (@($results | Where-Object {$_.Result -ne 'PASS'}).Count) { exit 1 }
Write-Host "All $($results.Count) wrapper contracts passed."
exit 0
