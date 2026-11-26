# TỚI v2 demo data - scoped reset for the local integration stack.
#
# Resets ONLY the demo subjects rider-demo and driver-demo. It never touches
# other riders/drivers and never changes schema. Scope:
# - trip_db: deletes non-terminal (active) trips where rider-demo is the rider
#   or driver-demo is the assigned driver, plus their offers/operations/sagas/
#   receipts/challenges/outbox/cleanup/idempotency rows; keeps COMPLETED,
#   CANCELLED and MATCH_FAILED trip rows; clears demo ratings and message
#   receipts for demo subjects/trips.
# - matching_db: deletes matching rounds/attempts/inputs/stages/receipts/outbox/
#   cancellations for the deleted active trips.
# - driver_db: deletes driver-demo reservation history, decisions, runtime
#   operations, outbox and session recoveries; resets the driver row to OFFLINE,
#   clears reservation/lifecycle/location state, sets session_epoch=0 and bumps
#   version. The bootstrap/seed can then create a fresh session.
#
# -WhatIf prints the scoped SQL and contacts nothing.
# A real run requires -Confirm (prompts) or -Force (no prompt).
#
# Usage:
#   pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -WhatIf
#   pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -Confirm
#   pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -Force
#   pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -DriverId driver-demo -RiderSubject rider-demo -Confirm
#   pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -ProjectName ride-hailing-mobile-integration -WslDistro CodexDocker -Force
#   pwsh -NoProfile -File scripts/demo/reset-demo.ps1 -PostgresContainer <container-id> -Confirm
#
# Requires Docker (preferably through WSL, like the bootstrap) and psql in the
# project postgres container. LOCAL DEMO ONLY.
#
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param(
    [string]$DriverId = 'driver-demo',
    [string]$RiderSubject = 'rider-demo',
    [string]$ProjectName = 'ride-hailing-mobile-integration',
    [string]$WslDistro = 'CodexDocker',
    [string]$PostgresContainer = '',
    [switch]$Force
)

$ErrorActionPreference = 'Stop'

$script:UseWsl = $false
$script:Wsl = $null
$script:Docker = $null
$script:PostgresId = ''
$script:TempDir = $null
$script:HasRatings = $false

function ConvertTo-SqlLiteral {
    param([Parameter(Mandatory = $true)][string]$Value)
    return "'" + $Value.Replace("'", "''") + "'"
}

function ConvertTo-WslPath {
    param([Parameter(Mandatory = $true)][string]$WindowsPath)
    $full = [IO.Path]::GetFullPath($WindowsPath)
    $normalized = $full -replace '\\', '/'
    if ($normalized -match '^([A-Za-z]):/(.*)$') {
        $wslPath = "/mnt/$($matches[1].ToLowerInvariant())/$($matches[2])"
        if ($wslPath.Contains("'")) {
            throw "Path contains a single quote and cannot be passed safely to WSL: $wslPath"
        }
        return $wslPath
    }
    throw "Cannot convert '$WindowsPath' to a WSL path (expected a drive-letter path)."
}

function Read-DotEnv {
    param([Parameter(Mandatory = $true)][string]$Path)
    $map = @{}
    if (-not (Test-Path -LiteralPath $Path)) { return $map }
    foreach ($line in Get-Content -LiteralPath $Path) {
        $trimmed = $line.Trim()
        if ($trimmed -eq '' -or $trimmed.StartsWith('#')) { continue }
        $index = $trimmed.IndexOf('=')
        if ($index -lt 1) { continue }
        $key = $trimmed.Substring(0, $index).Trim()
        $value = $trimmed.Substring($index + 1).Trim()
        if ($value.Length -ge 2 -and (
                ($value.StartsWith('"') -and $value.EndsWith('"')) -or
                ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        } else {
            $value = ($value -replace '\s+#.*$', '').Trim()
        }
        $map[$key] = $value
    }
    return $map
}

function Get-DbName {
    param($Map, [string]$Key, [string]$DefaultValue)
    $value = $DefaultValue
    if ($Map.ContainsKey($Key) -and -not [string]::IsNullOrWhiteSpace([string]$Map[$Key])) {
        $value = [string]$Map[$Key]
    }
    if ($value -notmatch '^[A-Za-z0-9_]+$') {
        throw "Database name '$value' for $Key is not a simple PostgreSQL identifier."
    }
    return $value
}

function Resolve-DockerRunner {
    $wslCommand = Get-Command wsl.exe -ErrorAction SilentlyContinue
    if (-not $wslCommand) { $wslCommand = Get-Command wsl -ErrorAction SilentlyContinue }
    if ($wslCommand -and -not [string]::IsNullOrWhiteSpace($WslDistro)) {
        $null = & $wslCommand.Source -d $WslDistro -u root -- docker info --format '{{.ServerVersion}}' 2>&1
        if ($LASTEXITCODE -eq 0) {
            $script:UseWsl = $true
            $script:Wsl = $wslCommand.Source
            return
        }
    }

    $dockerCommand = Get-Command docker.exe -ErrorAction SilentlyContinue
    if (-not $dockerCommand) { $dockerCommand = Get-Command docker -ErrorAction SilentlyContinue }
    if (-not $dockerCommand) {
        throw "docker was not found. Install Docker and point it at the project daemon, or use -WslDistro $WslDistro."
    }
    $null = & $dockerCommand.Source info --format '{{.ServerVersion}}' 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "The Docker daemon is not reachable. Start it and retry, or use -WslDistro $WslDistro."
    }
    $script:UseWsl = $false
    $script:Docker = $dockerCommand.Source
}

