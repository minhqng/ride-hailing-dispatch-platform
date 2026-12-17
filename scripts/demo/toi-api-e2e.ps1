#requires -Version 7.0
<#
.SYNOPSIS
    Backend-only TỚI E2E against the live local integration stack.

.DESCRIPTION
    Drives the canonical Rider/Driver flow through the authenticated Gateway:
      create ride -> Matching offer -> Driver accept -> Rider pickup PIN ->
      Driver PIN verify -> Driver start -> Driver complete.

    Tokens are minted with WSL python and the untracked .env. The Driver session
    epoch/lifecycle session id is read from Postgres via WSL docker exec. The
    driver session is never recovered or replaced while the Driver is AVAILABLE.
    A normal location heartbeat may be sent to keep the AVAILABLE projection
    matchable.

    Tokens and PINs are never printed. Only HTTP status codes, tripId and state
    are written to the console.

.PARAMETER DryRun
    Validates every request body shape and prints the request plan without
    sending a single mutating HTTP request.

.EXAMPLE
    pwsh -NoProfile -File scripts/demo/toi-api-e2e.ps1 -DryRun

.EXAMPLE
    pwsh -NoProfile -File scripts/demo/toi-api-e2e.ps1 -GatewayBaseUrl http://127.0.0.1:8090
