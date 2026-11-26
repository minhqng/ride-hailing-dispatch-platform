# TỚI v2 demo data - idempotent Driver seed for the local integration stack.
#
# Seeds ONLY the demo Driver row in driver_db so the existing bootstrap can
# recover a Driver session and go online. It never mints tokens and never prints
# secrets. The current Driver schema has no approval/vehicle/plate columns
# (verified in DriverDbContext and driver_db), so only the columns below are
# written; car/plate/profile stay in the app's local demo fixture.
#
# What it does:
# - fails closed if driver-demo is RESERVED or ON_TRIP (run reset-demo first);
# - inserts driver-demo as AVAILABLE, version 0, session_epoch 0 when absent;
# - repairs an OFFLINE/AVAILABLE row to AVAILABLE and clears any reservation
#   identity, bumping version only when something actually changes;
# - leaves an existing session epoch/session id intact so the bootstrap can
#   reuse or recover it.
#
# Usage:
#   pwsh -NoProfile -File scripts/demo/seed-demo.ps1
#   pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -WhatIf
#   pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -DriverId driver-demo -RiderSubject rider-demo
#   pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -ProjectName ride-hailing-mobile-integration -WslDistro CodexDocker
#   pwsh -NoProfile -File scripts/demo/seed-demo.ps1 -PostgresContainer <container-id>
#
# -WhatIf prints the SQL only; it does not contact Docker or PostgreSQL.
# Requires Docker (preferably through WSL, like the bootstrap) and psql in the
# project postgres container. LOCAL DEMO ONLY.
#
[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'Low')]
param(
    [string]$DriverId = 'driver-demo',
    [string]$RiderSubject = 'rider-demo',
    [string]$ProjectName = 'ride-hailing-mobile-integration',
    [string]$WslDistro = 'CodexDocker',
    [string]$PostgresContainer = ''
)

$ErrorActionPreference = 'Stop'

$script:UseWsl = $false
$script:Wsl = $null
$script:Docker = $null
$script:PostgresId = ''
$script:TempDir = $null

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

function Get-DriverColumns {
    param([Parameter(Mandatory = $true)][string]$Database)
    $sql = @"
SELECT column_name
FROM information_schema.columns
WHERE table_schema = 'public' AND table_name = 'drivers'
ORDER BY ordinal_position;
"@
    $text = Invoke-PsqlFile -Database $Database -Sql $sql -Label 'inspect drivers schema'
    $columns = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($line in ($text -split "`r?`n")) {
        $value = $line.Trim()
        if ($value -ne '') { $null = $columns.Add($value) }
    }
    return $columns
}

function Get-SeedSql {
    param([string]$Database, [string]$DriverId)
    $driver = ConvertTo-SqlLiteral $DriverId
    $template = @'
-- database: __DATABASE__
BEGIN;
SET LOCAL lock_timeout = '5s';

DO $$
DECLARE current_status text;
BEGIN
    SELECT status INTO current_status FROM drivers WHERE driver_id = __DRIVER__ FOR UPDATE;
    IF current_status IN ('RESERVED', 'ON_TRIP') THEN
        RAISE EXCEPTION 'driver % is %; run reset-demo.ps1 before seeding', __DRIVER__, current_status;
    END IF;
END
$$;

-- The drivers table has no approval/vehicle/plate columns; nothing else to set.
INSERT INTO drivers (
    driver_id, status, version, reservation_id, reserved_trip_id,
    created_at, updated_at, session_epoch
)
VALUES (__DRIVER__, 'AVAILABLE', 0, NULL, NULL, now(), now(), 0)
ON CONFLICT (driver_id) DO UPDATE
SET status = 'AVAILABLE',
    reservation_id = NULL,
    reserved_trip_id = NULL,
    version = drivers.version + CASE
        WHEN drivers.status <> 'AVAILABLE'
          OR drivers.reservation_id IS NOT NULL
          OR drivers.reserved_trip_id IS NOT NULL
        THEN 1 ELSE 0 END,
    updated_at = CASE
        WHEN drivers.status <> 'AVAILABLE'
          OR drivers.reservation_id IS NOT NULL
          OR drivers.reserved_trip_id IS NOT NULL
        THEN now() ELSE drivers.updated_at END;

SELECT driver_id, status, version, session_epoch
FROM drivers
WHERE driver_id = __DRIVER__;
COMMIT;
'@
    return $template.Replace('__DATABASE__', $Database).Replace('__DRIVER__', $driver)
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
    $driverDb = Get-DbName -Map $dotEnv -Key 'POSTGRES_DB_DRIVER' -DefaultValue 'driver_db'
    $sql = Get-SeedSql -Database $driverDb -DriverId $DriverId

    if ($WhatIfPreference) {
        Write-Output $sql
        return
    }

    if (-not $PSCmdlet.ShouldProcess("driver '$DriverId' in $driverDb", 'Seed demo driver')) {
        return
    }

    $script:TempDir = Join-Path ([IO.Path]::GetTempPath()) ('toi-seed-demo-' + [guid]::NewGuid().ToString('N'))
    $null = New-Item -ItemType Directory -Path $script:TempDir -Force

    Resolve-DockerRunner
    Resolve-PostgresContainer

    $columns = Get-DriverColumns -Database $driverDb
    $requiredColumns = @(
        'driver_id', 'status', 'version', 'reservation_id', 'reserved_trip_id',
        'created_at', 'updated_at', 'session_epoch'
    )
    $missing = @($requiredColumns | Where-Object { -not $columns.Contains($_) })
    if ($missing.Count -gt 0) {
        throw "Schema mismatch in ${driverDb}: drivers is missing $($missing -join ', '). Refusing to seed."
    }
    $profileColumns = @($columns | Where-Object { $_ -match '(?i)approv|vehicle|plate|licen' })
    if ($profileColumns.Count -gt 0) {
        throw "The drivers schema now has approval/vehicle columns ($($profileColumns -join ', ')). seed-demo.ps1 only knows the current minimal schema; refusing to guess required values."
    }

    $result = Invoke-PsqlFile -Database $driverDb -Sql $sql -Label 'seed demo driver'
    $rowLine = @($result -split "`r?`n" | Where-Object { $_ -match "^$([regex]::Escape($DriverId))\|" }) | Select-Object -First 1
    if (-not $rowLine) {
        throw "Seed completed but driver '$DriverId' was not returned by the verification SELECT."
    }
    $parts = @($rowLine -split '\|')
    if ($parts.Count -lt 4 -or $parts[1] -ne 'AVAILABLE') {
        throw "Driver '$DriverId' is not AVAILABLE after seeding (row: '$rowLine')."
    }

    Write-Host "OK  Seeded driver '$DriverId' in ${driverDb}: status=$($parts[1]), version=$($parts[2]), session_epoch=$($parts[3])" -ForegroundColor Green
    Write-Host "Note: the Driver schema has no approval/vehicle/plate columns; only driver/status/version/session fields exist."
    Write-Host "Rider '$RiderSubject' needs no row in this schema (tokens carry the subject). Run the bootstrap next."
} catch {
    Write-Host "ERROR: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
} finally {
    if ($script:TempDir -and (Test-Path -LiteralPath $script:TempDir)) {
        Remove-Item -LiteralPath $script:TempDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
