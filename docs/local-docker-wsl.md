# Local Docker runtime for backend tests (WSL2)

Docker Desktop is not installed on this host. The backend Testcontainers
suites use a Docker Engine 28.3.3 running inside the WSL2 distro `CodexDocker`
(Alpine). The distro's `/usr/local/sbin/start-docker` starts `dockerd` on the
Unix socket and a `socat` bridge on TCP 2375, which WSL forwards to Windows
`127.0.0.1:2375`.

## Start it

```powershell
. .\scripts\test\start-docker-wsl.ps1
```

The script starts the engine, keeps the distro alive (WSL stops it when the
last process exits, which also stops `dockerd`), waits for `/_ping`, and sets
`DOCKER_HOST=tcp://127.0.0.1:2375` for the current session.

## Run the suites

```powershell
. .\scripts\test\start-docker-wsl.ps1
dotnet test backend\tests\Trip.Tests\Trip.Tests.csproj -c Release --nologo
```

Testcontainers reads `DOCKER_HOST`; no Docker Desktop CLI or named pipe is
required. Images used by the suites: `postgres:18.6`, `redis:8.10.2`,
`rabbitmq:4.3.6-management`, plus `testcontainers/ryuk`.

## Docker CLI on Windows

The Windows CLI installed by `winget install Docker.DockerCLI` reads
`%USERPROFILE%\.docker\config.json`. A leftover Docker Desktop config can name
the missing helper `docker-credential-desktop`, which fails every pull. Use a
clean config (the script and Testcontainers do not need it):

```powershell
$env:DOCKER_CONFIG = "$env:TEMP\docker-config-wsl"
docker --config $env:DOCKER_CONFIG run --rm hello-world
```

## Notes

- `wsl -d CodexDocker -e docker ...` also works if commands must run inside
  the distro (for example the RabbitMQ HA scripts).
- The default WSL distro `Ubuntu` has a missing `ext4.vhdx`; it is unrelated
  to Docker and is not started by these scripts.
- The daemon writes `/var/log/dockerd.log` and `/var/log/socat-docker.log`
  inside `CodexDocker`.
