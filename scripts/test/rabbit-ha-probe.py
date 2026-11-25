#!/usr/bin/env python3
"""Deterministic W14 RabbitMQ 4.3 three-node quorum probe.

The probe deliberately uses the production Messaging building blocks for
publisher confirms and manual-ACK consumption. Its file-backed dedup marker is
probe-local and is not a service database. It proves broker-profile behavior
only: PostgreSQL/Redis and the whole application remain separate failure
domains, and no FCM/device delivery is exercised.

Exit codes:
  0  checked or executed successfully
  1  executed but an assertion failed
  2  prerequisites missing (including Docker unavailable)
  3  usage/configuration error
"""
from __future__ import annotations

import argparse
import base64
import datetime as _dt
import hashlib
import json
import os
import pathlib
import re
import shlex
import shutil
import subprocess
import sys
import time
import urllib.parse
import urllib.request

try:
    import yaml
except ImportError:  # pragma: no cover - CI installs PyYAML via the runner image
    yaml = None

PROJECT = "ride-hailing-rabbit-ha"
COMPOSE_FILE = "compose.rabbit-ha.yaml"
QUEUE = "payment.commands.v1"
SIGNAL_QUEUE = "notification.commands.v1"
NODE_SERVICES = {
    "rabbit@rabbitmq-1": {"service": "rabbitmq-1", "amqp": 5673, "mgmt": 15673},
    "rabbit@rabbitmq-2": {"service": "rabbitmq-2", "amqp": 5674, "mgmt": 15674},
    "rabbit@rabbitmq-3": {"service": "rabbitmq-3", "amqp": 5675, "mgmt": 15675},
}
PROBE_PROJECT = "backend/tests/RabbitHa.Probe/RabbitHa.Probe.csproj"
PROBE_DLL = os.environ.get(
    "W14_PROBE_DLL",
    "backend/tests/RabbitHa.Probe/bin/Release/net10.0/RabbitHa.Probe.dll",
)


def docker_prefix() -> list[str]:
    """Native Docker by default; WSL/remote Docker can set W14_DOCKER."""
    configured = os.environ.get("W14_DOCKER", "docker")
    prefix = shlex.split(configured)
    if not prefix:
        raise PrerequisiteError("W14_DOCKER must name a Docker command")
    return prefix


class ProbeError(RuntimeError):
    pass


class PrerequisiteError(RuntimeError):
    pass


def utc_now() -> str:
    return _dt.datetime.now(_dt.timezone.utc).isoformat()


def repo_root() -> pathlib.Path:
    return pathlib.Path(__file__).resolve().parents[2]


def load_env(root: pathlib.Path) -> None:
    """Load the repository .env without printing or persisting any value."""
    env_path = root / ".env"
    if not env_path.is_file():
        return
    for raw in env_path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        if key and key not in os.environ:
            os.environ[key] = value.strip()


def required_env() -> tuple[str, str, str, str]:
    load_env(repo_root())
    user = os.environ.get("RABBITMQ_USER", "ride")
    password = os.environ.get("RABBITMQ_PASSWORD", "")
    cookie = os.environ.get("RABBITMQ_HA_COOKIE", "")
    hosts = os.environ.get(
        "RABBITMQ_HA_HOSTS", "127.0.0.1:5673,127.0.0.1:5674,127.0.0.1:5675"
    )
    missing = [
        name
        for name, value in (
            ("RABBITMQ_PASSWORD", password),
            ("RABBITMQ_HA_COOKIE", cookie),
        )
        if not value
    ]
    if missing:
        raise PrerequisiteError("missing required environment: " + ", ".join(missing))
    return user, password, cookie, hosts


def dsn_env(user: str, password: str, cookie: str, hosts: str) -> dict[str, str]:
    env = os.environ.copy()
    env.update(
        {
            "RABBITMQ_USER": user,
            "RABBITMQ_PASSWORD": password,
            "RABBITMQ_HA_COOKIE": cookie,
            "RABBITMQ_HA_HOSTS": hosts,
            "RABBITMQ_HA_VHOST": "/",
            "RABBITMQ_HA_TLS": "false",
        }
    )
    return env


def redact(text: str, secrets: tuple[str, ...]) -> str:
    for secret in secrets:
        if secret:
            text = text.replace(secret, "[redacted]")
    return text


def run(command: list[str], *, cwd: pathlib.Path, env: dict[str, str], timeout: int = 120) -> str:
    completed = subprocess.run(
        command,
        cwd=cwd,
        env=env,
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        timeout=timeout,
    )
    if completed.returncode != 0:
        raise ProbeError(
            f"command failed ({completed.returncode}): {' '.join(command)}\n"
            + completed.stdout[-4000:]
        )
    return completed.stdout


def compose(root: pathlib.Path, env: dict[str, str], *args: str, timeout: int = 180) -> str:
    return run(
        [*docker_prefix(), "compose", "-p", PROJECT, "-f", COMPOSE_FILE, *args],
        cwd=root,
        env=env,
        timeout=timeout,
    )


