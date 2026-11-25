#Requires -Version 7.0
<#
.SYNOPSIS
    Member A final rehearsal: three rounds of the A-owned Trip test slices.
.DESCRIPTION
    Runs filtered Trip.Tests suites (PickupChallenge, assignment/idempotency,
    Rescue, Saga compensation, Reliability) three times. Per round it writes
    <RunId>-r<N>.txt, one TRX per case, and <RunId>-summary.json with commit,
    per-round pass/fail and log SHA-256. A zero-test filter is FAIL, never PASS.
    Does not cover device/two-device, live FCM, Core Gate or HA.
.PARAMETER RunId
    Rehearsal id, e.g. local-a-final-20261125-r1.
.EXAMPLE
    pwsh -NoProfile -File scripts/test/run-a-final-rehearsal.ps1 -RunId local-a-final-20261125-r1
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][ValidatePattern('^[A-Za-z0-9_.-]{1,64}$')][string] $RunId,
    [string] $OutputDirectory = 'TestResults/member-a-final',
    [ValidateRange(1, 10)][int] $Rounds = 3
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if (-not (Get-Command dotnet -ErrorAction SilentlyContinue)) { throw 'dotnet is not on PATH.' }
$repo = (& git rev-parse --show-toplevel 2>$null)
if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($repo)) { throw 'Run this script from a Git checkout.' }
$repo = $repo.Trim()
Set-Location -LiteralPath $repo

$projectRelative = 'backend/tests/Trip.Tests/Trip.Tests.csproj'
$projectPath = Join-Path $repo $projectRelative
if (-not (Test-Path -LiteralPath $projectPath -PathType Leaf)) { throw "Trip test project not found: $projectRelative" }

$repoRoot = [System.IO.Path]::GetFullPath($repo).TrimEnd(
    [System.IO.Path]::DirectorySeparatorChar, [System.IO.Path]::AltDirectorySeparatorChar)
$target = [System.IO.Path]::GetFullPath((Join-Path $repoRoot $OutputDirectory))
if (-not ($target.Equals($repoRoot, [System.StringComparison]::OrdinalIgnoreCase) -or
        $target.StartsWith($repoRoot + [System.IO.Path]::DirectorySeparatorChar, [System.StringComparison]::OrdinalIgnoreCase))) {
    throw 'OutputDirectory must stay inside this checkout.'
}
[System.IO.Directory]::CreateDirectory($target) | Out-Null

$sourceCommit = (& git rev-parse HEAD).Trim()
$branch = (& git rev-parse --abbrev-ref HEAD).Trim()
$worktreeDirty = [bool](& git status --porcelain)

$cases = @(
    @{ Name = 'pickup-challenge';  Filter = 'FullyQualifiedName~PickupChallenge' },
    @{ Name = 'assignment';        Filter = 'FullyQualifiedName~Assignment|FullyQualifiedName~Idempotenc|FullyQualifiedName~CreateRide' },
    @{ Name = 'rescue';            Filter = 'FullyQualifiedName~Rescue' },
    @{ Name = 'saga-compensation'; Filter = 'FullyQualifiedName~Saga|FullyQualifiedName~Compensat' },
    @{ Name = 'reliability';       Filter = 'FullyQualifiedName~Reliability' }
)

$allPassed = $true
$roundResults = [System.Collections.Generic.List[object]]::new()

