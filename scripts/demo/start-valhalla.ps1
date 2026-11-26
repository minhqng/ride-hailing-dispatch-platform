# TỚI demo Valhalla runtime - one-command start/status/stop for Windows.
#
# Reuses the local `toi-valhalla` container and its existing tile directory. It
# never rebuilds tiles and never deletes containers, images or volumes. If the
# container does not exist it reproduces the documented `docker run` against
# /opt/valhalla inside the CodexDocker WSL distro.
#
# LOCAL DEMO ONLY. Production must go through the authenticated Gateway; do not
# publish Valhalla directly.
#
# Examples:
#   pwsh -NoProfile -File scripts/demo/start-valhalla.ps1
#   pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status
#   pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Stop

[CmdletBinding()]
param(
    [switch]$Status,
    [switch]$Stop,
    [string]$WslDistro = 'CodexDocker',
    [string]$ContainerName = 'toi-valhalla',
    [string]$Image = 'ghcr.io/valhalla/valhalla-scripted:latest',
    [string]$DataPath = '/opt/valhalla',
    [ValidateRange(1, 65535)]
    [int]$Port = 8002,
    [string]$Network = 'ride-hailing-mobile-integration_default',
    [string]$NetworkAlias = 'valhalla',
    [ValidateRange(5, 300)]
    [int]$StartupTimeoutSeconds = 90
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$script:WslDistro = $WslDistro
$script:ContainerName = $ContainerName
$script:Image = $Image
$script:DataPath = $DataPath
$script:Port = $Port
$script:Network = $Network
$script:NetworkAlias = $NetworkAlias
$script:StartupTimeoutSeconds = $StartupTimeoutSeconds
$script:BaseUrl = "http://127.0.0.1:$Port"
$script:DockerContext = $null

function Write-Step {
    param([string]$Message)
    Write-Host "==> $Message" -ForegroundColor Cyan
}

function Write-Ok {
    param([string]$Message)
    Write-Host "OK  $Message" -ForegroundColor Green
}

function Write-Warn {
    param([string]$Message)
    Write-Host "WARN $Message" -ForegroundColor Yellow
}

function Write-Fail {
    param([string]$Message)
    Write-Host "FAIL $Message" -ForegroundColor Red
}

function Invoke-Docker {
    param(
        [Parameter(Mandatory = $true)][string[]]$DockerArgs,
        [switch]$AllowFailure
    )
    $prefix = @()
    if ($script:DockerContext) { $prefix = @('--context', $script:DockerContext) }
    $output = & docker @prefix @DockerArgs 2>&1
    $code = $LASTEXITCODE
    $text = (@($output) | ForEach-Object { "$_" }) -join "`n"
    if ($code -ne 0 -and -not $AllowFailure) {
        throw "docker $($DockerArgs -join ' ') failed (exit $code).`n$text"
    }
    return [pscustomobject]@{ ExitCode = $code; Output = $text }
}

function Resolve-DockerRuntime {
    Write-Step "WSL distro $script:WslDistro and Docker daemon"

    $wslOutput = & wsl -d $script:WslDistro -- sh -lc 'true' 2>&1
    if ($LASTEXITCODE -ne 0) {
        $text = (@($wslOutput) | ForEach-Object { "$_" }) -join "`n"
        throw "WSL distro '$script:WslDistro' is not available (exit $LASTEXITCODE).`n$text"
    }

    $contexts = @(& docker context ls --format '{{.Name}}' 2>$null)
    if ($LASTEXITCODE -ne 0) {
        throw "docker context ls failed (exit $LASTEXITCODE). Is Docker CLI on PATH?"
    }

    $expected = "wsl-$($script:WslDistro.ToLowerInvariant())"
    $match = $contexts | Where-Object { $_ -eq $expected } | Select-Object -First 1
    if (-not $match) {
        $match = $contexts | Where-Object { $_.ToLowerInvariant() -eq $script:WslDistro.ToLowerInvariant() } |
            Select-Object -First 1
    }
    if (-not $match) {
        throw "Docker context for WSL distro '$script:WslDistro' was not found (expected '$expected')." +
            " Available contexts: $($contexts -join ', ')"
    }
    $script:DockerContext = $match

    $deadline = (Get-Date).AddSeconds(45)
    do {
        $ready = Invoke-Docker -DockerArgs @('info', '--format', '{{.ServerVersion}}') -AllowFailure
        if ($ready.ExitCode -eq 0) {
            Write-Ok "docker context $script:DockerContext (server $($ready.Output.Trim()))"
            return
        }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)

    throw "Docker daemon in WSL '$script:WslDistro' is not reachable via context '$script:DockerContext'.`n$($ready.Output)"
}

function Get-ContainerInspect {
    $result = Invoke-Docker -DockerArgs @('inspect', $script:ContainerName) -AllowFailure
    if ($result.ExitCode -ne 0) { return $null }
    return (@($result.Output) -join "`n" | ConvertFrom-Json)[0]
}

function Get-ContainerState {
    $inspect = Get-ContainerInspect
    if (-not $inspect) { return 'missing' }
    return [string]$inspect.State.Status
}

function Get-DataMount {
    param($Inspect)
    return @($Inspect.Mounts) | Where-Object { $_.Destination -eq '/data' } | Select-Object -First 1
}

function Test-WslPath {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [ValidateSet('File', 'Directory')][string]$Kind = 'File'
    )
    if ($Path -notmatch '^/[A-Za-z0-9._/-]+$') {
        throw "Unsupported WSL path (use an absolute path without spaces/quotes): $Path"
    }
    $flag = if ($Kind -eq 'File') { '-f' } else { '-d' }
    & wsl -d $script:WslDistro -- sh -c "test $flag '$Path'" 2>$null
    return ($LASTEXITCODE -eq 0)
}