function Invoke-Docker {
    param(
        [Parameter(Mandatory = $true)][string[]]$ArgumentList,
        [Parameter(Mandatory = $true)][string]$Label,
        [switch]$AllowFailure
    )
    if ($script:UseWsl) {
        $raw = & $script:Wsl -d $WslDistro -u root -- docker @ArgumentList 2>&1
    } else {
        $raw = & $script:Docker @ArgumentList 2>&1
    }
    $code = $LASTEXITCODE
    $text = (@($raw) | ForEach-Object { "$_" }) -join "`n"
    if ($code -ne 0 -and -not $AllowFailure) {
        throw "$Label failed (exit $code).`n$text"
    }
    return [pscustomobject]@{ ExitCode = $code; Output = $text }
}

function Resolve-PostgresContainer {
    if (-not [string]::IsNullOrWhiteSpace($PostgresContainer)) {
        $result = Invoke-Docker -ArgumentList @('inspect', '--format', '{{.Id}}', $PostgresContainer) -Label "docker inspect $PostgresContainer"
        $id = $result.Output.Trim()
        if ($id -notmatch '^[0-9a-fA-F]{12,64}$') {
            throw "docker inspect did not return a container id for '$PostgresContainer'."
        }
        $script:PostgresId = $id
    } else {
        $result = Invoke-Docker -ArgumentList @(
            'ps', '-q',
            '--filter', "label=com.docker.compose.project=$ProjectName",
            '--filter', 'label=com.docker.compose.service=postgres'
        ) -Label 'docker ps postgres'
        $ids = @($result.Output -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
        if ($ids.Count -ne 1) {
            throw "Expected exactly one postgres container for compose project '$ProjectName', found $($ids.Count). Start the stack or pass -PostgresContainer."
        }
        $script:PostgresId = $ids[0]
    }

    if (-not $script:UseWsl) {
        $probe = Invoke-Docker -ArgumentList @(
            'exec', $script:PostgresId, 'psql', '-U', 'postgres', '-A', '-t', '-c', 'SELECT 1;'
        ) -Label 'docker exec probe' -AllowFailure
        if ($probe.ExitCode -ne 0 -or $probe.Output.Trim() -ne '1') {
            throw "Host 'docker exec' returned no usable output. Run through WSL (for example -WslDistro $WslDistro) or repair the Docker CLI."
        }
    }
}

function Invoke-PsqlFile {
    param(
        [Parameter(Mandatory = $true)][string]$Database,
        [Parameter(Mandatory = $true)][string]$Sql,
        [Parameter(Mandatory = $true)][string]$Label
    )
    $path = Join-Path $script:TempDir ('psql-' + [guid]::NewGuid().ToString('N') + '.sql')
    [IO.File]::WriteAllText($path, $Sql.TrimEnd() + "`n", [Text.UTF8Encoding]::new($false))
    try {
        if ($script:UseWsl) {
            $wslPath = ConvertTo-WslPath $path
            $bash = "docker exec -i $($script:PostgresId) psql -U postgres -d $Database -v ON_ERROR_STOP=1 -q -A -t -F '|' < '$wslPath'"
            $raw = & $script:Wsl -d $WslDistro -u root -- bash -lc $bash 2>&1
            $code = $LASTEXITCODE
        } else {
            $raw = Get-Content -LiteralPath $path -Raw | & $script:Docker exec -i $script:PostgresId psql -U postgres -d $Database -v ON_ERROR_STOP=1 -q -A -t -F '|' 2>&1
            $code = $LASTEXITCODE
        }
    } finally {
        Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
    }
    $text = (@($raw) | ForEach-Object { "$_" }) -join "`n"
    if ($code -ne 0) {
        throw "$Label failed (exit $code).`n$text"
    }
    return $text
}

function Get-Schema {
    param(
        [Parameter(Mandatory = $true)][string]$Database,
        [Parameter(Mandatory = $true)][string[]]$Tables
    )
    $tableList = ($Tables | ForEach-Object { ConvertTo-SqlLiteral $_ }) -join ', '
    $sql = @"
SELECT table_name || '|' || column_name
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name IN ($tableList)
ORDER BY table_name, ordinal_position;
"@
    $text = Invoke-PsqlFile -Database $Database -Sql $sql -Label "inspect $Database schema"
    $map = @{}
    foreach ($line in ($text -split "`r?`n")) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        $parts = $line.Split('|', 2)
        if ($parts.Count -ne 2) {
            throw "Unexpected schema output in ${Database}: '$line'."
        }
        if (-not $map.ContainsKey($parts[0])) {
            $map[$parts[0]] = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        }
        $null = $map[$parts[0]].Add($parts[1])
    }
    return $map
}