for ($round = 1; $round -le $Rounds; $round++) {
    $roundLog = Join-Path $target "$RunId-r$round.txt"
    Set-Content -LiteralPath $roundLog -Value '' -Encoding utf8NoBOM
    $caseResults = [System.Collections.Generic.List[object]]::new()

    foreach ($case in $cases) {
        $trxName = "$RunId-r$round-$($case.Name).trx"
        $trxPath = Join-Path $target $trxName
        $startedUtc = (Get-Date).ToUniversalTime().ToString('o')
        Add-Content -LiteralPath $roundLog -Value "===== round $round / $($case.Name) / $($case.Filter) =====" -Encoding utf8NoBOM
        & dotnet test $projectPath -c Release --nologo --filter $case.Filter `
            --results-directory $target --logger "trx;LogFileName=$trxName" 2>&1 |
            Tee-Object -FilePath $roundLog -Append
        $exitCode = $LASTEXITCODE

        $passed = 0; $failed = 0
        if (Test-Path -LiteralPath $trxPath -PathType Leaf) {
            try {
                [xml] $testRun = Get-Content -LiteralPath $trxPath -Raw
                $counters = $testRun.TestRun.ResultSummary.Counters
                $passed = [int] $counters.passed; $failed = [int] $counters.failed
            }
            catch { Write-Warning "Could not parse TRX '$trxName': $($_.Exception.Message)" }
        }
        $casePassed = ($exitCode -eq 0 -and $failed -eq 0 -and $passed -gt 0)
        if (-not $casePassed) { $allPassed = $false }

        $caseResults.Add([ordered]@{
                case = $case.Name; filter = $case.Filter
                startedUtc = $startedUtc; finishedUtc = (Get-Date).ToUniversalTime().ToString('o')
                exitCode = $exitCode; passed = $passed; failed = $failed
                status = $(if ($casePassed) { 'PASS' } else { 'FAIL' })
                trx = $(if (Test-Path -LiteralPath $trxPath -PathType Leaf) { [System.IO.Path]::GetRelativePath($repo, $trxPath).Replace('\', '/') } else { $null })
                trxSha256 = $(if (Test-Path -LiteralPath $trxPath -PathType Leaf) { (Get-FileHash -LiteralPath $trxPath -Algorithm SHA256).Hash.ToLowerInvariant() } else { $null })
            })
    }

    $roundPassed = -not ($caseResults | Where-Object { $_.status -ne 'PASS' })
    if (-not $roundPassed) { $allPassed = $false }
    $roundResults.Add([ordered]@{
            round = $round
            status = $(if ($roundPassed) { 'PASS' } else { 'FAIL' })
            startedUtc = $caseResults[0].startedUtc
            finishedUtc = $caseResults[$caseResults.Count - 1].finishedUtc
            cases = @($caseResults)
            log = [System.IO.Path]::GetRelativePath($repo, $roundLog).Replace('\', '/')
            logSha256 = (Get-FileHash -LiteralPath $roundLog -Algorithm SHA256).Hash.ToLowerInvariant()
        })
}

$summary = [ordered]@{
    runId = $RunId; generatedAtUtc = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    branch = $branch; sourceCommit = $sourceCommit; worktreeDirty = $worktreeDirty
    project = $projectRelative; configuration = 'Release'; repetitions = $Rounds
    overallStatus = $(if ($allPassed) { 'PASS' } else { 'FAIL' })
    rounds = @($roundResults)
    claimBoundary = @(
        'Trip test slices only; no device/two-device, live FCM, Core Gate or whole-system HA proof.',
        'A missing or zero-test filter is recorded as FAIL and is never a pass.',
        'Release commit is fixed only after this summary and the manifest are generated.'
    )
}

$summaryPath = Join-Path $target "$RunId-summary.json"
$json = ($summary | ConvertTo-Json -Depth 10) -replace "`r`n", "`n"
[System.IO.File]::WriteAllText($summaryPath, $json + "`n", [System.Text.UTF8Encoding]::new($false))

$totalPassed = 0; $totalFailed = 0
foreach ($round in $roundResults) {
    foreach ($case in $round.cases) { $totalPassed += [int] $case.passed; $totalFailed += [int] $case.failed }
}

[pscustomobject]@{
    runId = $RunId; sourceCommit = $sourceCommit; worktreeDirty = $worktreeDirty
    rounds = $Rounds; passed = $totalPassed; failed = $totalFailed
    status = $summary.overallStatus; summary = $summaryPath
} | Format-List | Out-Host

if (-not $allPassed) { throw "Rehearsal FAILED. See '$summaryPath' and the per-round logs." }
Write-Host "Rehearsal PASS recorded in '$summaryPath'."