function Test-ValhallaData {
    param([Parameter(Mandatory = $true)][string]$Root)

    $config = "$Root/config/valhalla.json"
    if (-not (Test-WslPath -Path $config -Kind File)) {
        Write-Fail "missing Valhalla config in WSL: $config"
        return $false
    }

    $tiles = "$Root/tiles"
    if (-not (Test-WslPath -Path $tiles -Kind Directory)) {
        Write-Fail "missing Valhalla tiles directory in WSL: $tiles"
        return $false
    }

    $listing = & wsl -d $script:WslDistro -e ls -A $tiles 2>&1
    if ($LASTEXITCODE -ne 0 -or @($listing).Count -eq 0) {
        Write-Fail "Valhalla tiles directory is empty: $tiles"
        return $false
    }
    return $true
}

function Test-ImagePresent {
    param([string]$ImageName)
    $result = Invoke-Docker -DockerArgs @('image', 'inspect', $ImageName) -AllowFailure
    return ($result.ExitCode -eq 0)
}

function New-ValhallaContainer {
    param([string]$Root)

    if (-not (Test-ValhallaData -Root $Root)) {
        throw "Valhalla data under $Root is incomplete. Build tiles once per infra/routing/valhalla/README.md; this script never rebuilds them."
    }

    if (-not (Test-ImagePresent -ImageName $script:Image)) {
        Write-Step "Image $script:Image is missing; pulling it (tiles are not rebuilt)"
        Invoke-Docker -DockerArgs @('pull', $script:Image) | Out-Null
    }

    Write-Step "Creating container $script:ContainerName from $script:Image"
    $result = Invoke-Docker -DockerArgs @(
        'run', '-d',
        '--name', $script:ContainerName,
        '--restart', 'unless-stopped',
        '-p', "${script:Port}:8002",
        '-v', "${Root}:/data",
        '--entrypoint', 'valhalla_service',
        $script:Image,
        '/data/config/valhalla.json', '2'
    )
    Write-Ok "created $script:ContainerName ($($result.Output.Trim().Substring(0, 12)))"
}

function Connect-ValhallaNetwork {
    $networkInspect = Invoke-Docker -DockerArgs @('network', 'inspect', $script:Network) -AllowFailure
    if ($networkInspect.ExitCode -ne 0) {
        Write-Warn "Docker network $script:Network does not exist; skipping alias '$script:NetworkAlias'."
        Write-Warn "Gateway DNS will not resolve until that network exists."
        return
    }

    $inspect = Get-ContainerInspect
    $networks = $inspect.NetworkSettings.Networks
    $entry = $null
    if ($networks -and ($networks.PSObject.Properties.Name -contains $script:Network)) {
        $entry = $networks.PSObject.Properties[$script:Network].Value
    }

    if ($entry -and (@($entry.Aliases) -contains $script:NetworkAlias)) {
        Write-Ok "network $script:Network alias $script:NetworkAlias"
        return
    }

    if ($entry) {
        Write-Warn "container is on $script:Network without alias '$script:NetworkAlias'; reconnecting"
        Invoke-Docker -DockerArgs @('network', 'disconnect', $script:Network, $script:ContainerName) | Out-Null
    }

    Invoke-Docker -DockerArgs @(
        'network', 'connect',
        '--alias', $script:NetworkAlias,
        $script:Network,
        $script:ContainerName
    ) | Out-Null

    $inspect = Get-ContainerInspect
    $entry = $inspect.NetworkSettings.Networks.PSObject.Properties[$script:Network].Value
    if (-not (@($entry.Aliases) -contains $script:NetworkAlias)) {
        throw "attached to $script:Network but alias '$script:NetworkAlias' is not visible in docker inspect"
    }
    Write-Ok "network $script:Network alias $script:NetworkAlias"
}