#>
[CmdletBinding()]
param(
    [string]$GatewayBaseUrl = 'http://127.0.0.1:8090',
    [switch]$DryRun,
    [string]$WslDistro = 'Ubuntu-24.04',
    [string]$ProjectName = 'ride-hailing-mobile-integration',
    [string]$DriverId = 'driver-demo',
    [string]$RiderId = 'rider-demo',
    [ValidateRange(1, 60)]
    [int]$TokenMinutes = 60,
    [ValidateRange(10, 300)]
    [int]$OfferTimeoutSeconds = 90,
    [ValidateRange(10, 300)]
    [int]$DriverReadyTimeoutSeconds = 60,
    [ValidateRange(10, 300)]
    [int]$PaymentTimeoutSeconds = 90
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$script:Gateway = $GatewayBaseUrl.Trim().TrimEnd('/')
$script:RepoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$script:EnvPath = Join-Path $script:RepoRoot '.env'
$script:MintScript = Join-Path $script:RepoRoot 'scripts\local-integration\mint-token.py'
$script:Secrets = [System.Collections.Generic.List[string]]::new()
$script:Results = [System.Collections.Generic.List[object]]::new()
$script:RiderToken = $null
$script:DriverToken = $null
$script:DriverEpoch = 0L
$script:DriverSessionId = $null
$script:TripId = $null
$script:FinalState = $null
$script:ExitCode = 0
$script:Pin = $null

$script:Pickup = @{ latitude = 21.0287; longitude = 105.8524 }   # Hoan Kiem
$script:Dropoff = @{ latitude = 21.0313; longitude = 105.8128 }  # Lotte Center

function Add-Secret {
    param([string]$Value)
    if (-not [string]::IsNullOrWhiteSpace($Value) -and -not $script:Secrets.Contains($Value)) {
        $script:Secrets.Add($Value)
    }
}

function Protect-Text {
    param([string]$Text)
    if ([string]::IsNullOrEmpty($Text)) { return $Text }
    foreach ($secret in $script:Secrets) {
        if (-not [string]::IsNullOrEmpty($secret)) {
            $Text = $Text.Replace($secret, '***')
        }
    }
    return $Text
}

function Fail {
    param([string]$Message)
    throw (Protect-Text $Message)
}

function Write-Section {
    param([string]$Text)
    Write-Host ""
    Write-Host "== $Text ==" -ForegroundColor Cyan
}

function Write-Result {
    param(
        [string]$Step,
        [int]$Status,
        [string]$TripId = '-',
        [string]$State = '-'
    )
    $line = "[{0}] HTTP {1} tripId={2} state={3}" -f $Step, $Status, $TripId, $State
    Write-Host $line
    $script:Results.Add([pscustomobject]@{
            Step   = $Step
            Status = $Status
            TripId = $TripId
            State  = $State
        })
}

function ConvertTo-WslPath {
    param([string]$WindowsPath)
    $full = [IO.Path]::GetFullPath($WindowsPath)
    if ($full -notmatch '^([A-Za-z]):\\(.*)$') {
        Fail "Cannot convert '$WindowsPath' to a WSL path."
    }
    $rest = $matches[2].Replace('\', '/')
    if ($rest.Contains("'")) {
        Fail "Path contains a single quote and cannot be passed safely to WSL."
    }
    return "/mnt/$($matches[1].ToLowerInvariant())/$rest"
}

function Invoke-WslBash {
    param([string]$BashScript, [string]$Label)
    $wsl = (Get-Command wsl.exe -ErrorAction SilentlyContinue).Source
    if (-not $wsl) { $wsl = (Get-Command wsl -ErrorAction SilentlyContinue).Source }
    if (-not $wsl) { Fail 'wsl.exe was not found.' }

    # Pass the script as base64 through a single-line wrapper. Windows -> WSL
    # argument conversion does not reliably preserve embedded newlines and
    # dollar signs in a multi-line bash -lc argument.
    $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($BashScript))
    $wrapper = "printf '%s' '$encoded' | base64 -d | bash"
    $output = & $wsl -d $WslDistro -u root -- bash -lc $wrapper 2>&1 | Out-String
    $exit = $LASTEXITCODE
    if ($exit -ne 0) {
        $safe = Protect-Text $output.Trim()
        Fail "$Label failed (exit $exit). $safe"
    }
    return $output
}

function Get-DriverRow {
    $sql = "SELECT status, version, session_epoch, COALESCE(lifecycle_session_id, ''), COALESCE(lifecycle_sequence_no, -1), COALESCE(location_sequence_no, -1), updated_at FROM drivers WHERE driver_id = '$DriverId';"
    $b64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($sql))
    $template = @'
set -euo pipefail
cid=$(docker ps -q -f label=com.docker.compose.project=__PROJECT__ -f label=com.docker.compose.service=postgres | head -n1)
[ -n "$cid" ] || { echo "POSTGRES_CONTAINER_NOT_FOUND" >&2; exit 3; }
printf '%s' '__SQL__' | base64 -d | docker exec -i "$cid" psql -U postgres -d __DB__ -A -t -F '|' -f -
'@
    $bash = $template.Replace('__PROJECT__', $ProjectName).Replace('__DB__', $script:DriverDb).Replace('__SQL__', $b64)
    $out = Invoke-WslBash -BashScript $bash -Label 'read driver row via WSL docker exec'
    $lines = @($out -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
    if ($lines.Count -lt 1) { Fail "Driver row '$DriverId' was not found." }
    $parts = @($lines[0] -split '\|')
    if ($parts.Count -ne 7) { Fail "Unexpected driver row shape for '$DriverId'." }
    try {
        $updatedAt = [DateTimeOffset]::Parse($parts[6], [Globalization.CultureInfo]::InvariantCulture).UtcDateTime
        return [pscustomobject]@{
            Status      = [string]$parts[0]
            Version     = [int]$parts[1]
            Epoch       = [long]$parts[2]
            SessionId   = [string]$parts[3]
            LifecycleSeq = [long]$parts[4]
            LocationSeq = [long]$parts[5]
            UpdatedAt   = $updatedAt
        }
    }
    catch {
        Fail "Could not parse the driver row for '$DriverId'."
    }
}

function Get-DriverProjection {
    $template = @'
set -euo pipefail
cid=$(docker ps -q -f label=com.docker.compose.project=__PROJECT__ -f label=com.docker.compose.service=redis | head -n1)
[ -n "$cid" ] || { echo "REDIS_CONTAINER_NOT_FOUND" >&2; exit 3; }
score=$(docker exec "$cid" redis-cli --raw ZSCORE driver:candidates __DRIVER__)
status=$(docker exec "$cid" redis-cli --raw HGET driver:projection:__DRIVER__ derivedStatus)
captured=$(docker exec "$cid" redis-cli --raw HGET driver:projection:__DRIVER__ capturedAt)
printf '%s|%s|%s\n' "$score" "$status" "$captured"
'@
    $bash = $template.Replace('__PROJECT__', $ProjectName).Replace('__DRIVER__', $DriverId)
    $out = Invoke-WslBash -BashScript $bash -Label 'read driver projection via WSL docker exec'
    $line = @($out -split "`r?`n" | Where-Object { $_.Trim() -ne '' } | Select-Object -First 1)
    if ($line.Count -eq 0) { return [pscustomobject]@{ InGeo = $false; Status = $null; CapturedAt = $null } }
    $parts = @($line[0].Trim() -split '\|')
    $captured = $null
    if ($parts.Count -ge 3 -and -not [string]::IsNullOrWhiteSpace($parts[2])) {
        try { $captured = [DateTimeOffset]::Parse($parts[2], [Globalization.CultureInfo]::InvariantCulture).UtcDateTime } catch { }
    }
    return [pscustomobject]@{
        InGeo      = -not [string]::IsNullOrWhiteSpace($parts[0])
        Status     = if ($parts.Count -ge 2) { [string]$parts[1] } else { $null }
        CapturedAt = $captured
    }
}

function New-IntegrationToken {
    param(
        [ValidateSet('Rider', 'Driver')]
        [string]$Role,
        [string]$Subject,
        [long]$Epoch = 0,
        [string]$SessionId = ''
    )

    if ($Subject -notmatch '^[A-Za-z0-9_-]{1,64}$') { Fail "Token subject '$Subject' is not a safe demo identity." }
    if ($Role -eq 'Driver' -and $SessionId -notmatch '^[A-Za-z0-9._:-]{1,128}$') {
        Fail 'Driver session id contains characters that cannot be passed safely to the token minter.'
    }

    $pythonArgs = "--role $Role --subject $Subject --minutes $TokenMinutes"
    if ($Role -eq 'Driver') {
        $pythonArgs += " --driver-session-epoch $Epoch --driver-session-id $SessionId"
    }

    $wslRepo = ConvertTo-WslPath $script:RepoRoot
    $template = @'
set -euo pipefail
cd '__REPO__'
set -a
. ./.env
set +a
PYTHONUTF8=1 python3 scripts/local-integration/mint-token.py __ARGS__
'@
    $bash = $template.Replace('__REPO__', $wslRepo).Replace('__ARGS__', $pythonArgs)
    $out = (Invoke-WslBash -BashScript $bash -Label "mint $Role token").Trim()
    $token = @($out -split "`r?`n" | Where-Object { $_.Trim() -ne '' } | Select-Object -Last 1)
    if ($token.Count -eq 0 -or $token[0] -notmatch '^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$') {
        Fail "Token mint for role $Role returned an unexpected value."
    }
    $value = $token[0].Trim()
    Add-Secret $value
    return $value
}

function Invoke-Api {
    param(
        [ValidateSet('GET', 'POST')]
        [string]$Method,
        [string]$Path,
        [string]$Token,
        $Body,
        [hashtable]$ExtraHeaders = @{},
        [int]$TimeoutSec = 20
    )

    $headers = @{}
    if (-not [string]::IsNullOrWhiteSpace($Token)) { $headers['Authorization'] = "Bearer $Token" }
    foreach ($key in $ExtraHeaders.Keys) { $headers[$key] = $ExtraHeaders[$key] }

    $params = @{
        Uri                = "$($script:Gateway)$Path"
        Method             = $Method
        Headers            = $headers
        TimeoutSec         = $TimeoutSec
        SkipHttpErrorCheck = $true
        UseBasicParsing    = $true
    }
    if ($null -ne $Body) {
        $params['ContentType'] = 'application/json'
        $params['Body'] = ($Body | ConvertTo-Json -Depth 10 -Compress)
    }

    $response = Invoke-WebRequest @params
    $json = $null
    if (-not [string]::IsNullOrWhiteSpace($response.Content)) {
        try { $json = $response.Content | ConvertFrom-Json } catch { }
    }
    return [pscustomobject]@{
        Status = [int]$response.StatusCode
        Json   = $json
        Raw    = $response.Content
    }
}

function Assert-Status {
    param($Response, [int[]]$Expected, [string]$Step)
    if ($Response.Status -notin $Expected) {
        $code = if ($Response.Json -and $Response.Json.PSObject.Properties.Name -contains 'code') { [string]$Response.Json.code } else { 'NO_CODE' }
        Fail "$Step expected HTTP $($Expected -join '/'), got HTTP $($Response.Status) code=$code."
    }
}

function Get-TripState {
    param($Snapshot)
    if ($null -eq $Snapshot) { return 'UNKNOWN' }
    return [string]$Snapshot.state
}

function Get-TripVersion {
    param($Snapshot)
    if ($null -eq $Snapshot -or $null -eq $Snapshot.statusVersion) { return 0L }
    return [long]$Snapshot.statusVersion
}

function New-CreateRideBody {
    return @{
        pickup        = $script:Pickup
        dropoff       = $script:Dropoff
        serviceTier   = 'CAR'
        paymentMethod = 'CASH'
    }
}

function New-AcceptBody {
    param($Offer)
    return @{
        operationId     = [guid]::NewGuid().ToString()
        reservationId   = [string]$Offer.reservationId
        matchingRound   = [int]$Offer.matchingRound
        expectedVersion = [long]$Offer.driverVersion
        correlationId   = [string]$Offer.correlationId
    }
}

function New-CommandBody {
    param($Offer, [long]$ExpectedVersion)
    return @{
        operationId     = [guid]::NewGuid().ToString()
        reservationId   = [string]$Offer.reservationId
        matchingRound   = [int]$Offer.matchingRound
        expectedVersion = $ExpectedVersion
    }
}

function Assert-Shape {
    param($Object, [string[]]$Required, [string]$Name)
    if ($null -eq $Object) { Fail "DryRun: $Name body is null." }
    foreach ($field in $Required) {
        if ($Object -is [hashtable]) {
            if (-not $Object.ContainsKey($field) -or $null -eq $Object[$field]) {
                Fail "DryRun: $Name is missing '$field'."
            }
        }
        elseif ($null -eq $Object.$field) {
            Fail "DryRun: $Name is missing '$field'."
        }
    }
}

function Invoke-DryRun {
    Write-Section 'DryRun: request-shape validation (no HTTP requests sent)'

    if ($script:Gateway -notmatch '^https?://[^/]+$') {
        Fail "GatewayBaseUrl '$script:Gateway' is not a bare absolute http(s) URL."
    }
    if ($DriverId -notmatch '^[A-Za-z0-9_-]{1,64}$') { Fail "DriverId '$DriverId' is not a safe demo identity." }
    if ($RiderId -notmatch '^[A-Za-z0-9_-]{1,64}$') { Fail "RiderId '$RiderId' is not a safe demo identity." }
    if ($ProjectName -notmatch '^[a-z0-9_-]+$') { Fail "ProjectName '$ProjectName' is not a simple compose project name." }

    $create = New-CreateRideBody
    Assert-Shape $create @('pickup', 'dropoff', 'serviceTier', 'paymentMethod') 'POST /rides'
    Assert-Shape $create.pickup @('latitude', 'longitude') 'POST /rides pickup'
    Assert-Shape $create.dropoff @('latitude', 'longitude') 'POST /rides dropoff'
    if ($create.serviceTier -notin @('MOTORBIKE', 'CAR', 'LARGE_CAR')) { Fail 'DryRun: invalid serviceTier.' }
    if ($create.paymentMethod -notin @('CASH', 'CARD', 'WALLET')) { Fail 'DryRun: invalid paymentMethod.' }

    $dummyOffer = [pscustomobject]@{
        tripId         = [guid]::NewGuid().ToString()
        reservationId  = [guid]::NewGuid().ToString()
        matchingRound  = 0
        driverVersion  = 1
        correlationId  = 'offer:' + [guid]::NewGuid().ToString()
    }
    $accept = New-AcceptBody $dummyOffer
    Assert-Shape $accept @('operationId', 'reservationId', 'matchingRound', 'expectedVersion', 'correlationId') 'POST /driver/trips/{tripId}/accept'
    if ([guid]::Parse($accept.operationId) -eq [guid]::Empty) { Fail 'DryRun: accept operationId is empty.' }
    if ([int]$accept.matchingRound -lt 0 -or [long]$accept.expectedVersion -lt 1) { Fail 'DryRun: invalid accept lineage.' }

    $verify = @{ challengeId = [guid]::NewGuid().ToString(); pin = '123456' }
    Assert-Shape $verify @('challengeId', 'pin') 'POST /driver/rides/{tripId}/pickup/verify'
    if ($verify.pin -notmatch '^\d{6}$') { Fail 'DryRun: PIN shape is not six digits.' }

    $start = New-CommandBody $dummyOffer 2
    $complete = New-CommandBody $dummyOffer 3
    foreach ($item in @(@('start', $start), @('complete', $complete))) {
        $name = $item[0]
        $body = $item[1]
        Assert-Shape $body @('operationId', 'reservationId', 'matchingRound', 'expectedVersion') "POST /driver/rides/{tripId}/$name"
        if ([guid]::Parse($body.operationId) -eq [guid]::Empty) { Fail "DryRun: $name operationId is empty." }
    }

    Write-Host '  GET    /health/live'
    Write-Host '  GET    /driver/state (bearer Driver)'
    Write-Host '  GET    /rides/active (bearer Rider)'
    Write-Host '  POST   /driver/location (bearer Driver; refresh AVAILABLE projection)'
    Write-Host '  POST   /rides (bearer Rider; Idempotency-Key)'
    Write-Host '  GET    /driver-offers/current (bearer Driver)'
    Write-Host '  POST   /driver/trips/{tripId}/accept (bearer Driver)'
    Write-Host '  GET    /rides/{tripId}/pickup-challenge (bearer Rider)'
    Write-Host '  POST   /driver/rides/{tripId}/pickup/verify (bearer Driver)'
    Write-Host '  POST   /driver/rides/{tripId}/start (bearer Driver)'
    Write-Host '  POST   /driver/rides/{tripId}/complete (bearer Driver)'
    Write-Host 'DryRun OK: request shapes are valid; no token was minted and no request was sent.' -ForegroundColor Green
}

function Wait-DriverSessionReady {
    param([long]$TimeoutSeconds)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $last = 'UNKNOWN'
    do {
        $row = Get-DriverRow
        if ($row.Status -in @('AVAILABLE', 'OFFLINE')) {
            return $row
        }
        $last = $row.Status
        Start-Sleep -Milliseconds 1000
    } while ((Get-Date) -lt $deadline)
    Fail "Driver '$DriverId' is busy with another trip (state=$last). Refusing to change its session or trip."
}

function Send-DriverLocation {
    param($Row)
    $sequence = [Math]::Max([long]$Row.LifecycleSeq, [long]$Row.LocationSeq) + 1
    $capturedAt = [DateTime]::UtcNow
    if ($Row.UpdatedAt -and $capturedAt -lt $Row.UpdatedAt) {
        $capturedAt = $Row.UpdatedAt.AddMilliseconds(1)
    }
    $body = @{
        deviceSessionId = $Row.SessionId
        sequenceNo      = $sequence
        messageId       = [guid]::NewGuid().ToString()
        lat             = 21.0245
        lon             = 105.8490
        capturedAt      = $capturedAt.ToString('o')
        accuracyMeters  = 20.0
        sessionEpoch    = [long]$Row.Epoch
    }
    return Invoke-Api -Method POST -Path '/driver/location' -Token $script:DriverToken -Body $body
}

function Send-GoOnline {
    param($Row)
    $sequence = [Math]::Max([long]$Row.LifecycleSeq, [long]$Row.LocationSeq) + 1
    $body = @{
        deviceSessionId = $Row.SessionId
        sequenceNo      = $sequence
        messageId       = [guid]::NewGuid().ToString()
        lat             = 21.0245
        lon             = 105.8490
        capturedAt      = [DateTime]::UtcNow.ToString('o')
        accuracyMeters  = 20.0
        sessionEpoch    = [long]$Row.Epoch
    }
    return Invoke-Api -Method POST -Path '/driver/go-online' -Token $script:DriverToken -Body $body
}

function Ensure-DriverMatchable {
    $deadline = (Get-Date).AddSeconds($DriverReadyTimeoutSeconds)
    $lastState = 'UNKNOWN'
    do {
        $row = Wait-DriverSessionReady -TimeoutSeconds ([Math]::Max(5, [int](( $deadline - (Get-Date)).TotalSeconds)))
        if ($row.Epoch -le 0 -or [string]::IsNullOrWhiteSpace($row.SessionId)) {
            Fail 'Driver has no usable session epoch/session id; refusing to invent one.'
        }
        if ($row.Epoch -ne $script:DriverEpoch -or $row.SessionId -ne $script:DriverSessionId) {
            $script:DriverEpoch = $row.Epoch
            $script:DriverSessionId = $row.SessionId
            $script:DriverToken = New-IntegrationToken -Role Driver -Subject $DriverId -Epoch $row.Epoch -SessionId $row.SessionId
            Write-Host '  driver session refreshed from Postgres (minted token; session unchanged)' -ForegroundColor DarkGray
        }

        $state = Invoke-Api -Method GET -Path '/driver/state' -Token $script:DriverToken
        Assert-Status $state @(200) 'GET /driver/state'
        $lastState = [string]$state.Json.status
        if ($lastState -eq 'OFFLINE') {
            $online = Send-GoOnline $row
            Assert-Status $online @(200) 'POST /driver/go-online'
            Write-Host "  driver go-online accepted (HTTP $($online.Status))"
            Start-Sleep -Milliseconds 500
            continue
        }
        if ($lastState -ne 'AVAILABLE') {
            Start-Sleep -Milliseconds 1000
            continue
        }

        $location = Send-DriverLocation $row
        if ($location.Status -eq 409 -and $location.Json -and $location.Json.code -in @('STALE_FIX', 'STALE_COMMAND')) {
            # Another heartbeat or a release changed the row between read and write.
            Start-Sleep -Milliseconds 750
            continue
        }
        Assert-Status $location @(200) 'POST /driver/location'

        $projection = Get-DriverProjection
        $fresh = $false
        if ($projection.CapturedAt) {
            $age = ([DateTime]::UtcNow - $projection.CapturedAt).TotalSeconds
            $fresh = $age -ge -5 -and $age -le 45
        }
        if ($projection.InGeo -and $projection.Status -eq 'AVAILABLE' -and $fresh) {
            Write-Host "  driver projection ready (GEO present, state=AVAILABLE)"
            return
        }
        Start-Sleep -Milliseconds 1000
    } while ((Get-Date) -lt $deadline)

    Fail "Driver '$DriverId' did not become matchable (last state=$lastState). Redis GEO/projection is absent or stale."
}

function Clear-ActiveRide {
    $active = Invoke-Api -Method GET -Path '/rides/active' -Token $script:RiderToken
    if ($active.Status -eq 404) {
        Write-Result 'cleanup-active' 404 '-' 'NONE'
        return
    }
    Assert-Status $active @(200) 'GET /rides/active (cleanup)'
    $tripId = [string]$active.Json.tripId
    $state = Get-TripState $active.Json
    if ($state -eq 'IN_PROGRESS') {
        Fail "Rider '$RiderId' already has an IN_PROGRESS trip '$tripId'; it cannot be safely cancelled by this script."
    }
    if ($state -notin @('MATCHING', 'DRIVER_RESERVED', 'DRIVER_ACCEPTED', 'DRIVER_ARRIVED', 'READY_TO_START', 'RECOVERING')) {
        Fail "Rider '$RiderId' has an active trip '$tripId' in state '$state' that this script will not cancel."
    }

    $cancelBody = @{ expectedVersion = Get-TripVersion $active.Json }
    $cancel = Invoke-Api -Method POST -Path "/rides/$tripId/cancel" -Token $script:RiderToken -Body $cancelBody
    Assert-Status $cancel @(200) 'POST /rides/{tripId}/cancel (cleanup)'
    $cancelledState = Get-TripState $cancel.Json
    Write-Result 'cleanup-active' $cancel.Status $tripId $cancelledState

    $deadline = (Get-Date).AddSeconds(30)
    do {
        Start-Sleep -Milliseconds 750
        $again = Invoke-Api -Method GET -Path '/rides/active' -Token $script:RiderToken
        if ($again.Status -eq 404) { return }
    } while ((Get-Date) -lt $deadline)
    Fail "Cleanup cancelled trip '$tripId' but it still appears active after 30 s."
}

function Wait-TripPaymentReady {
    param([string]$TripId, [long]$TimeoutSeconds)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $lastState = 'UNKNOWN'
    do {
        $trip = Invoke-Api -Method GET -Path "/rides/$TripId" -Token $script:RiderToken
        Assert-Status $trip @(200) 'GET /rides/{tripId} (payment readiness)'
        $lastState = Get-TripState $trip.Json
        if ($lastState -in @('READY_TO_START', 'IN_PROGRESS', 'COMPLETED')) {
            if ([bool]$trip.Json.isPaymentAuthorized -or $lastState -ne 'READY_TO_START') {
                return $trip.Json
            }
        }
        if ($lastState -in @('CANCELLED', 'MATCH_FAILED')) {
            Fail "Trip '$TripId' became $lastState before payment authorization."
        }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    Fail "Trip '$TripId' did not reach READY_TO_START with payment authorized (last state=$lastState)."
}

function Wait-DriverOnTrip {
    param([string]$TripId, [long]$TimeoutSeconds)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $last = 'UNKNOWN'
    do {
        $state = Invoke-Api -Method GET -Path '/driver/state' -Token $script:DriverToken
        if ($state.Status -eq 200) {
            $last = [string]$state.Json.status
            if ($last -eq 'ON_TRIP') { return }
        }
        $driverTrip = Invoke-Api -Method GET -Path "/driver/rides/$TripId" -Token $script:DriverToken
        if ($driverTrip.Status -eq 200) {
            $tripState = Get-TripState $driverTrip.Json
            if ($tripState -in @('IN_PROGRESS', 'COMPLETED')) { return }
        }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    Fail "Driver did not reach ON_TRIP for trip '$TripId' (last state=$last)."
}

function Invoke-CleanupAfterFailure {
    if ([string]::IsNullOrWhiteSpace($script:TripId)) { return }
    if ($script:FinalState -in @('COMPLETED', 'CANCELLED', 'MATCH_FAILED')) { return }
    try {
        $trip = Invoke-Api -Method GET -Path "/rides/$($script:TripId)" -Token $script:RiderToken
        if ($trip.Status -ne 200) {
            Write-Result 'cleanup-failure' $trip.Status $script:TripId 'UNKNOWN'
            return
        }
        $state = Get-TripState $trip.Json
        if ($state -in @('COMPLETED', 'CANCELLED', 'MATCH_FAILED', 'IN_PROGRESS')) {
            Write-Result 'cleanup-failure' 200 $script:TripId $state
            return
        }
        $body = @{ expectedVersion = Get-TripVersion $trip.Json }
        $cancel = Invoke-Api -Method POST -Path "/rides/$($script:TripId)/cancel" -Token $script:RiderToken -Body $body
        Write-Result 'cleanup-failure' $cancel.Status $script:TripId (Get-TripState $cancel.Json)
    }
    catch {
        Write-Host "  cleanup-failure: could not cancel trip (see error above)." -ForegroundColor DarkYellow
    }
}

function Invoke-Live {
    Write-Section 'Preflight'
    foreach ($path in @($script:EnvPath, $script:MintScript)) {
        if (-not (Test-Path -LiteralPath $path)) { Fail "Required file is missing: $path" }
    }
    if ($script:Gateway -notmatch '^https?://[^/]+$') {
        Fail "GatewayBaseUrl '$script:Gateway' is not a bare absolute http(s) URL."
    }
    if ($DriverId -notmatch '^[A-Za-z0-9_-]{1,64}$') { Fail "DriverId '$DriverId' is not a safe demo identity." }
    if ($RiderId -notmatch '^[A-Za-z0-9_-]{1,64}$') { Fail "RiderId '$RiderId' is not a safe demo identity." }
    if ($ProjectName -notmatch '^[a-z0-9_-]+$') { Fail "ProjectName '$ProjectName' is not a simple compose project name." }

    $envMap = @{}
    foreach ($line in Get-Content -LiteralPath $script:EnvPath) {
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
            $envMap[$matches[1]] = $matches[2].Trim()
        }
    }
    $script:DriverDb = $envMap['POSTGRES_DB_DRIVER']
    if ([string]::IsNullOrWhiteSpace($script:DriverDb)) { $script:DriverDb = 'driver_db' }
    if ($script:DriverDb -notmatch '^[A-Za-z0-9_]+$') { Fail 'POSTGRES_DB_DRIVER is not a simple PostgreSQL identifier.' }

    $health = Invoke-Api -Method GET -Path '/health/live'
    Assert-Status $health @(200) 'GET /health/live'
    Write-Result 'health' $health.Status '-' 'LIVE'

    Write-Section 'Driver authority'
    $row = Get-DriverRow
    if ($row.Status -notin @('AVAILABLE', 'OFFLINE', 'RESERVED', 'ON_TRIP')) {
        Fail "Driver '$DriverId' is in unexpected state '$($row.Status)'."
    }
    Write-Host "  Postgres driver row: state=$($row.Status), version=$($row.Version)"

    if ($row.Epoch -eq 0 -or [string]::IsNullOrWhiteSpace($row.SessionId)) {
        Write-Section 'Driver session bootstrap (no session exists yet)'
        $bootstrapSession = 'bootstrap-' + [guid]::NewGuid().ToString('N')
        $bootstrapToken = New-IntegrationToken -Role Driver -Subject $DriverId -Epoch 0 -SessionId $bootstrapSession
        $requestId = [guid]::NewGuid().ToString()
        $recovery = Invoke-Api -Method POST -Path '/driver/session-recoveries' -Token $bootstrapToken -Body @{
            requestId       = $requestId
            expectedEpoch   = 0
            expectedVersion = [int]$row.Version
        }
        Assert-Status $recovery @(200) 'POST /driver/session-recoveries'
        Write-Result 'session-recovery' $recovery.Status '-' 'GRANTED'
        $row = Get-DriverRow
    }

    $script:DriverEpoch = [long]$row.Epoch
    $script:DriverSessionId = [string]$row.SessionId
    if ($script:DriverEpoch -le 0 -or [string]::IsNullOrWhiteSpace($script:DriverSessionId)) {
        Fail 'Driver has no current session epoch/session id.'
    }
    $script:RiderToken = New-IntegrationToken -Role Rider -Subject $RiderId
    $script:DriverToken = New-IntegrationToken -Role Driver -Subject $DriverId -Epoch $script:DriverEpoch -SessionId $script:DriverSessionId
    Write-Host '  Rider and Driver tokens minted for 60 minutes (not printed).'

    $driverState = Invoke-Api -Method GET -Path '/driver/state' -Token $script:DriverToken
    Assert-Status $driverState @(200) 'GET /driver/state'
    $driverStateName = [string]$driverState.Json.status
    if ($driverStateName -notin @('AVAILABLE', 'OFFLINE', 'RESERVED', 'ON_TRIP')) {
        Fail "GET /driver/state returned unexpected state '$driverStateName'."
    }
    Write-Result 'driver-state' $driverState.Status '-' $driverStateName

    Write-Section 'Start cleanup'
    Clear-ActiveRide
    $riderActive = Invoke-Api -Method GET -Path '/rides/active' -Token $script:RiderToken
    Assert-Status $riderActive @(404) 'GET /rides/active (post-cleanup)'
    Write-Result 'cleanup-verify' $riderActive.Status '-' 'NONE'

    Write-Section 'Ensure driver is AVAILABLE and matchable'
    Ensure-DriverMatchable

    Write-Section 'Create ride'
    $createBody = New-CreateRideBody
    $create = Invoke-Api -Method POST -Path '/rides' -Token $script:RiderToken -Body $createBody `
        -ExtraHeaders @{ 'Idempotency-Key' = [guid]::NewGuid().ToString() }
    if ($create.Status -eq 409 -and $create.Json -and $create.Json.code -eq 'ACTIVE_TRIP_CONFLICT') {
        Fail "Create ride hit ACTIVE_TRIP_CONFLICT for trip '$($create.Json.resourceId)' after cleanup."
    }
    Assert-Status $create @(201) 'POST /rides'
    $script:TripId = [string]$create.Json.tripId
    $script:FinalState = Get-TripState $create.Json
    Write-Result 'create-ride' $create.Status $script:TripId $script:FinalState

    Write-Section 'Wait for matching offer'
    $offer = $null
    $deadline = (Get-Date).AddSeconds($OfferTimeoutSeconds)
    $lastOfferStatus = 0
    $lastOfferOutcome = 'UNKNOWN'
    do {
        $offerReply = Invoke-Api -Method GET -Path '/driver-offers/current' -Token $script:DriverToken
        $lastOfferStatus = $offerReply.Status
        if ($offerReply.Status -ne 200) {
            Start-Sleep -Milliseconds 750
            continue
        }
        $lastOfferOutcome = [string]$offerReply.Json.outcome
        if ($lastOfferOutcome -eq 'CURRENT' -and $null -ne $offerReply.Json.offer) {
            if ([string]$offerReply.Json.offer.tripId -eq $script:TripId) {
                $offer = $offerReply.Json.offer
                Write-Result 'offer' $offerReply.Status $script:TripId ([string]$offerReply.Json.outcome)
                break
            }
            # Another trip currently owns the driver; keep polling until it clears.
        }
        elseif ($lastOfferOutcome -eq 'EXPIRED') {
            Fail "Driver offer for trip '$($script:TripId)' expired before accept."
        }

        $tripProbe = Invoke-Api -Method GET -Path "/rides/$($script:TripId)" -Token $script:RiderToken
        if ($tripProbe.Status -eq 200) {
            $probeState = Get-TripState $tripProbe.Json
            if ($probeState -in @('MATCH_FAILED', 'CANCELLED')) {
                $script:FinalState = $probeState
                Fail "Trip '$($script:TripId)' became $probeState before a driver offer was available."
            }
        }
        Start-Sleep -Milliseconds 750
    } while ((Get-Date) -lt $deadline)

    if ($null -eq $offer) {
        Fail "No CURRENT offer for trip '$($script:TripId)' after $OfferTimeoutSeconds s (last HTTP $lastOfferStatus, outcome=$lastOfferOutcome)."
    }

    Write-Section 'Driver accept'
    $acceptBody = New-AcceptBody $offer
    $accept = Invoke-Api -Method POST -Path "/driver/trips/$($script:TripId)/accept" -Token $script:DriverToken -Body $acceptBody
    Assert-Status $accept @(200) 'POST /driver/trips/{tripId}/accept'
    $acceptOutcome = [string]$accept.Json.outcome
    if ($acceptOutcome -notin @('Applied', 'Replay')) {
        Fail "Driver accept returned outcome '$acceptOutcome'."
    }
    Write-Result 'accept' $accept.Status $script:TripId $acceptOutcome

    Write-Section 'Rider reads pickup challenge'
    $challenge = $null
    $deadline = (Get-Date).AddSeconds(20)
    do {
        $challengeReply = Invoke-Api -Method GET -Path "/rides/$($script:TripId)/pickup-challenge" -Token $script:RiderToken
        if ($challengeReply.Status -eq 200) {
            $challenge = $challengeReply.Json
            break
        }
        if ($challengeReply.Status -in @(404, 409)) {
            Start-Sleep -Milliseconds 500
            continue
        }
        Assert-Status $challengeReply @(200) 'GET /rides/{tripId}/pickup-challenge'
    } while ((Get-Date) -lt $deadline)

    if ($null -eq $challenge) { Fail "No pickup challenge became readable for trip '$($script:TripId)'." }
    $script:Pin = [string]$challenge.pin
    Add-Secret $script:Pin
    if ($script:Pin -notmatch '^\d{6}$') { Fail 'Rider pickup challenge returned an invalid PIN shape.' }
    Write-Result 'pickup-challenge' 200 $script:TripId ([string]$challenge.state)

    Write-Section 'Driver verifies PIN'
    $verifyBody = @{
        challengeId = [string]$challenge.challengeId
        pin         = $script:Pin
    }
    $verify = Invoke-Api -Method POST -Path "/driver/rides/$($script:TripId)/pickup/verify" -Token $script:DriverToken -Body $verifyBody
    Assert-Status $verify @(200) 'POST /driver/rides/{tripId}/pickup/verify'
    if (-not [bool]$verify.Json.verified) { Fail 'Driver PIN verification did not report verified=true.' }
    Write-Result 'verify-pin' $verify.Status $script:TripId ([string]$verify.Json.state)

    Write-Section 'Wait for payment authorization'
    $readyTrip = Wait-TripPaymentReady -TripId $script:TripId -TimeoutSeconds $PaymentTimeoutSeconds
    $script:FinalState = Get-TripState $readyTrip
    if ($script:FinalState -ne 'READY_TO_START') {
        Fail "Trip '$($script:TripId)' is $($script:FinalState), expected READY_TO_START after payment authorization."
    }
    Write-Host "  trip state=$($script:FinalState), paymentAuthorized=$([bool]$readyTrip.isPaymentAuthorized)"

    Write-Section 'Driver start'
    $startBody = New-CommandBody $offer (Get-TripVersion $readyTrip)
    $start = Invoke-Api -Method POST -Path "/driver/rides/$($script:TripId)/start" -Token $script:DriverToken -Body $startBody
    Assert-Status $start @(200) 'POST /driver/rides/{tripId}/start'
    $script:FinalState = Get-TripState $start.Json
    if ($script:FinalState -ne 'IN_PROGRESS') {
        Fail "Start returned state '$($script:FinalState)', expected IN_PROGRESS."
    }
    Write-Result 'start' $start.Status $script:TripId $script:FinalState

    Write-Section 'Wait for Driver ON_TRIP'
    Wait-DriverOnTrip -TripId $script:TripId -TimeoutSeconds 30
    Write-Host '  driver state=ON_TRIP'

    Write-Section 'Driver complete'
    $current = Invoke-Api -Method GET -Path "/rides/$($script:TripId)" -Token $script:RiderToken
    Assert-Status $current @(200) 'GET /rides/{tripId} (completion version)'
    $completeBody = New-CommandBody $offer (Get-TripVersion $current.Json)
    $complete = Invoke-Api -Method POST -Path "/driver/rides/$($script:TripId)/complete" -Token $script:DriverToken -Body $completeBody
    Assert-Status $complete @(200) 'POST /driver/rides/{tripId}/complete'
    $script:FinalState = Get-TripState $complete.Json
    if ($script:FinalState -ne 'COMPLETED') {
        Fail "Complete returned state '$($script:FinalState)', expected COMPLETED."
    }
    Write-Result 'complete' $complete.Status $script:TripId $script:FinalState

    Write-Section 'Final reconciliation'
    $final = Invoke-Api -Method GET -Path "/rides/$($script:TripId)" -Token $script:RiderToken
    Assert-Status $final @(200) 'GET /rides/{tripId} (final)'
    $script:FinalState = Get-TripState $final.Json
    if ($script:FinalState -ne 'COMPLETED') {
        Fail "Final trip state is '$($script:FinalState)', expected COMPLETED."
    }
    Write-Result 'final' $final.Status $script:TripId $script:FinalState
    $active = Invoke-Api -Method GET -Path '/rides/active' -Token $script:RiderToken
    Assert-Status $active @(404) 'GET /rides/active (final)'
    Write-Result 'cleanup-final' $active.Status '-' 'NONE'

    Write-Host ""
    Write-Host "E2E PASS: tripId=$($script:TripId) finalState=$($script:FinalState)" -ForegroundColor Green
}

try {
    if ($DryRun) {
        Invoke-DryRun
    }
    else {
        Invoke-Live
    }
}
catch {
    $message = Protect-Text $_.Exception.Message
    Write-Host ""
    Write-Host "ERROR: $message" -ForegroundColor Red
    $script:ExitCode = 1
}
finally {
    if (-not $DryRun -and $script:ExitCode -ne 0) {
        Invoke-CleanupAfterFailure
    }
}

exit $script:ExitCode