function Assert-Schema {
    param(
        [Parameter(Mandatory = $true)]$Schema,
        [Parameter(Mandatory = $true)][System.Collections.IDictionary]$Required,
        [Parameter(Mandatory = $true)][string]$Database
    )
    $missing = [System.Collections.Generic.List[string]]::new()
    foreach ($table in $Required.Keys) {
        if (-not $Schema.ContainsKey($table)) {
            $missing.Add("$table (table missing)")
            continue
        }
        foreach ($column in $Required[$table]) {
            if (-not $Schema[$table].Contains($column)) {
                $missing.Add("$table.$column")
            }
        }
    }
    if ($missing.Count -gt 0) {
        throw "Schema mismatch in ${Database}: $($missing -join ', '). Refusing to change data; inspect with \d in the postgres container or apply the service migrations."
    }
}

function Get-TripResetSql {
    param(
        [string]$Database,
        [string]$RiderSubject,
        [string]$DriverId,
        [bool]$IncludeRatings
    )
    $rider = ConvertTo-SqlLiteral $RiderSubject
    $driver = ConvertTo-SqlLiteral $DriverId

    $ratingsSql = ''
    if ($IncludeRatings) {
        $ratingsSql = @'
DELETE FROM trip_ratings
WHERE "RiderId" = __RIDER__
   OR "DriverId" = __DRIVER__
   OR "TripId" IN (SELECT trip_id FROM demo_reset_all_trips);

'@
    }

    $template = @'
-- database: __DATABASE__
BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TEMP TABLE demo_reset_all_trips ON COMMIT DROP AS
SELECT trip_id
FROM trips
WHERE rider_id = __RIDER__ OR assigned_driver_id = __DRIVER__;

CREATE TEMP TABLE demo_reset_trips ON COMMIT DROP AS
SELECT trip_id
FROM trips
WHERE (rider_id = __RIDER__ OR assigned_driver_id = __DRIVER__)
  AND state NOT IN ('COMPLETED', 'CANCELLED', 'MATCH_FAILED');

__RATINGS__DELETE FROM trip_message_receipts
WHERE "TripId" IN (SELECT trip_id FROM demo_reset_all_trips);

DELETE FROM trip_pickup_challenges
WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);

DELETE FROM trip_cleanup_intents
WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);

DELETE FROM trip_driver_operations
WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);

DELETE FROM trip_sagas
WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);

DELETE FROM trip_replacement_admissions
WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);

DELETE FROM trip_outbox
WHERE "AggregateId" IN (SELECT trip_id FROM demo_reset_trips);

DELETE FROM ride_create_keys
WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);