function Get-StatusProbe {
    try {
        $response = Invoke-WebRequest -Uri "$script:BaseUrl/status" -TimeoutSec 5 -SkipHttpErrorCheck
        $code = [int]$response.StatusCode
        $json = $null
        try { $json = $response.Content | ConvertFrom-Json } catch { }
        $version = if ($json -and $json.version) { [string]$json.version } else { 'unknown' }
        $actions = if ($json -and $json.available_actions) { @($json.available_actions).Count } else { 0 }
        return [pscustomobject]@{
            Code = $code
            Body = [string]$response.Content
            Summary = "GET /status -> $code (version $version, actions $actions)"
        }
    } catch {
        return [pscustomobject]@{
            Code = 0
            Body = ''
            Summary = "GET /status -> FAILED: $($_.Exception.Message)"
        }
    }
}

function Wait-ForStatus {
    $deadline = (Get-Date).AddSeconds($script:StartupTimeoutSeconds)
    $probe = $null
    do {
        $probe = Get-StatusProbe
        if ($probe.Code -eq 200) { return $probe }
        if ((Get-ContainerState) -ne 'running') { return $probe }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    return $probe
}

function Show-ResponseError {
    param([string]$Body)
    $text = (($Body -replace '\s+', ' ').Trim())
    if ($text.Length -gt 1200) { $text = $text.Substring(0, 1200) + '...' }
    if ($text) { Write-Host "    $text" -ForegroundColor DarkYellow }
}

function Format-Number {
    param($Value, [string]$Format)
    if ($null -eq $Value) { return 'n/a' }
    return ([double]$Value).ToString($Format, [Globalization.CultureInfo]::InvariantCulture)
}

function Invoke-ValhallaPost {
    param(
        [Parameter(Mandatory = $true)][string]$Action,
        [Parameter(Mandatory = $true)]$Payload
    )
    $body = $Payload | ConvertTo-Json -Depth 8 -Compress
    try {
        $response = Invoke-WebRequest -Method Post -Uri "$script:BaseUrl/$Action" `
            -ContentType 'application/json' -Body $body -TimeoutSec 20 -SkipHttpErrorCheck
        return [pscustomobject]@{
            Code = [int]$response.StatusCode
            Body = [string]$response.Content
            Error = $null
        }
    } catch {
        return [pscustomobject]@{
            Code = 0
            Body = ''
            Error = $_.Exception.Message
        }
    }
}

function Test-ValhallaEndpoints {
    $failures = @()

    $routePayload = [ordered]@{
        locations = @(
            [ordered]@{ lat = 21.0287; lon = 105.8524 },
            [ordered]@{ lat = 21.0313; lon = 105.8128 }
        )
        costing = 'auto'
        units = 'kilometers'
        language = 'vi-VN'
    }
    $route = Invoke-ValhallaPost -Action 'route' -Payload $routePayload
    if ($route.Code -eq 200) {
        try {
            $json = $route.Body | ConvertFrom-Json
            $length = $json.trip.summary.length
            $time = $json.trip.summary.time
            if ($null -eq $length -or $null -eq $time) {
                Write-Fail "POST /route -> 200 but trip.summary is missing"
                Show-ResponseError $route.Body
                $failures += 'route.response'
            } else {
                Write-Ok ("POST /route -> 200 | distance {0} km | time {1} s" -f `
                    (Format-Number $length '0.###'), (Format-Number $time '0.#'))
            }
        } catch {
            Write-Fail "POST /route -> 200 but JSON parse failed: $($_.Exception.Message)"
            Show-ResponseError $route.Body
            $failures += 'route.parse'
        }
    } else {
        $detail = if ($route.Error) { $route.Error } else { "HTTP $($route.Code)" }
        Write-Fail "POST /route -> $detail"
        Show-ResponseError $route.Body
        $failures += 'route'
    }

    $matrixPayload = [ordered]@{
        sources = @([ordered]@{ lat = 21.0245; lon = 105.8490 })
        targets = @([ordered]@{ lat = 21.0287; lon = 105.8524 })
        costing = 'auto'
        units = 'kilometers'
    }
    $matrix = Invoke-ValhallaPost -Action 'sources_to_targets' -Payload $matrixPayload
    if ($matrix.Code -eq 200) {
        try {
            $json = $matrix.Body | ConvertFrom-Json
            $cell = @($json.sources_to_targets)[0][0]
            if ($null -eq $cell) {
                Write-Fail "POST /sources_to_targets -> 200 but matrix cell is missing"
                Show-ResponseError $matrix.Body
                $failures += 'matrix.response'
            } else {
                Write-Ok ("POST /sources_to_targets -> 200 | distance {0} km | time {1} s" -f `
                    (Format-Number $cell.distance '0.###'), (Format-Number $cell.time '0.#'))
            }
        } catch {
            Write-Fail "POST /sources_to_targets -> 200 but JSON parse failed: $($_.Exception.Message)"
            Show-ResponseError $matrix.Body
            $failures += 'matrix.parse'
        }
    } else {
        $detail = if ($matrix.Error) { $matrix.Error } else { "HTTP $($matrix.Code)" }
        Write-Fail "POST /sources_to_targets -> $detail"
        Show-ResponseError $matrix.Body
        $failures += 'matrix'
    }

    # Sampled along the verified Hoan Kiem -> Lotte route. Sparse hand-picked
    # points can return 442 "No path could be found for input" on this extract.
    $tracePayload = [ordered]@{
        shape = @(
            [ordered]@{ lat = 21.028785; lon = 105.851395 },
            [ordered]@{ lat = 21.026021; lon = 105.851432 },
            [ordered]@{ lat = 21.026994; lon = 105.847959 },
            [ordered]@{ lat = 21.028283; lon = 105.843523 },
            [ordered]@{ lat = 21.030809; lon = 105.840546 },
            [ordered]@{ lat = 21.031626; lon = 105.836273 },
            [ordered]@{ lat = 21.032192; lon = 105.833286 },
            [ordered]@{ lat = 21.032626; lon = 105.829308 },
            [ordered]@{ lat = 21.031895; lon = 105.825780 },
            [ordered]@{ lat = 21.031203; lon = 105.819676 },
            [ordered]@{ lat = 21.031291; lon = 105.813611 },
            [ordered]@{ lat = 21.031322; lon = 105.812857 }
        )
        costing = 'auto'
        shape_match = 'map_snap'
    }
    $trace = Invoke-ValhallaPost -Action 'trace_route' -Payload $tracePayload
    if ($trace.Code -eq 200) {
        try {
            $json = $trace.Body | ConvertFrom-Json
            $length = $json.trip.summary.length
            $time = $json.trip.summary.time
            if ($null -eq $length -or $null -eq $time) {
                Write-Fail "POST /trace_route -> 200 but trip.summary is missing"
                Show-ResponseError $trace.Body
                $failures += 'trace.response'
            } else {
                Write-Ok ("POST /trace_route -> 200 | distance {0} km | time {1} s" -f `
                    (Format-Number $length '0.###'), (Format-Number $time '0.#'))
            }
        } catch {
            Write-Fail "POST /trace_route -> 200 but JSON parse failed: $($_.Exception.Message)"
            Show-ResponseError $trace.Body
            $failures += 'trace.parse'
        }
    } else {
        $detail = if ($trace.Error) { $trace.Error } else { "HTTP $($trace.Code)" }
        Write-Fail "POST /trace_route -> $detail"
        Show-ResponseError $trace.Body
        $failures += 'trace'
    }

    if ($failures.Count -gt 0) {
        throw "Valhalla endpoint verification failed: $($failures -join ', '). Container logs: docker logs --tail 40 $script:ContainerName"
    }
}

