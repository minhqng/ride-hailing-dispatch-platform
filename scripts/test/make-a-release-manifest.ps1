#Requires -Version 7.0
<#
.SYNOPSIS
    Generates evidence/member-a/final/release-manifest.json for Member A.

.DESCRIPTION
    Hashes every file under evidence/member-a/** (all week folders plus final/)
    and the A-owned scripts/test/a-* and scripts/test/run-a-final-rehearsal.ps1
    files that exist, then writes a manifest mirroring the Member C final
    evidence shape.

    CRLF / line-ending guard:
    Checksums must be generated from a fresh `git clone --local` of the source
    commit, never from a long-lived developer worktree. Git may check files out
    with CRLF on Windows depending on .gitattributes/autocrlf, so a worktree and
    a clean clone can produce different SHA-256 values for the same text file.
    This script therefore hashes raw bytes (no text or newline normalization)
    and writes the manifest itself with LF endings and UTF-8 without BOM.
    Before generating, run:
        git clone --local <repo> <temp-dir>; git -C <temp-dir> checkout <commit>
    then run this script from <temp-dir> (or from the worktree only if its
    .gitattributes guarantees the same bytes as the clone).

    The script refuses to run when the expected evidence directories or files
    are missing so a manifest is never produced against a partial checkout.

.PARAMETER RunId
    Rehearsal/run identifier recorded in the manifest, e.g.
    "local-a-final-20261125-r1".

.PARAMETER Commit
    Source commit SHA (7-40 hex characters) that the evidence belongs to.

.PARAMETER OutputDir
    Output directory, relative to the repository root or absolute. Defaults to
    evidence/member-a/final.

.PARAMETER PendingExecution
    Rehearsals/gates that have not been executed yet. Recorded verbatim in the
    manifest's pendingExecutions array.

.PARAMETER AllowPartialEvidence
    Allow missing expected week directories (w07/w09/w12/w13/w14). The missing
    directories are then recorded in pendingExecutions instead of failing.

.EXAMPLE
    pwsh -NoProfile -File scripts/test/make-a-release-manifest.ps1 `
        -RunId local-a-final-20261125-r1 -Commit 0123456789abcdef0123456789abcdef01234567
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$RunId,

    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$Commit,

    [string]$OutputDir = 'evidence/member-a/final',

    [string[]]$PendingExecution = @(),

    [switch]$AllowPartialEvidence
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ($Commit -notmatch '^[0-9a-fA-F]{7,40}$') {
    throw "Commit '$Commit' is not a 7-40 character hexadecimal git commit SHA."
}

$repoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$evidenceRoot = Join-Path $repoRoot 'evidence/member-a'
$scriptsTestRoot = Join-Path $repoRoot 'scripts/test'

if (-not (Test-Path -LiteralPath $evidenceRoot -PathType Container)) {
    throw "Member A evidence directory not found: '$evidenceRoot'. Create evidence/member-a/w07-... (and the later week folders) before generating the release manifest."
}

function Get-RepoRelativePath {
    param([string]$BasePath, [string]$FullPath)
    return [System.IO.Path]::GetRelativePath($BasePath, $FullPath).Replace('\', '/')
}

function Get-Sha256Hex {
    param([string]$LiteralPath)
    $stream = [System.IO.File]::Open($LiteralPath, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::Read)
    try {
        $sha = [System.Security.Cryptography.SHA256]::Create()
        try {
            return [Convert]::ToHexString($sha.ComputeHash($stream)).ToLowerInvariant()
        }
        finally {
            $sha.Dispose()
        }
    }
    finally {
        $stream.Dispose()
    }
}

# The output path is resolved before enumeration so the manifest and its
# checksum sidecar can be excluded from their own hash list.
$outputFull = if ([System.IO.Path]::IsPathRooted($OutputDir)) {
    [System.IO.Path]::GetFullPath($OutputDir)
}
else {
    [System.IO.Path]::GetFullPath((Join-Path $repoRoot $OutputDir))
}
$manifestPath = Join-Path $outputFull 'release-manifest.json'
$sidecarPath = Join-Path $outputFull 'release-manifest.sha256'

# Expected week folders. They must exist before a manifest is produced; use
# -AllowPartialEvidence to record a missing folder as pending instead.
$requiredWeekPatterns = @('w07-*', 'w09-*', 'w12-*', 'w13-*', 'w14-*')
$missingWeekPatterns = [System.Collections.Generic.List[string]]::new()
foreach ($pattern in $requiredWeekPatterns) {
    $matches = @(Get-ChildItem -LiteralPath $evidenceRoot -Directory -Filter $pattern -ErrorAction SilentlyContinue)
    if ($matches.Count -eq 0) {
        $missingWeekPatterns.Add($pattern)
    }
}
if ($missingWeekPatterns.Count -gt 0 -and -not $AllowPartialEvidence) {
    throw ("Member A evidence is incomplete: no directory matches $($missingWeekPatterns -join ', ') under '$evidenceRoot'. " +
        "Add the evidence first, or pass -AllowPartialEvidence to record the gap in pendingExecutions.")
}

$selected = [System.Collections.Generic.List[System.IO.FileInfo]]::new()
$seen = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

# Evidence tree: evidence/member-a/** excluding *.log, TestResults/ and the
# manifest/sidecar themselves.
Get-ChildItem -LiteralPath $evidenceRoot -Recurse -File -Force | ForEach-Object {
    $full = $_.FullName
    if ($_.Extension -eq '.log') { return }
    $relative = Get-RepoRelativePath -BasePath $repoRoot -FullPath $full
    if ($relative -match '(^|/)TestResults(/|$)') { return }
    if ($full -eq $manifestPath -or $full -eq $sidecarPath) { return }
    if ($seen.Add($full)) { $selected.Add($_) }
}

# A-owned tooling that exists.
if (Test-Path -LiteralPath $scriptsTestRoot -PathType Container) {
    Get-ChildItem -LiteralPath $scriptsTestRoot -File -Force | Where-Object {
        $_.Name -like 'a-*' -or $_.Name -eq 'run-a-final-rehearsal.ps1'
    } | ForEach-Object {
        $full = $_.FullName
        if ($_.Extension -eq '.log') { return }
        if ($seen.Add($full)) { $selected.Add($_) }
    }
}

if ($selected.Count -eq 0) {
    throw "No evidence files or A-owned scripts found under '$evidenceRoot' and '$scriptsTestRoot'. Refusing to write an empty release manifest."
}

$fileEntries = [System.Collections.Generic.List[object]]::new()
$sortedFiles = $selected | Sort-Object -Property @{ Expression = { $_.FullName.ToLowerInvariant() } }
foreach ($file in $sortedFiles) {
    $fileEntries.Add([ordered]@{
            path   = Get-RepoRelativePath -BasePath $repoRoot -FullPath $file.FullName
            sha256 = Get-Sha256Hex -LiteralPath $file.FullName
            bytes  = [int64]$file.Length
        })
}

$pending = [System.Collections.Generic.List[string]]::new()
foreach ($entry in $PendingExecution) {
    if (-not [string]::IsNullOrWhiteSpace($entry) -and -not $pending.Contains($entry)) {
        $pending.Add($entry)
    }
}
foreach ($pattern in $missingWeekPatterns) {
    $message = "evidence directory missing: evidence/member-a/$pattern (partial evidence admitted via -AllowPartialEvidence)"
    if (-not $pending.Contains($message)) { $pending.Add($message) }
}
$rehearsalArtifacts = @($selected | Where-Object { $_.Name -in @('rounds.txt', 'run.json') })
if ($rehearsalArtifacts.Count -eq 0) {
    $rehearsalNotice = 'final rehearsal (scripts/test/run-a-final-rehearsal.ps1): no rounds.txt or run.json artifact recorded under evidence/member-a'
    if (-not $pending.Contains($rehearsalNotice)) { $pending.Add($rehearsalNotice) }
}

$branch = 'unknown'
try {
    $branch = (& git -C $repoRoot rev-parse --abbrev-ref HEAD 2>$null)
    if ($null -eq $branch -or [string]::IsNullOrWhiteSpace($branch) -or $LASTEXITCODE -ne 0) {
        $branch = 'unknown'
    }
    else {
        $branch = $branch.Trim()
    }
}
catch {
    $branch = 'unknown'
}

$totalBytes = 0L
foreach ($entry in $fileEntries) { $totalBytes += [int64]$entry.bytes }

$manifest = [ordered]@{
    scope            = 'Member A release evidence'
    generatedAtUtc   = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ', [System.Globalization.CultureInfo]::InvariantCulture)
    runId            = $RunId
    branch           = $branch
    sourceCommit     = $Commit.ToLowerInvariant()
    outputDir        = Get-RepoRelativePath -BasePath $repoRoot -FullPath $outputFull
    hashAlgorithm    = 'SHA-256'
    hashInput        = 'raw file bytes (no text or line-ending normalization)'
    fileCount        = $fileEntries.Count
    totalBytes       = $totalBytes
    files            = @($fileEntries)
    pendingExecutions = @($pending)
    checksums        = 'release-manifest.sha256'
}

$json = ($manifest | ConvertTo-Json -Depth 8) -replace "`r`n", "`n"
$json += "`n"

[System.IO.Directory]::CreateDirectory($outputFull) | Out-Null
[System.IO.File]::WriteAllText($manifestPath, $json, [System.Text.UTF8Encoding]::new($false))

$manifestHash = Get-Sha256Hex -LiteralPath $manifestPath
$manifestRelative = Get-RepoRelativePath -BasePath $repoRoot -FullPath $manifestPath
[System.IO.File]::WriteAllText($sidecarPath, "$manifestHash  $manifestRelative`n", [System.Text.UTF8Encoding]::new($false))

Write-Host "Release manifest: $manifestPath"
Write-Host "Files hashed: $($fileEntries.Count) (total $totalBytes bytes)"
Write-Host "Pending executions: $($pending.Count)"
Write-Host "release-manifest.json SHA-256: $manifestHash"
Write-Host "checksum sidecar: $sidecarPath"