DELETE FROM trips
WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM trips
        WHERE (rider_id = __RIDER__ OR assigned_driver_id = __DRIVER__)
          AND state NOT IN ('COMPLETED', 'CANCELLED', 'MATCH_FAILED')
    ) THEN
        RAISE EXCEPTION 'active demo trips still present after reset; retry while the demo is idle';
    END IF;
END
$$;

SELECT 'demo_trips_remaining', count(*)
FROM trips
WHERE rider_id = __RIDER__ OR assigned_driver_id = __DRIVER__;
COMMIT;
'@
    return $template.Replace('__DATABASE__', $Database).
        Replace('__RATINGS__', $ratingsSql).
        Replace('__RIDER__', $rider).
        Replace('__DRIVER__', $driver)
}

function Get-MatchingResetSql {
    param(
        [string]$Database,
        [string[]]$TripIds
    )
    $values = ($TripIds | ForEach-Object { "('" + $_.Replace("'", "''") + "')" }) -join ",`n    "
    $template = @'
-- database: __DATABASE__
BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TEMP TABLE demo_reset_trips (trip_id uuid PRIMARY KEY) ON COMMIT DROP;
INSERT INTO demo_reset_trips (trip_id) VALUES
    __TRIP_IDS__;

DELETE FROM matching_cancellations WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM matching_outbox WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM matching_receipts WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM matching_stages WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM matching_attempts WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM matching_inputs WHERE "TripId" IN (SELECT trip_id FROM demo_reset_trips);
DELETE FROM matching_rounds WHERE trip_id IN (SELECT trip_id FROM demo_reset_trips);
COMMIT;
'@
    return $template.Replace('__DATABASE__', $Database).Replace('__TRIP_IDS__', $values)
}

function Get-DriverResetSql {
    param([string]$Database, [string]$DriverId)
    $driver = ConvertTo-SqlLiteral $DriverId
    $template = @'
-- database: __DATABASE__
BEGIN;
SET LOCAL lock_timeout = '5s';

DELETE FROM driver_outbox WHERE "DriverId" = __DRIVER__;
DELETE FROM driver_runtime_operations WHERE "DriverId" = __DRIVER__;
DELETE FROM driver_reservation_decisions WHERE driver_id = __DRIVER__;
DELETE FROM driver_session_recoveries WHERE driver_id = __DRIVER__;
DELETE FROM driver_reservation_history WHERE driver_id = __DRIVER__;

UPDATE drivers
SET status = 'OFFLINE',
    reservation_id = NULL,
    reserved_trip_id = NULL,
    lifecycle_session_id = NULL,
    lifecycle_sequence_no = NULL,
    lifecycle_message_id = NULL,
    lifecycle_captured_at = NULL,
    lifecycle_command = NULL,
    session_epoch = 0,
    location_sequence_no = NULL,
    location_message_id = NULL,
    location_captured_at = NULL,
    location_lat = NULL,
    location_lon = NULL,
    location_accuracy_meters = NULL,
    version = version + 1,
    updated_at = now()
WHERE driver_id = __DRIVER__;

SELECT driver_id, status, version, session_epoch
FROM drivers
WHERE driver_id = __DRIVER__;
COMMIT;
'@
    return $template.Replace('__DATABASE__', $Database).Replace('__DRIVER__', $driver)
}

function Get-ActiveDemoTripIds {
    param([string]$Database, [string]$RiderSubject, [string]$DriverId)
    $rider = ConvertTo-SqlLiteral $RiderSubject
    $driver = ConvertTo-SqlLiteral $DriverId
    $sql = @"
SELECT trip_id
FROM trips
WHERE (rider_id = $rider OR assigned_driver_id = $driver)
  AND state NOT IN ('COMPLETED', 'CANCELLED', 'MATCH_FAILED')
ORDER BY trip_id;
"@
    $text = Invoke-PsqlFile -Database $Database -Sql $sql -Label 'read active demo trips'
    $ids = @()
    foreach ($line in ($text -split "`r?`n")) {
        $value = $line.Trim()
        if ($value -eq '') { continue }
        if ($value -notmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$') {
            throw "Unexpected trip id from ${Database}: '$value' (refusing to build reset SQL)."
        }
        $ids += $value
    }
    return $ids
}

