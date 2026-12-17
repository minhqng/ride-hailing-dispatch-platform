# Seeds an optional Rider-visible Driver profile into driver_db.
#
# This updates only the columns explicitly supplied. It never invents demo
# values and never prints credentials. LOCAL DEMO ONLY.
#
# Usage:
#   pwsh -NoProfile -File scripts/demo/seed-driver-profile.ps1 -DriverId driver-demo `
#       -DisplayName "Minh" -VehicleModel "Toyota Vios" -VehicleColor "White" `
#       -VehiclePlate "51A-12345"
#
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$DriverId,
    [string]$DisplayName = '',
    [string]$VehicleModel = '',
    [string]$VehicleColor = '',
    [string]$VehiclePlate = '',
    [string]$PostgresContainer = '',
    # Demo stack convention: the Docker CLI lives in a WSL distro. Pass '' to
    # use a native docker CLI instead.
    [string]$WslDistro = 'Ubuntu-24.04'
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($DriverId)) {
    Write-Error 'DriverId must not be empty.'
    exit 1
}

$fields = [ordered]@{}
if (-not [string]::IsNullOrWhiteSpace($DisplayName)) { $fields['display_name'] = $DisplayName }
if (-not [string]::IsNullOrWhiteSpace($VehicleModel)) { $fields['vehicle_model'] = $VehicleModel }
if (-not [string]::IsNullOrWhiteSpace($VehicleColor)) { $fields['vehicle_color'] = $VehicleColor }
if (-not [string]::IsNullOrWhiteSpace($VehiclePlate)) { $fields['vehicle_plate'] = $VehiclePlate }

if ($fields.Count -eq 0) {
    Write-Error 'Provide at least one of -DisplayName, -VehicleModel, -VehicleColor or -VehiclePlate.'
    exit 1
}

function ConvertTo-SqlLiteral {
    param([Parameter(Mandatory = $true)][string]$Value)
    return "'" + $Value.Replace("'", "''") + "'"
}

$container = $PostgresContainer
if ([string]::IsNullOrWhiteSpace($container)) {
    $containerArgs = @(
        'ps', '--filter', 'label=com.docker.compose.service=postgres', '--format', '{{.ID}}')
    if ([string]::IsNullOrWhiteSpace($WslDistro)) {
        $container = (& docker @containerArgs | Select-Object -First 1)
    } else {
        $container = (& wsl -d $WslDistro -u root -- docker @containerArgs | Select-Object -First 1)
    }
}
if ([string]::IsNullOrWhiteSpace($container)) {
    Write-Error 'No postgres container found. Start the local stack or pass -PostgresContainer.'
    exit 1
}

$assignments = ($fields.GetEnumerator() |
    ForEach-Object { "$($_.Key) = $(ConvertTo-SqlLiteral $_.Value)" }) -join ', '

$sql = @"
UPDATE drivers
   SET $assignments
 WHERE driver_id = $(ConvertTo-SqlLiteral $DriverId)
RETURNING driver_id;
"@

$psqlArgs = @(
    'exec', '-i', $container, 'psql', '-U', 'postgres', '-d', 'driver_db',
    '-v', 'ON_ERROR_STOP=1', '-q', '-A', '-t')
if ([string]::IsNullOrWhiteSpace($WslDistro)) {
    $output = $sql | & docker @psqlArgs 2>&1
} else {
    $output = $sql | & wsl -d $WslDistro -u root -- docker @psqlArgs 2>&1
}
if ($LASTEXITCODE -ne 0) {
    Write-Error "Profile update failed: $output"
    exit 1
}

if ([string]::IsNullOrWhiteSpace(($output | Out-String).Trim())) {
    Write-Error "Driver '$DriverId' was not found; profile unchanged."
    exit 1
}

Write-Output "Updated profile for driver '$DriverId'."
