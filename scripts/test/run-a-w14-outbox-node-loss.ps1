#requires -Version 7.0
<#
Member A W14 - Trip Outbox publisher semantics under one RabbitMQ quorum-node
loss. Reuses C's compose.rabbit-ha.yaml without editing it and isolates the
project/ports as a-w14. Writes only into evidence/member-a/w14-rabbit-node-loss.

Prereq: Docker daemon lives in WSL distro CodexDocker (see start-docker below).
Run from anywhere: pwsh -File scripts/test/run-a-w14-outbox-node-loss.ps1
#>
[CmdletBinding()]
param(
    [string]$Distro = 'CodexDocker',
    [string]$Evidence = '',
    [switch]$Teardown
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if (-not $Evidence) { $Evidence = Join-Path $repo 'evidence\member-a\w14-rabbit-node-loss' }
New-Item -ItemType Directory -Force -Path $Evidence | Out-Null
$compose = Join-Path $repo 'compose.rabbit-ha.yaml'
$override = Join-Path $Evidence 'compose.override.yaml'
$probeDir = Join-Path $env:TEMP 'a-w14-outbox-probe'
$dbPort = 25432
$dbConn = "Host=127.0.0.1;Port=$dbPort;Database=trip;Username=postgres;Password=aw14only"
$rabbitPassword = 'aw14only'
$projects = @('a-w14')
$wslRoot = (wsl -d $Distro -e wslpath -a $repo).Trim()
$composeArgs = @('compose', '--project-directory', $wslRoot, '-p', 'a-w14', '-f', (Join-Path $wslRoot 'compose.rabbit-ha.yaml'), '-f', (Join-Path $wslRoot 'evidence/member-a/w14-rabbit-node-loss/compose.override.yaml'))
function Compose { param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Args)
    wsl -d $Distro -e env "RABBITMQ_PASSWORD=$rabbitPassword" 'RABBITMQ_HA_COOKIE=AW14ONLYCOOKIE' docker @composeArgs @Args
    if ($LASTEXITCODE -ne 0) { throw "compose failed: $($Args -join ' ')" }
}
function Mgmt { param([int]$Port, [string]$Path)
    $h = @{ Authorization = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("ride:$rabbitPassword")) }
    Invoke-RestMethod -Uri "http://127.0.0.1:$Port/api/$Path" -Headers $h
}

wsl -d $Distro -e /usr/local/sbin/start-docker | Out-Null

# Deterministic, isolated reset. This never touches project ride-hailing-rabbit-ha.
Compose down -v --remove-orphans 2>$null
wsl -d $Distro -e docker rm -f a-w14-postgres 2>$null | Out-Null
Compose up -d --wait --wait-timeout 240
wsl -d $Distro -e docker run -d --name a-w14-postgres -e POSTGRES_PASSWORD=aw14only -e POSTGRES_DB=trip -p "127.0.0.1:$dbPort:5432" postgres:17-alpine | Out-Null
$deadline = (Get-Date).AddSeconds(90)
while (-not (Test-NetConnection 127.0.0.1 -Port $dbPort -InformationLevel Quiet) -and (Get-Date) -lt $deadline) { Start-Sleep 1 }

# Materialize the exact probe source recorded with the evidence.
New-Item -ItemType Directory -Force -Path $probeDir | Out-Null
Copy-Item (Join-Path $Evidence 'probe-Program.cs.txt') (Join-Path $probeDir 'Program.cs') -Force
Copy-Item (Join-Path $Evidence 'probe-A14Probe.csproj.txt') (Join-Path $probeDir 'A14Probe.csproj') -Force
Push-Location $probeDir
try { dotnet build -c Release --nologo; if ($LASTEXITCODE -ne 0) { throw 'probe build failed' } } finally { Pop-Location }
$dll = Join-Path $probeDir 'bin\Release\net10.0\A14Probe.dll'

$preparePath = Join-Path $Evidence 'prepare.json'
& dotnet $dll prepare --conn $dbConn --host 127.0.0.1 --port 25673 --user ride --password $rabbitPassword --result $preparePath
if ($LASTEXITCODE -ne 0) { throw 'prepare failed' }
$prepared = Get-Content $preparePath -Raw | ConvertFrom-Json