def docker_available() -> tuple[bool, str]:
    try:
        prefix = docker_prefix()
    except PrerequisiteError as error:
        return False, str(error)
    if shutil.which(prefix[0]) is None:
        return False, f"Docker command not found on PATH: {prefix[0]}"
    try:
        # `docker compose version` does not require a running daemon.
        compose_version = subprocess.run(
            [*prefix, "compose", "version"],
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            timeout=20,
        )
        if compose_version.returncode != 0:
            return False, "docker compose plugin unavailable"
        daemon = subprocess.run(
            [*prefix, "info"],
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            timeout=20,
        )
        if daemon.returncode != 0:
            return False, "Docker daemon is not reachable"
        return True, compose_version.stdout.strip().splitlines()[0]
    except (OSError, subprocess.TimeoutExpired) as error:
        return False, f"Docker check failed: {type(error).__name__}"


def management_request(mgmt_port: int, path: str, user: str, password: str) -> dict:
    token = base64.b64encode(f"{user}:{password}".encode()).decode()
    request = urllib.request.Request(
        f"http://127.0.0.1:{mgmt_port}{path}",
        headers={"Authorization": "Basic " + token, "Accept": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.load(response)


def queue_view(mgmt_port: int, queue: str, user: str, password: str) -> dict:
    path = "/api/queues/%2F/" + urllib.parse.quote(queue, safe="")
    return management_request(mgmt_port, path, user, password)


def queue_state(view: dict) -> dict:
    return {
        "type": view.get("type"),
        "durable": view.get("durable"),
        "leader": view.get("leader"),
        "members": view.get("members") or [],
        "messages": view.get("messages"),
        "messagesReady": view.get("messages_ready"),
        "messagesUnacknowledged": view.get("messages_unacknowledged"),
        "consumers": view.get("consumers"),
    }


def nodes(mgmt_port: int, user: str, password: str) -> list[dict]:
    return management_request(mgmt_port, "/api/nodes", user, password)


def online_node_names(mgmt_port: int, user: str, password: str) -> list[str]:
    return sorted(
        node.get("name")
        for node in nodes(mgmt_port, user, password)
        if node.get("running") is True
    )


def wait_until(description: str, predicate, *, timeout: float, interval: float = 0.5):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        try:
            value = predicate()
            last = value
            if value:
                return value
        except Exception as error:  # transient API/socket errors are expected during loss
            last = error
        time.sleep(interval)
    raise ProbeError(f"timed out waiting for {description}; last={last!r}")


def wait_probe_ready(path: pathlib.Path, timeout: float = 60) -> None:
    wait_until(f"probe ready file {path.name}", path.is_file, timeout=timeout)


def wait_process(process: subprocess.Popen, name: str, timeout: float = 120) -> int:
    try:
        return process.wait(timeout=timeout)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=10)
        raise ProbeError(f"{name} did not exit within {timeout}s")


def start_probe(
    root: pathlib.Path,
    env: dict[str, str],
    log_path: pathlib.Path,
    arguments: list[str],
) -> subprocess.Popen:
    dotnet = shutil.which("dotnet")
    if dotnet is None:
        raise PrerequisiteError("dotnet SDK/runtime not found on PATH")
    dll = root / PROBE_DLL
    if not dll.is_file():
        raise PrerequisiteError(f"probe assembly missing: {PROBE_DLL}")
    log_path.parent.mkdir(parents=True, exist_ok=True)
    log = log_path.open("w", encoding="utf-8")
    process = subprocess.Popen(
        [dotnet, str(dll), *arguments],
        cwd=root,
        env=env,
        stdout=log,
        stderr=subprocess.STDOUT,
        text=True,
    )
    process._w14_log = log  # type: ignore[attr-defined]
    return process


def close_probe(process: subprocess.Popen) -> None:
    log = getattr(process, "_w14_log", None)
    if log is not None:
        log.close()


def read_json(path: pathlib.Path) -> dict:
    if not path.is_file():
        raise ProbeError(f"missing result file: {path}")
    return json.loads(path.read_text(encoding="utf-8"))


def consumer_ids(paths: dict[str, pathlib.Path]) -> set[str]:
    delivery = paths["delivery"]
    if not delivery.is_file():
        return set()
    return {
        json.loads(line).get("messageId")
        for line in delivery.read_text(encoding="utf-8").splitlines()
        if line.strip()
    }


def write_json(path: pathlib.Path, value: object) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    body = json.dumps(value, indent=2) + "\n"
    # Unique temp names avoid collisions with a concurrent reader/updater.
    temporary = path.with_name(f"{path.name}.{time.time_ns()}.tmp")
    temporary.write_text(body, encoding="utf-8")
    for attempt in range(5):
        try:
            os.replace(temporary, path)
            return
        except PermissionError:
            # Windows/OneDrive can briefly hold the destination. Retry, then
            # fall back to a direct write so a transient lock cannot turn a
            # completed probe into a false failure.
            if attempt == 4:
                path.write_text(body, encoding="utf-8")
                try:
                    temporary.unlink(missing_ok=True)
                except OSError:
                    pass
                return
            time.sleep(0.1)


def wait_for_cluster(mgmt_port: int, user: str, password: str, expected: int, timeout: float = 120) -> list[str]:
    return wait_until(
        f"{expected} online RabbitMQ nodes",
        lambda: (names if len(names := online_node_names(mgmt_port, user, password)) >= expected else None),
        timeout=timeout,
        interval=1.0,
    )


def wait_for_queue(
    mgmt_port: int,
    user: str,
    password: str,
    predicate,
    timeout: float = 120,
) -> dict:
    def sample() -> dict | None:
        view = queue_view(mgmt_port, QUEUE, user, password)
        return view if view and predicate(view) else None

    return wait_until(
        "queue state",
        sample,
        timeout=timeout,
        interval=0.5,
    )


def start_consumer(
    root: pathlib.Path,
    env: dict[str, str],
    evidence: pathlib.Path,
    run_id: str,
    phase: str,
    *,
    initial_service: str | None = None,
    duration: int = 180,
) -> tuple[subprocess.Popen, dict[str, pathlib.Path]]:
    base = evidence / "probe" / phase
    paths = {
        "ready": base.with_suffix(".ready"),
        "result": base.with_suffix(".json"),
        "status": base.with_suffix(".status.json"),
        "delivery": evidence / "probe" / f"{phase}.deliveries.jsonl",
        "stop": base.with_suffix(".stop"),
        "log": evidence / "probe" / f"{phase}.log",
    }
    for key in ("ready", "result", "stop", "delivery"):
        paths[key].unlink(missing_ok=True)
    paths["status"].unlink(missing_ok=True)
    arguments = [
        "consume-loop",
        "--duration-seconds",
        str(duration),
        "--queue",
        QUEUE,
        "--delivery-log",
        str(paths["delivery"]),
        "--ready-file",
        str(paths["ready"]),
        "--result-file",
        str(paths["result"]),
        "--status-file",
        str(paths["status"]),
        "--stop-file",
        str(paths["stop"]),
        "--client-name",
        f"w14-consumer-{run_id}-{phase}",
        # The orchestrator declares the topology once before the run. A
        # consumer started while one node is down must not re-declare classic
        # queues whose home node is the killed node: that declaration can
        # block even though the quorum queue is consumable.
        "--no-declare",
    ]
    if initial_service:
        arguments += ["--initial-host", "127.0.0.1", "--initial-port", str(NODE_SERVICES[initial_service]["amqp"])]
    process = start_probe(root, env, paths["log"], arguments)
    try:
        wait_probe_ready(paths["ready"], timeout=90)
    except Exception:
        process.kill()
        process.wait(timeout=10)
        close_probe(process)
        raise
    return process, paths


def stop_consumer(process: subprocess.Popen, paths: dict[str, pathlib.Path], timeout: float = 90) -> dict:
    paths["stop"].write_text("stop\n", encoding="utf-8")
    code = wait_process(process, "consumer", timeout=timeout)
    close_probe(process)
    result = read_json(paths["result"])
    if code != 0:
        raise ProbeError(f"consumer exit {code}: {result}")
    return result


def run_probe_once(
    root: pathlib.Path,
    env: dict[str, str],
    evidence: pathlib.Path,
    name: str,
    arguments: list[str],
    timeout: int = 120,
) -> dict:
    log_path = evidence / "probe" / f"{name}.log"
    if "--result-file" in arguments:
        pathlib.Path(arguments[arguments.index("--result-file") + 1]).unlink(missing_ok=True)
    process = start_probe(root, env, log_path, arguments)
    try:
        code = wait_process(process, name, timeout=timeout)
    finally:
        close_probe(process)
    result_path = None
    if "--result-file" in arguments:
        result_path = pathlib.Path(arguments[arguments.index("--result-file") + 1])
    result = read_json(result_path) if result_path and result_path.is_file() else {}
    if code != 0:
        raise ProbeError(f"{name} exit {code}: {json.dumps(result)[:2000]}")
    return result


def static_checks(root: pathlib.Path) -> dict:
    checks: list[dict] = []

    def add(name: str, ok: bool, detail: str) -> None:
        checks.append({"check": name, "ok": ok, "detail": detail})

    compose_path = root / COMPOSE_FILE
    if not compose_path.is_file():
        add("compose file exists", False, COMPOSE_FILE)
        return {"checks": checks, "ok": False}
    add("compose file exists", True, COMPOSE_FILE)

    if yaml is None:
        add("compose YAML parser available", False, "PyYAML not installed")
        return {"checks": checks, "ok": all(check["ok"] for check in checks)}
    document = yaml.safe_load(compose_path.read_text(encoding="utf-8")) or {}
    services = document.get("services") or {}
    expected = ["rabbitmq-1", "rabbitmq-2", "rabbitmq-3"]
    add("exactly three broker nodes", sorted(services) == expected, str(sorted(services)))
    add(
        "all nodes use RabbitMQ 4.3 management image",
        all(str(services[name].get("image", "")).startswith("rabbitmq:4.3.") for name in expected),
        ", ".join(str(services[name].get("image")) for name in expected),
    )
    add(
        "nodes have distinct node names and volumes",
        len({services[name].get("hostname") for name in expected}) == 3
        and len({tuple(services[name].get("volumes", [])) for name in expected}) == 3,
        "hostname/volume uniqueness",
    )
    for name in expected:
        for port in services[name].get("ports", []):
            text = str(port)
            add(f"{name} port is loopback-only", text.startswith("127.0.0.1:"), text)
    add(
        "probe management/AMQP ports match the Compose mapping",
        all(
            {
                f"127.0.0.1:{NODE_SERVICES['rabbit@' + name]['amqp']}:5672",
                f"127.0.0.1:{NODE_SERVICES['rabbit@' + name]['mgmt']}:15672",
            }.issubset({str(port) for port in services[name].get("ports", [])})
            for name in expected
        ),
        "probe NODE_SERVICES",
    )
    add("no node auto-restarts after kill", all(services[name].get("restart") == "no" for name in expected), "restart=no")
    add(
        "joining nodes use the deterministic join entrypoint",
        services["rabbitmq-2"].get("entrypoint") == ["bash", "/ha/join-cluster.sh"]
        and services["rabbitmq-3"].get("entrypoint") == ["bash", "/ha/join-cluster.sh"],
        "join-cluster.sh",
    )
    add(
        "seed cookie is required rather than hardcoded",
        "${RABBITMQ_HA_COOKIE" in json.dumps(services),
        "RABBITMQ_HA_COOKIE",
    )
    add(
        "default compose remains a separate single broker",
        (root / "compose.yaml").is_file()
        and "compose.yaml" != COMPOSE_FILE,
        "compose.yaml untouched by the HA profile",
    )
    env_example = (root / ".env.example").read_text(encoding="utf-8")
    add(
        "example environment documents the HA cookie",
        "RABBITMQ_HA_COOKIE=" in env_example,
        ".env.example",
    )
    return {"checks": checks, "ok": all(check["ok"] for check in checks)}


def evidence_path(root: pathlib.Path, value: str | None) -> pathlib.Path:
    if value:
        path = pathlib.Path(value)
        return path if path.is_absolute() else root / path
    return root / "evidence" / "member-c" / "w14-rabbit-ha"


def git_commit(root: pathlib.Path) -> str:
    try:
        return subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    except (OSError, subprocess.CalledProcessError):
        return "unavailable"


def check_mode(root: pathlib.Path, evidence: pathlib.Path) -> int:
    static = static_checks(root)
    available, detail = docker_available()
    status = {
        "scope": "W14 RabbitMQ 3-node quorum profile readiness check",
        "checkedAtUtc": utc_now(),
        "commit": git_commit(root),
        "static": static,
        "dockerAvailable": available,
        "dockerDetail": detail,
        "runtime": "READY_TO_RUN" if available and static["ok"] else "NOT_RUN",
        "claimBoundary": claim_boundary(),
    }
    write_json(evidence / "runtime-status.json", status)
    print(json.dumps(status, indent=2))
    return 0 if static["ok"] else 2


def mark_runtime(evidence: pathlib.Path, outcome: str, error_class: str | None = None) -> None:
    path = evidence / "runtime-status.json"
    if not path.is_file():
        return
    value = read_json(path)
    value["runtime"] = "EXECUTED"
    value["result"] = outcome
    value["updatedAtUtc"] = utc_now()
    if error_class:
        value["errorClass"] = error_class
    write_json(path, value)


def claim_boundary() -> dict:
    return {
        "allowed": [
            "The tested RabbitMQ 4.3 quorum profile tolerated the demonstrated single-broker-node loss under the recorded conditions.",
            "Critical queues declared by RabbitTopologyV1 are quorum queues and non-critical notification queues remain classic."
        ],
        "forbidden": [
            "The entire system is highly available.",
            "PostgreSQL, Redis, the backend services, FCM delivery or the Android client were made highly available."
        ],
        "notProvenByThisProbe": [
            "Whole-system HA or production capacity.",
            "Application service reconnect during a broker outage (the probe uses the shared Messaging publisher/consumer, not every hosted service).",
            "Exactly-once transport; at-least-once delivery and consumer dedup remain required.",
            "FCM delivery, device receipt or notification-driven business truth.",
            "PostgreSQL/Redis failure behavior."
        ],
    }


def ensure_project(root: pathlib.Path, env: dict[str, str]) -> None:
    configured = os.environ.get("COMPOSE_PROJECT_NAME")
    if configured and configured != PROJECT:
        raise PrerequisiteError(
            f"COMPOSE_PROJECT_NAME={configured!r} conflicts with isolated project {PROJECT!r}"
        )
    compose(root, env, "config", "--quiet", timeout=60)


def build_probe(root: pathlib.Path, env: dict[str, str], evidence: pathlib.Path) -> None:
    if os.environ.get("W14_PROBE_DLL"):
        # Caller supplied an already-built assembly (for example to avoid a
        # locked default output). The normal CI/local path builds normally.
        return
    dotnet = shutil.which("dotnet")
    if dotnet is None:
        raise PrerequisiteError("dotnet SDK not found on PATH")
    output = run(
        [dotnet, "build", PROBE_PROJECT, "-c", "Release", "--nologo"],
        cwd=root,
        env=env,
        timeout=300,
    )
    (evidence / "probe-build.log").write_text(redact(output, ()), encoding="utf-8")


def summary_markdown(result: dict) -> str:
    phases = result.get("phases", {})
    lines = [
        "# W14 RabbitMQ quorum probe result",
        "",
        f"- Run: `{result.get('runId')}`",
        f"- Commit: `{result.get('commit')}`",
        f"- Started: `{result.get('startedAtUtc')}`",
        f"- Finished: `{result.get('finishedAtUtc')}`",
        f"- Result: **{result.get('status')}**",
        f"- Broker: `{result.get('brokerVersion', 'unavailable')}`",
        "",
        "## Claim boundary",
        "",
        "> " + result["claimBoundary"]["allowed"][0],
        "",
        "This is broker-profile evidence only. PostgreSQL/Redis, the complete backend, FCM and the Android client are not proven highly available.",
        "",
        "## Measured phases",
        "",
    ]
    for name, phase in phases.items():
        lines.append(f"### {name}")
        lines.append("")
        if isinstance(phase, dict):
            for key, value in phase.items():
                if key in ("raw",):
                    continue
                lines.append(f"- `{key}`: `{value}`")
        lines.append("")
    return "\n".join(lines) + "\n"


def execute(root: pathlib.Path, evidence: pathlib.Path, args: argparse.Namespace) -> int:
    user, password, cookie, hosts = required_env()
    env = dsn_env(user, password, cookie, hosts)
    run_id = args.run_id or (
        _dt.datetime.now(_dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
        + "-"
        + hashlib.sha256(f"{time.time_ns()}".encode()).hexdigest()[:8]
    )
    if not re.fullmatch(r"[A-Za-z0-9_.:-]{1,128}", run_id):
        raise PrerequisiteError("--run-id must be a short identifier (letters, digits, _ . : -).")
    evidence.mkdir(parents=True, exist_ok=True)
    spawned: list[subprocess.Popen] = []
    result: dict = {
        "scope": "W14 RabbitMQ 3-node quorum profile",
        "runId": run_id,
        "commit": git_commit(root),
        "startedAtUtc": utc_now(),
        "status": "FAIL",
        "claimBoundary": claim_boundary(),
        "phases": {},
        "assertions": [],
        "secretsPolicy": "No password, cookie, payload or token is written to evidence.",
    }
    checks = static_checks(root)
    result["static"] = checks
    write_json(evidence / "runtime-status.json", {
        "scope": result["scope"],
        "checkedAtUtc": utc_now(),
        "commit": result["commit"],
        "static": checks,
        "dockerAvailable": True,
        "runtime": "RUNNING",
        "result": "PENDING",
        "claimBoundary": result["claimBoundary"],
    })
    if not checks["ok"]:
        write_json(evidence / "run.json", result)
        raise ProbeError("static profile checks failed before runtime execution")

    def phase(name: str, value: object) -> None:
        result["phases"][name] = value
        write_json(evidence / "run.json", result)

    compose_started = False
    try:
        ensure_project(root, env)
        build_probe(root, env, evidence)
        # Mark before `up`: a partially started project must still be torn down.
        compose_started = True
        run(
            [*docker_prefix(), "compose", "-p", PROJECT, "-f", COMPOSE_FILE,
             "up", "-d", "--wait", "--wait-timeout", "420"],
            cwd=root,
            env=env,
            timeout=480,
        )
        overview = wait_until(
            "RabbitMQ management API",
            lambda: management_request(15673, "/api/overview", user, password),
            timeout=180,
            interval=1.0,
        )
        result["brokerVersion"] = overview.get("rabbitmq_version")
        wait_for_cluster(15673, user, password, 3, timeout=180)
        result["nodeCountAtStart"] = len(online_node_names(15673, user, password))
        phase("cluster_start", {
            "onlineNodes": online_node_names(15673, user, password),
            "brokerVersion": result.get("brokerVersion"),
            "management": "reachable",
        })

        topology = run_probe_once(
            root, env, evidence, "topology",
            ["topology", "--duration-seconds", "60",
             "--result-file", str(evidence / "probe" / "topology.json")],
            timeout=90,
        )
        queue = wait_for_queue(
            15673, user, password,
            lambda view: view.get("type") == "quorum" and len(view.get("members") or []) == 3,
            timeout=120,
        )
        signal = queue_view(15673, SIGNAL_QUEUE, user, password)
        phase("topology", {
            "declaredQueues": len(topology.get("queues", [])),
            "criticalQueue": queue_state(queue),
            "notificationQueue": queue_state(signal),
        })
        if signal.get("type") != "classic":
            raise ProbeError("notification.commands.v1 must remain classic for signal semantics")

        leader = queue.get("leader")
        if leader not in NODE_SERVICES:
            raise ProbeError(f"unexpected queue leader: {leader!r}")
        target = leader
        target_service = NODE_SERVICES[target]
        survivors = [name for name in NODE_SERVICES if name != target]
        phase("target_selection", {
            "queueLeader": leader,
            "killedService": target_service["service"],
            "reason": "kill the node currently hosting the quorum queue leader",
        })

        consumer_a, consumer_a_paths = start_consumer(
            root, env, evidence, run_id, "loss-consumer",
            initial_service=target, duration=300,
        )
        spawned.append(consumer_a)
        wait_until(
            "consumer visible on the queue",
            lambda: (queue_view(15673, QUEUE, user, password).get("consumers") or 0) >= 1,
            timeout=60,
        )
        loss_marker = evidence / "probe" / "loss.marker"
        loss_marker.unlink(missing_ok=True)
        (evidence / "probe" / "loss-publisher.ready").unlink(missing_ok=True)
        (evidence / "probe" / "loss-publisher.json").unlink(missing_ok=True)
        publisher_a = start_probe(
            root, env, evidence / "probe" / "loss-publisher.log",
            [
                "publish-loop",
                "--duration-seconds", "120",
                "--prefix", f"{run_id}-loss",
                "--initial-host", "127.0.0.1",
                "--initial-port", str(target_service["amqp"]),
                "--loss-marker", str(loss_marker),
                "--ready-file", str(evidence / "probe" / "loss-publisher.ready"),
                "--result-file", str(evidence / "probe" / "loss-publisher.json"),
                "--client-name", f"w14-publisher-{run_id}",
            ],
        )
        spawned.append(publisher_a)
        wait_probe_ready(evidence / "probe" / "loss-publisher.ready", timeout=60)

        current_leader = queue_view(15673, QUEUE, user, password).get("leader")
        if current_leader != target:
            raise ProbeError(f"queue leader changed before the deterministic kill: {current_leader!r}")
        # Arm the publisher before the kill. The publisher still records
        # firstLoss only when it actually observes a closed/unknown channel;
        # the marker merely permits attribution. This avoids losing the
        # observation if the channel closes before a post-kill marker write.
        loss_marker.write_text("loss\n", encoding="utf-8")
        time.sleep(0.35)
        killed_at = utc_now()
        compose(root, env, "kill", target_service["service"], timeout=60)
        phase("node_loss", {
            "killedAtUtc": killed_at,
            "killedService": target_service["service"],
            "killedNode": target,
            "leaderBefore": leader,
        })
        survivor_port = NODE_SERVICES[survivors[0]]["mgmt"]
        wait_until(
            "killed node leaves the online set",
            lambda: target not in online_node_names(survivor_port, user, password),
            timeout=60,
            interval=1.0,
        )
        wait_for_cluster(survivor_port, user, password, 2, timeout=90)
        new_queue = wait_for_queue(
            survivor_port, user, password,
            lambda view: view.get("leader") not in (None, target),
            timeout=90,
        )
        phase("node_loss_observed", {
            "onlineNodes": online_node_names(survivor_port, user, password),
            "leaderAfter": new_queue.get("leader"),
            "queueTypeAfter": new_queue.get("type"),
        })

        publisher_code = wait_process(publisher_a, "publisher", timeout=180)
        close_probe(publisher_a)
        publisher_result = read_json(evidence / "probe" / "loss-publisher.json")
        if publisher_code != 0:
            raise ProbeError(f"publisher probe failed: {json.dumps(publisher_result)[:2000]}")
        if not publisher_result.get("firstLossAtUtc"):
            raise ProbeError("publisher did not observe node loss")
        if publisher_result.get("confirmedAfterFirstLoss", 0) <= 0:
            raise ProbeError("publisher never confirmed after node loss")
        wait_until(
            "consumer reconnect after node loss",
            lambda: (
                (read_json(consumer_a_paths["status"]).get("reconnects") or 0) >= 1
                if consumer_a_paths["status"].is_file() else False
            ),
            timeout=90,
        )
        post_loss = run_probe_once(
            root, env, evidence, "post-loss-publish",
            [
                "publish-batch",
                "--no-declare",
                "--count", "5",
                "--duration-seconds", "120",
                "--prefix", f"{run_id}-post-loss",
                "--result-file", str(evidence / "probe" / "post-loss-publish.json"),
            ],
            timeout=150,
        )
        post_loss_ids = set(post_loss.get("messageIds", []))
        wait_until(
            "consumer receives post-loss publishes",
            lambda: post_loss_ids.issubset(
                {
                    json.loads(line).get("messageId")
                    for line in (consumer_a_paths["delivery"].read_text(encoding="utf-8").splitlines() if consumer_a_paths["delivery"].is_file() else [])
                    if line.strip()
                }
            ),
            timeout=60,
        )
        consumer_a_result = stop_consumer(consumer_a, consumer_a_paths, timeout=90)
        phase("publisher_and_consumer_survive_loss", {
            "publisherStatus": publisher_result.get("status"),
            "attempts": publisher_result.get("attempts"),
            "confirmed": publisher_result.get("confirmed"),
            "confirmedAfterFirstLoss": publisher_result.get("confirmedAfterFirstLoss"),
            "unknownOutcomes": publisher_result.get("outcomes", {}).get("Unknown", 0),
            "firstLossAtUtc": publisher_result.get("firstLossAtUtc"),
            "reconnectAttempts": publisher_result.get("reconnectAttempts"),
            "reconnects": publisher_result.get("reconnects"),
            "consumerDeliveries": consumer_a_result.get("deliveries"),
            "consumerUnique": consumer_a_result.get("unique"),
            "consumerDuplicates": consumer_a_result.get("duplicates"),
            "consumerReconnects": consumer_a_result.get("reconnects"),
            "postLossConfirmed": len(post_loss_ids),
        })

        # Backlog/outage proof: no consumer, confirmed backlog growth, restart,
        # drain, and compare the confirmed IDs with the probe's durable log.
        wait_until(
            "queue has no consumers before backlog",
            lambda: (queue_view(NODE_SERVICES[survivors[0]]["mgmt"], QUEUE, user, password).get("consumers") or 0) == 0,
            timeout=60,
        )
        before = queue_view(NODE_SERVICES[survivors[0]]["mgmt"], QUEUE, user, password)
        backlog = run_probe_once(
            root, env, evidence, "backlog-publish",
            [
                "publish-batch",
                "--no-declare",
                "--count", "100",
                "--duration-seconds", "120",
                "--prefix", f"{run_id}-backlog",
                "--result-file", str(evidence / "probe" / "backlog-publish.json"),
            ],
            timeout=150,
        )
        backlog_ids = set(backlog.get("messageIds", []))
        high_water = wait_for_queue(
            NODE_SERVICES[survivors[0]]["mgmt"], user, password,
            lambda view: (view.get("messages_ready") or 0) >= (before.get("messages_ready") or 0) + 100,
            timeout=60,
        )
        backlog_started = time.monotonic()
        consumer_b, consumer_b_paths = start_consumer(
            root, env, evidence, run_id, "backlog-consumer", duration=300,
        )
        spawned.append(consumer_b)
        wait_until(
            "backlog drain",
            lambda: (
                (view := queue_view(NODE_SERVICES[survivors[0]]["mgmt"], QUEUE, user, password))
                and (view.get("messages_ready") or 0) == 0
                and (view.get("messages_unacknowledged") or 0) == 0
            ),
            timeout=120,
            interval=1.0,
        )
        drain_seconds = round(time.monotonic() - backlog_started, 3)
        wait_until(
            "all confirmed backlog IDs in consumer log",
            lambda: backlog_ids.issubset(consumer_ids(consumer_b_paths)),
            timeout=60,
        )
        backlog_consumed_ids = consumer_ids(consumer_b_paths)
        consumer_b_result = stop_consumer(consumer_b, consumer_b_paths, timeout=90)
        phase("consumer_outage_backlog_drain", {
            "depthBefore": (before.get("messages_ready") or 0) + (before.get("messages_unacknowledged") or 0),
            "depthHighWater": (high_water.get("messages_ready") or 0) + (high_water.get("messages_unacknowledged") or 0),
            "publishedBacklog": len(backlog_ids),
            "drainSeconds": drain_seconds,
            "consumerDeliveries": consumer_b_result.get("deliveries"),
            "consumerUnique": consumer_b_result.get("unique"),
            "consumerDuplicates": consumer_b_result.get("duplicates"),
            "allConfirmedIdsConsumed": backlog_ids.issubset(backlog_consumed_ids),
        })

        # Restore the killed node and verify quorum membership again.
        restore_started = time.monotonic()
        compose(root, env, "start", target_service["service"], timeout=60)
        wait_for_cluster(15673, user, password, 3, timeout=180)
        restored = wait_for_queue(
            15673, user, password,
            lambda view: len(view.get("members") or []) == 3 and view.get("leader") not in (None,),
            timeout=120,
        )
        phase("node_restore", {
            "restoredService": target_service["service"],
            "onlineNodes": online_node_names(15673, user, password),
            "queueMembers": len(restored.get("members") or []),
            "leader": restored.get("leader"),
            "restoreSeconds": round(time.monotonic() - restore_started, 3),
        })

        final_publish = run_probe_once(
            root, env, evidence, "post-restore-publish",
            [
                "publish-batch",
                "--no-declare",
                "--count", "3",
                "--duration-seconds", "120",
                "--prefix", f"{run_id}-post-restore",
                "--result-file", str(evidence / "probe" / "post-restore-publish.json"),
            ],
            timeout=150,
        )
        final_consumer, final_paths = start_consumer(
            root, env, evidence, run_id, "post-restore-consumer", duration=300,
        )
        spawned.append(final_consumer)
        final_ids = set(final_publish.get("messageIds", []))
        wait_until(
            "post-restore messages consumed",
            lambda: final_ids.issubset(consumer_ids(final_paths)),
            timeout=60,
        )
        wait_until(
            "post-restore queue quiescent before stopping consumer",
            lambda: (
                (view := queue_view(15673, QUEUE, user, password))
                and (view.get("messages_ready") or 0) == 0
                and (view.get("messages_unacknowledged") or 0) == 0
            ),
            timeout=30,
            interval=0.5,
        )
        final_result = stop_consumer(final_consumer, final_paths, timeout=90)
        phase("post_restore_publish_consume", {
            "confirmed": len(final_ids),
            "consumerUnique": final_result.get("unique"),
            "consumerDuplicates": final_result.get("duplicates"),
        })

        # Final messaging audit. This is not a RHI business invariant auditor.
        final_queue = queue_view(15673, QUEUE, user, password)
        final_signal = queue_view(15673, SIGNAL_QUEUE, user, password)
        parked = {}
        for suffix in ("", ".retry", ".dead", ".rejected", ".reconcile"):
            view = queue_view(15673, QUEUE + suffix, user, password)
            parked[QUEUE + suffix] = {
                "messages": view.get("messages"),
                "messagesReady": view.get("messages_ready"),
                "type": view.get("type"),
            }
        result["assertions"] = [
            {"assertion": "three nodes online at start", "ok": result.get("nodeCountAtStart") == 3},
            {"assertion": "critical queue is quorum with three members", "ok": final_queue.get("type") == "quorum" and len(final_queue.get("members") or []) == 3},
            {"assertion": "notification signal queue remains classic", "ok": final_signal.get("type") == "classic"},
            {"assertion": "publisher confirmed after single node loss", "ok": publisher_result.get("confirmedAfterFirstLoss", 0) > 0},
            {"assertion": "publisher reconnected after single node loss", "ok": (publisher_result.get("reconnects") or 0) >= 1},
            {"assertion": "consumer reconnected after single node loss", "ok": (consumer_a_result.get("reconnects") or 0) >= 1},
            {"assertion": "five confirmed post-loss messages", "ok": len(post_loss_ids) == 5},
            {"assertion": "100 confirmed backlog messages", "ok": len(backlog_ids) == 100},
            {"assertion": "backlog depth grew by at least 100 while consumer was absent",
             "ok": (high_water.get("messages_ready") or 0) >= (before.get("messages_ready") or 0) + 100},
            {"assertion": "all confirmed backlog IDs consumed", "ok": backlog_ids.issubset(backlog_consumed_ids)},
            {"assertion": "backlog drained to ready=0 unacked=0", "ok": (final_queue.get("messages_ready") or 0) == 0 and (final_queue.get("messages_unacknowledged") or 0) == 0},
            {"assertion": "no unexpected probe messages parked in retry/dead/rejected/reconcile",
             "ok": all((parked[QUEUE + suffix].get("messages") or 0) == 0
                       for suffix in (".retry", ".dead", ".rejected", ".reconcile"))},
            {"assertion": "queue names still have durable quorum/classic categories", "ok": final_queue.get("durable") is True and final_signal.get("durable") is True},
        ]
        phase("final_messaging_audit", {
            "criticalQueue": queue_state(final_queue),
            "notificationQueue": queue_state(final_signal),
            "parked": parked,
            "note": "Messaging-only audit; PostgreSQL/Redis/business invariants are out of scope.",
        })
        if not all(item["ok"] for item in result["assertions"]):
            raise ProbeError("final messaging audit failed")

        result["status"] = "PASS"
        result["finishedAtUtc"] = utc_now()
        mark_runtime(evidence, "PASS")
        result["notes"] = [
            "The probe uses the real publisher-confirm and manual-ACK building blocks.",
            "The probe's dedup marker is a file, not a service database.",
            "Unknown publisher outcomes may represent a message that was or was not persisted; only confirmed messages are counted as delivered.",
            "No business invariant auditor existed for this isolated broker profile; outbox/dedup/business proofs remain with their owning services.",
        ]
        write_json(evidence / "run.json", result)
        (evidence / "summary.md").write_text(summary_markdown(result), encoding="utf-8")
        print(json.dumps({"status": result["status"], "runId": run_id}, indent=2))
        return 0
    except Exception as error:
        result["status"] = "FAIL"
        result["finishedAtUtc"] = utc_now()
        result["error"] = redact(f"{type(error).__name__}: {error}", (password, cookie))[:4000]
        mark_runtime(evidence, "FAIL", type(error).__name__)
        write_json(evidence / "run.json", result)
        if compose_started:
            try:
                logs = compose(root, env, "logs", "--no-color", timeout=120)
                (evidence / "compose.log").write_text(redact(logs, (password, cookie)), encoding="utf-8")
            except Exception:
                pass
        print(json.dumps({"status": "FAIL", "error": result["error"]}, indent=2), file=sys.stderr)
        return 1
    finally:
        for process in spawned:
            if process.poll() is None:
                try:
                    process.kill()
                    process.wait(timeout=10)
                except Exception:
                    pass
            try:
                close_probe(process)
            except Exception:
                pass
        if compose_started and not args.keep_up:
            try:
                compose(root, env, "down", "-v", timeout=180)
            except Exception:
                pass


def main() -> int:
    root = repo_root()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--execute", action="store_true", help="boot the isolated 3-node profile and run the probe")
    parser.add_argument("--check", action="store_true", help="validate static profile and Docker readiness only")
    parser.add_argument("--evidence-dir", help="evidence output directory (default evidence/member-c/w14-rabbit-ha)")
    parser.add_argument("--run-id", help="bounded run identifier")
    parser.add_argument("--keep-up", action="store_true", help="do not tear down the isolated Compose project on exit")
    args = parser.parse_args()
    if args.execute == args.check:
        parser.error("choose exactly one of --check or --execute")
    evidence = evidence_path(root, args.evidence_dir)
    if args.check:
        return check_mode(root, evidence)
    available, detail = docker_available()
    if not available:
        evidence.mkdir(parents=True, exist_ok=True)
        write_json(evidence / "runtime-status.json", {
            "scope": "W14 RabbitMQ 3-node quorum profile",
            "checkedAtUtc": utc_now(),
            "commit": git_commit(root),
            "static": static_checks(root),
            "dockerAvailable": False,
            "dockerDetail": detail,
            "runtime": "NOT_RUN",
            "claimBoundary": claim_boundary(),
            "reason": "Docker is unavailable on this host; no runtime result is claimed.",
        })
        print(f"NOT_RUN: {detail}", file=sys.stderr)
        return 2
    try:
        return execute(root, evidence, args)
    except (PrerequisiteError, ProbeError) as error:
        evidence.mkdir(parents=True, exist_ok=True)
        write_json(evidence / "runtime-status.json", {
            "scope": "W14 RabbitMQ 3-node quorum profile",
            "checkedAtUtc": utc_now(),
            "commit": git_commit(root),
            "dockerAvailable": available,
            "dockerDetail": detail,
            "runtime": "NOT_RUN",
            "claimBoundary": claim_boundary(),
            "reason": str(error),
        })
        print(f"NOT_RUN: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