try {
    if ($DriverId -notmatch '^[A-Za-z0-9_-]{1,64}$') {
        throw "DriverId '$DriverId' must contain only letters, digits, '_' or '-' (max 64)."
    }
    if ($RiderSubject -notmatch '^[A-Za-z0-9._@-]{1,128}$') {
        throw "RiderSubject '$RiderSubject' contains unsupported characters (allowed: letters, digits, '.', '_', '@', '-'; max 128)."
    }
    if ($ProjectName -notmatch '^[a-z0-9_-]+$') {
        throw "ProjectName '$ProjectName' is not a simple Compose project name."
    }

    $repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
    $dotEnv = Read-DotEnv -Path (Join-Path $repoRoot '.env')
    $tripDb = Get-DbName -Map $dotEnv -Key 'POSTGRES_DB_TRIP' -DefaultValue 'trip_db'
    $driverDb = Get-DbName -Map $dotEnv -Key 'POSTGRES_DB_DRIVER' -DefaultValue 'driver_db'
    $matchingDb = Get-DbName -Map $dotEnv -Key 'POSTGRES_DB_MATCHING' -DefaultValue 'matching_db'

    $tripRequired = [ordered]@{
        'trips'                        = @('trip_id', 'rider_id', 'assigned_driver_id', 'state')
        'ride_create_keys'             = @('rider_id', 'trip_id')
        'trip_message_receipts'        = @('TripId')
        'trip_pickup_challenges'       = @('trip_id')
        'trip_cleanup_intents'         = @('TripId')
        'trip_driver_operations'       = @('TripId')
        'trip_sagas'                   = @('TripId')
        'trip_replacement_admissions'  = @('TripId')
        'trip_outbox'                  = @('AggregateId')
    }
    $driverRequired = [ordered]@{
        'drivers'                        = @(
            'driver_id', 'status', 'version', 'reservation_id', 'reserved_trip_id',
            'lifecycle_session_id', 'lifecycle_sequence_no', 'lifecycle_message_id',
            'lifecycle_captured_at', 'lifecycle_command', 'session_epoch',
            'location_sequence_no', 'location_message_id', 'location_captured_at',
            'location_lat', 'location_lon', 'location_accuracy_meters', 'updated_at'
        )
        'driver_reservation_history'     = @('reservation_id', 'driver_id')
        'driver_reservation_decisions'   = @('driver_id')
        'driver_session_recoveries'      = @('driver_id')
        'driver_outbox'                  = @('DriverId')
        'driver_runtime_operations'      = @('DriverId')
    }
    $matchingRequired = [ordered]@{
        'matching_rounds'        = @('trip_id')
        'matching_attempts'      = @('trip_id')
        'matching_inputs'        = @('TripId')
        'matching_receipts'      = @('TripId')
        'matching_stages'        = @('TripId')
        'matching_cancellations' = @('trip_id')
        'matching_outbox'        = @('TripId')
    }

    if ($WhatIfPreference) {
        $tripSql = Get-TripResetSql -Database $tripDb -RiderSubject $RiderSubject -DriverId $DriverId -IncludeRatings $true
        $matchingSql = Get-MatchingResetSql -Database $matchingDb -TripIds @('00000000-0000-0000-0000-000000000000')
        $driverSql = Get-DriverResetSql -Database $driverDb -DriverId $DriverId
        Write-Output '-- reset-demo.ps1 -WhatIf: no SQL executed, no Docker or PostgreSQL contact.'
        Write-Output '-- Execution order: matching_db -> trip_db -> driver_db.'
        Write-Output '-- The matching_db id below is a placeholder; real active trip ids are resolved from trip_db at execution time.'
        Write-Output '-- trip_ratings is cleared only when the table exists; older schemas have no ratings table.'
        Write-Output ''
        Write-Output $tripSql
        Write-Output ''
        Write-Output $matchingSql
        Write-Output ''
        Write-Output $driverSql
        return
    }

    if (-not $Force) {
        $hasConfirm = $PSBoundParameters.ContainsKey('Confirm') -and [bool]$PSBoundParameters['Confirm']
        if (-not $hasConfirm) {
            throw "Refusing to reset without -Confirm or -Force. Use -WhatIf to preview the scoped SQL."
        }
        if (-not $PSCmdlet.ShouldProcess("rider '$RiderSubject' and driver '$DriverId' in '$ProjectName'", 'Reset demo data')) {
            return
        }
    }

    $script:TempDir = Join-Path ([IO.Path]::GetTempPath()) ('toi-reset-demo-' + [guid]::NewGuid().ToString('N'))
    $null = New-Item -ItemType Directory -Path $script:TempDir -Force

    Resolve-DockerRunner
    Resolve-PostgresContainer

    $tripSchema = Get-Schema -Database $tripDb -Tables @(
        'trips', 'ride_create_keys', 'trip_message_receipts', 'trip_pickup_challenges',
        'trip_cleanup_intents', 'trip_driver_operations', 'trip_sagas',
        'trip_replacement_admissions', 'trip_outbox', 'trip_ratings'
    )
    Assert-Schema -Schema $tripSchema -Required $tripRequired -Database $tripDb
    $script:HasRatings = $tripSchema.ContainsKey('trip_ratings')
    if ($script:HasRatings) {
        Assert-Schema -Schema $tripSchema -Required ([ordered]@{
                'trip_ratings' = @('TripId', 'RiderId', 'DriverId')
            }) -Database $tripDb
    } else {
        Write-Warning "trip_ratings is absent in $tripDb; no ratings can exist, so no rating rows will be cleared."
    }

    $driverSchema = Get-Schema -Database $driverDb -Tables @(
        'drivers', 'driver_reservation_history', 'driver_reservation_decisions',
        'driver_session_recoveries', 'driver_outbox', 'driver_runtime_operations'
    )
    Assert-Schema -Schema $driverSchema -Required $driverRequired -Database $driverDb

    $activeTripIds = @(Get-ActiveDemoTripIds -Database $tripDb -RiderSubject $RiderSubject -DriverId $DriverId)
    if ($activeTripIds.Count -gt 0) {
        $matchingSchema = Get-Schema -Database $matchingDb -Tables @(
            'matching_rounds', 'matching_attempts', 'matching_inputs', 'matching_receipts',
            'matching_stages', 'matching_cancellations', 'matching_outbox'
        )
        Assert-Schema -Schema $matchingSchema -Required $matchingRequired -Database $matchingDb

        $matchingSql = Get-MatchingResetSql -Database $matchingDb -TripIds $activeTripIds
        $null = Invoke-PsqlFile -Database $matchingDb -Sql $matchingSql -Label 'reset matching demo trips'
        Write-Host "OK  Cleared matching data for $($activeTripIds.Count) active demo trip(s)" -ForegroundColor Green
    } else {
        Write-Host 'OK  No active demo trips; matching_db left untouched'
    }

    $tripSql = Get-TripResetSql -Database $tripDb -RiderSubject $RiderSubject -DriverId $DriverId -IncludeRatings $script:HasRatings
    $tripResult = Invoke-PsqlFile -Database $tripDb -Sql $tripSql -Label 'reset trip demo data'
    $remainingLine = @($tripResult -split "`r?`n" | Where-Object { $_ -match '^demo_trips_remaining\|' }) | Select-Object -First 1
    $remaining = if ($remainingLine) { ($remainingLine -split '\|')[1] } else { 'unknown' }
    Write-Host "OK  Trip reset committed (terminal demo trips kept: $remaining)" -ForegroundColor Green

    $driverSql = Get-DriverResetSql -Database $driverDb -DriverId $DriverId
    $driverResult = Invoke-PsqlFile -Database $driverDb -Sql $driverSql -Label 'reset demo driver'
    $driverLine = @($driverResult -split "`r?`n" | Where-Object { $_ -match "^$([regex]::Escape($DriverId))\|" }) | Select-Object -First 1
    if (-not $driverLine) {
        Write-Warning "Driver '$DriverId' was not present in $driverDb; nothing to reset. seed-demo.ps1 will create it."
    } else {
        $parts = @($driverLine -split '\|')
        if ($parts.Count -lt 4 -or $parts[1] -ne 'OFFLINE' -or [long]$parts[3] -ne 0) {
            throw "Driver '$DriverId' was not reset to OFFLINE with session_epoch 0 (row: '$driverLine')."
        }
        Write-Host "OK  Driver '$DriverId' reset to OFFLINE, version $($parts[2]), session_epoch 0" -ForegroundColor Green
    }

    Write-Host "Reset complete. Schema preserved; only demo subjects and their active trips were touched."
} catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
} finally {
    if ($script:TempDir -and (Test-Path -LiteralPath $script:TempDir)) {
        Remove-Item -LiteralPath $script:TempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