$queue = Mgmt 25676 'queues/%2F/payment.commands.v1'
$leader = $queue.leader
$map = @{
    'rabbit@rabbitmq-1' = @{ svc = 'rabbitmq-1'; amqp = 25673; mgmt = 25676; survAmqp = 25674; survMgmt = 25677 }
    'rabbit@rabbitmq-2' = @{ svc = 'rabbitmq-2'; amqp = 25674; mgmt = 25677; survAmqp = 25673; survMgmt = 25676 }
    'rabbit@rabbitmq-3' = @{ svc = 'rabbitmq-3'; amqp = 25675; mgmt = 25678; survAmqp = 25673; survMgmt = 25676 }
}
if (-not $map.ContainsKey($leader)) { throw "unexpected queue leader: $leader" }
$target = $map[$leader]
Write-Host "quorum leader=$leader; will kill $($target.svc)"

$ready = Join-Path $Evidence 'attempt.ready'
$continue = Join-Path $Evidence 'attempt.continue'
$attemptPath = Join-Path $Evidence 'attempt.json'
$rawPath = Join-Path $Evidence 'publish-attempts.txt'
Remove-Item $ready, $continue, $attemptPath, $rawPath -ErrorAction SilentlyContinue
$job = Start-Job -ScriptBlock {
    param($dll, $dbConn, $amqp, $survAmqp, $msg, $ready, $continue, $attemptPath, $rawPath)
    & dotnet $dll attempt --conn $dbConn --host 127.0.0.1 --port $amqp --survivor-host 127.0.0.1 --survivor-port $survAmqp --user ride --password aw14only --message-id $msg --ready $ready --continue $continue --result $attemptPath *> $rawPath
    $LASTEXITCODE
} -ArgumentList $dll, $dbConn, $target.amqp, $target.survAmqp, $prepared.messageId, $ready, $continue, $attemptPath, $rawPath

$deadline = (Get-Date).AddSeconds(60)
while (-not (Test-Path $ready) -and (Get-Date) -lt $deadline -and $job.State -eq 'Running') { Start-Sleep -Milliseconds 200 }
if (-not (Test-Path $ready)) { Receive-Job $job; throw "probe never reached locked attempt (state=$($job.State))" }

Write-Host "killing $($target.svc) inside the locked publish attempt"
wsl -d $Distro -e docker compose @composeArgs kill $target.svc
if ($LASTEXITCODE -ne 0) { throw 'node kill failed' }

$deadline = (Get-Date).AddSeconds(90)
do {
    Start-Sleep -Milliseconds 500
    $nodes = Mgmt $target.survMgmt 'nodes'
    $killed = $nodes | Where-Object { $_.name -eq $leader } | Select-Object -First 1
    $stillRunning = $null -ne $killed -and [bool]$killed.running
} while ($stillRunning -and (Get-Date) -lt $deadline)
if ($stillRunning) { throw "killed node still reported running: $leader" }
Set-Content -Path $continue -Value 'continue'

Wait-Job $job -Timeout 180 | Out-Null
$exit = Receive-Job $job
Remove-Job $job -Force
if ($exit -ne 0) { throw "probe exit=$exit (see $rawPath)" }

# Raw cluster/queue state and the exact outbox row.
$state = @('== docker compose ps (a-w14) ==')
$state += (wsl -d $Distro -e docker compose @composeArgs ps 2>&1)
$state += ''
$state += '== management nodes =='
$state += (Mgmt $target.survMgmt 'nodes' | ForEach-Object { "name=$($_.name) running=$($_.running) type=$($_.type)" })
$state += ''
$state += '== payment.commands.v1 =='
$after = Mgmt $target.survMgmt 'queues/%2F/payment.commands.v1'
$state += "type=$($after.type) leader=$($after.leader) members=$($after.members -join ',') messages=$($after.messages) consumers=$($after.consumers)"
$state | Set-Content (Join-Path $Evidence 'broker-cluster.txt') -Encoding utf8
$sql = "SELECT ""MessageId"",""AggregateId"",""MessageType"",""RoutingKey"",""Status"",""AttemptCount"",""PublishedAt"",""LastError"" FROM trip_outbox WHERE ""AggregateId"" = '$($prepared.tripId)';"
wsl -d $Distro -e docker exec a-w14-postgres psql -U postgres -d trip -c $sql 2>&1 | Set-Content (Join-Path $Evidence 'outbox-state.txt') -Encoding utf8

Get-Content $rawPath
if ($Teardown) {
    Compose down -v --remove-orphans
    wsl -d $Distro -e docker rm -f a-w14-postgres 2>$null | Out-Null
}