function Show-ValhallaStatus {
    $inspect = Get-ContainerInspect
    if (-not $inspect) {
        Write-Warn "container $script:ContainerName does not exist"
        return
    }

    $state = [string]$inspect.State.Status
    Write-Host "container $script:ContainerName : $state"
    Write-Host "image     $($inspect.Config.Image)"
    if ($inspect.State.StartedAt) { Write-Host "started   $($inspect.State.StartedAt)" }

    $mount = Get-DataMount -Inspect $inspect
    if ($mount) {
        Write-Host "data      $($mount.Source) -> /data"
    } else {
        Write-Host "data      NO /data mount"
    }

    $binding = $inspect.HostConfig.PortBindings.'8002/tcp'
    if ($binding) {
        Write-Host "port      $($binding[0].HostPort) -> 8002 ($script:BaseUrl)"
    } else {
        Write-Host "port      8002 not published"
    }

    $networks = $inspect.NetworkSettings.Networks
    if ($networks -and ($networks.PSObject.Properties.Name -contains $script:Network)) {
        $aliases = @($networks.PSObject.Properties[$script:Network].Value.Aliases)
        Write-Host "network   $script:Network (aliases: $($aliases -join ', '))"
    } else {
        Write-Host "network   $script:Network (not attached)"
    }

    if ($state -eq 'running') {
        $probe = Get-StatusProbe
        if ($probe.Code -eq 200) {
            Write-Ok $probe.Summary
        } else {
            Write-Fail $probe.Summary
        }
    }
}

