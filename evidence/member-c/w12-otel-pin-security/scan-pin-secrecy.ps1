# C-W12-M02 repeatable source-sink scan. It checks production source only;
# fixture values in tests are deliberately excluded from this scan.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$backend = Get-ChildItem (Join-Path $root 'backend/src') -Recurse -File -Filter *.cs |
    Where-Object { $_.FullName -notmatch '\\(bin|obj|.*\.Tests)\\' }
$android = Get-ChildItem (Join-Path $root 'android') -Recurse -File -Include *.kt,*.java |
    Where-Object { $_.FullName -notmatch '\\(build|test|androidTest)\\' }
$hits = @()

Write-Output 'SINK: backend structured logging'
$matches = $backend | Select-String -Pattern 'Log(?:Trace|Debug|Information|Warning|Error|Critical)?\s*\([^\r\n]*(?:pickup\s*pin|pickupPin|clearPin|pinCode|challengePin)' -CaseSensitive:$false
Write-Output ("Matches: {0}" -f @($matches).Count)
$hits += $matches

Write-Output 'SINK: backend trace attributes/baggage'
$matches = $backend | Select-String -Pattern '(?:SetTag|AddBaggage|SetBaggage)\s*\(\s*"[^"]*(?:pickup\s*pin|pickupPin|clearPin|pinCode|challengePin)' -CaseSensitive:$false
Write-Output ("Matches: {0}" -f @($matches).Count)
$hits += $matches

Write-Output 'SINK: Android logging of PIN or precise location fields'
$matches = $android | Select-String -Pattern 'Log\.[vdiew]\s*\([^\r\n]*(?:\bpin\b|pickupPin|clearPin|latitude|longitude|\blat\b|\blng\b)' -CaseSensitive:$false
Write-Output ("Matches: {0}" -f @($matches).Count)
$hits += $matches

Write-Output 'SINK: Android analytics fixture'
$matches = $android | Select-String -Pattern '(?:FirebaseAnalytics|analytics)[^\r\n]*(?:\bpin\b|pickupPin|clearPin)' -CaseSensitive:$false
Write-Output ("Matches: {0}" -f @($matches).Count)
$hits += $matches

Write-Output 'SINK: FCM signal model'
$fcmFile = Get-Content (Join-Path $root 'backend/src/Workers/Notification/NotificationSignal.cs') -Raw
$fcmHits = [regex]::Matches($fcmFile, '(?i)(clear\s*pin|pickupPin|pinCode|challengePin)')
Write-Output ("Matches: {0}" -f $fcmHits.Count)
$hits += $fcmHits

Write-Output 'SINK: generic Pickup verification error body'
$errorFile = Get-Content (Join-Path $root 'backend/src/Services/Trip/Api/DriverTripEndpoints.cs') -Raw
$errorHits = [regex]::Matches($errorFile, '(?i)(clear\s*pin|pickupPin|pinCode|challengePin)')
Write-Output ("Matches: {0}" -f $errorHits.Count)
$hits += $errorHits

if ($hits.Count -gt 0) {
    Write-Output 'PIN secrecy scan FAILED: production sink contains a clear-PIN-like reference.'
    exit 1
}
Write-Output 'PIN secrecy source-sink scan PASS: 0 clear-PIN references in scanned production sinks.'
