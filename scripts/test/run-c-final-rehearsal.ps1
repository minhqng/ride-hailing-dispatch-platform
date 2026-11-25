param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9_.-]{1,64}$')]
    [string] $RunId,
    [string] $DockerHost = $env:DOCKER_HOST,
    [string] $OutputDirectory = 'TestResults/member-c-final'
)

$ErrorActionPreference = 'Stop'
$repo = (git rev-parse --show-toplevel).Trim()
if ($LASTEXITCODE -ne 0) { throw 'Run from a Git checkout.' }
Set-Location -LiteralPath $repo

$target = [System.IO.Path]::GetFullPath((Join-Path $repo $OutputDirectory))
if (-not $target.StartsWith($repo + [System.IO.Path]::DirectorySeparatorChar,
        [System.StringComparison]::OrdinalIgnoreCase)) {
    throw 'OutputDirectory must stay inside this checkout.'
}
New-Item -ItemType Directory -Force -Path $target | Out-Null
if ($DockerHost) { $env:DOCKER_HOST = $DockerHost }

$cases = @(
    @{ Name = 'payment-ack-and-unknown'; Project = 'backend/tests/Payment.Tests/Payment.Tests.csproj';
       Filter = 'FullyQualifiedName~Commit_before_ack_failure_and_duplicate_publication_have_one_effect|FullyQualifiedName~Timeout_after_effect_can_be_reconciled_by_same_operation' },
    @{ Name = 'notification-failure'; Project = 'backend/tests/Notification.Tests/Notification.Tests.csproj';
       Filter = 'FullyQualifiedName~Failure_before_send_rolls_back_job_and_restart_can_deliver' },
    @{ Name = 'saga-compensation'; Project = 'backend/tests/Trip.Tests/Trip.Tests.csproj';
       Filter = 'FullyQualifiedName~Authorization_failure_compensates_with_exact_release_and_no_void' }
)

$results = @()
for ($round = 1; $round -le 3; $round++) {
    foreach ($case in $cases) {
        $name = "$RunId-r$round-$($case.Name)"
        $log = Join-Path $target "$name.log"
        $trx = "$name.trx"
        $started = (Get-Date).ToUniversalTime().ToString('o')
        & dotnet test $case.Project -c Release --nologo --filter $case.Filter `
            --results-directory $target --logger "trx;LogFileName=$trx" 2>&1 |
            Tee-Object -FilePath $log
        $exit = $LASTEXITCODE
        $trxPath = Join-Path $target $trx
        $passed = 0
        $failed = 0
        if (Test-Path -LiteralPath $trxPath) {
            [xml] $testRun = Get-Content -LiteralPath $trxPath -Raw
            $counters = $testRun.TestRun.ResultSummary.Counters
            $passed = [int] $counters.passed
            $failed = [int] $counters.failed
        }
        $results += [pscustomobject]@{
            round = $round
            case = $case.Name
            startedUtc = $started
            finishedUtc = (Get-Date).ToUniversalTime().ToString('o')
            exitCode = $exit
            passed = $passed
            failed = $failed
            log = $log
            logSha256 = (Get-FileHash -LiteralPath $log -Algorithm SHA256).Hash.ToLowerInvariant()
            trx = $(if (Test-Path -LiteralPath $trxPath) { $trxPath } else { $null })
            trxSha256 = $(if (Test-Path -LiteralPath $trxPath) {
                (Get-FileHash -LiteralPath $trxPath -Algorithm SHA256).Hash.ToLowerInvariant()
            } else { $null })
        }
        if ($exit -ne 0 -or $passed -eq 0 -or $failed -ne 0) {
            $results | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $target "$RunId-summary.json")
            throw "Rehearsal failed: round $round, $($case.Name). See $log"
        }
    }
}

$summary = [pscustomobject]@{
    runId = $RunId
    sourceCommit = (git rev-parse HEAD).Trim()
    worktreeDirty = [bool](git status --porcelain)
    dockerHostConfigured = [bool]$env:DOCKER_HOST
    repetitions = 3
    scenarios = $results
    status = 'PASS'
}
$summary | ConvertTo-Json -Depth 5 |
    Set-Content -LiteralPath (Join-Path $target "$RunId-summary.json")
$summary | Select-Object runId, sourceCommit, repetitions, status | Format-List