function Start-Valhalla {
    Write-Step "Valhalla demo runtime (WSL $script:WslDistro, container $script:ContainerName)"

    $inspect = Get-ContainerInspect
    if (-not $inspect) {
        New-ValhallaContainer -Root $script:DataPath
        $inspect = Get-ContainerInspect
        if (-not $inspect) { throw "container $script:ContainerName was not created" }
    } else {
        Write-Ok "reusing existing container $script:ContainerName (no recreate, no volume delete)"
    }

    $mount = Get-DataMount -Inspect $inspect
    if (-not $mount) {
        throw "container $script:ContainerName has no /data mount; refusing to start without tiles"
    }
    $root = [string]$mount.Source
    if (-not (Test-ValhallaData -Root $root)) {
        throw "Valhalla data under $root is incomplete. Build tiles once per infra/routing/valhalla/README.md; this script never rebuilds them."
    }

    $binding = $inspect.HostConfig.PortBindings.'8002/tcp'
    if (-not $binding) {
        throw "container $script:ContainerName does not publish port 8002; start it without recreating is not possible"
    }
    if ([string]$binding[0].HostPort -ne [string]$script:Port) {
        throw "container $script:ContainerName publishes host port $($binding[0].HostPort), expected $script:Port"
    }

    $state = [string]$inspect.State.Status
    if ($state -eq 'running') {
        Write-Ok "container already running"
    } else {
        $imageName = [string]$inspect.Config.Image
        if (-not (Test-ImagePresent -ImageName $imageName)) {
            Write-Step "Image $imageName is missing; pulling it (tiles are not rebuilt)"
            Invoke-Docker -DockerArgs @('pull', $imageName) | Out-Null
        }
        Write-Step "Starting container (current state: $state)"
        $result = Invoke-Docker -DockerArgs @('start', $script:ContainerName) -AllowFailure
        if ($result.ExitCode -ne 0) {
            throw "docker start $script:ContainerName failed (exit $($result.ExitCode)).`n$($result.Output)"
        }
        Write-Ok "container started"
    }

    Connect-ValhallaNetwork

    Write-Step "Waiting for GET $script:BaseUrl/status (up to $script:StartupTimeoutSeconds s)"
    $probe = Wait-ForStatus
    if ($probe.Code -ne 200) {
        $logs = Invoke-Docker -DockerArgs @('logs', '--tail', '40', $script:ContainerName) -AllowFailure
        Write-Fail $probe.Summary
        Show-ResponseError $probe.Body
        throw "Valhalla did not become healthy. Last container logs:`n$($logs.Output)"
    }
    Write-Ok $probe.Summary

    Write-Step "Verifying route, matrix and map matching from Windows localhost"
    Test-ValhallaEndpoints
    Write-Ok "Valhalla runtime ready at $script:BaseUrl (Gateway alias: http://$script:NetworkAlias`:8002)"
}

try {
    if ($Status -and $Stop) { throw "Use either -Status or -Stop, not both." }
    Resolve-DockerRuntime
    if ($Stop) {
        Write-Step "Stopping container $script:ContainerName (volumes and images are preserved)"
        $state = Get-ContainerState
        if ($state -eq 'missing') {
            Write-Ok "container $script:ContainerName does not exist; nothing to stop"
        } elseif ($state -ne 'running') {
            Write-Ok "container $script:ContainerName is already $state"
        } else {
            $result = Invoke-Docker -DockerArgs @('stop', '--timeout', '10', $script:ContainerName)
            Write-Ok "container stopped ($($result.Output.Trim()))"
        }
        exit 0
    }
    if ($Status) {
        Show-ValhallaStatus
        exit 0
    }
    Start-Valhalla
    exit 0
} catch {
    Write-Fail $_.Exception.Message
    exit 1
}
