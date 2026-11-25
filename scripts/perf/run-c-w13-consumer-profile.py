#!/usr/bin/env python3
"""C-W13 consumer-count profiles, broker metrics and outage/backlog drain.

This is C's experiment support tool, not a performance conclusion. It runs the
real Payment consumer image against real PostgreSQL and RabbitMQ, uses the
frozen profile files for the independent variable (consumer count only), and
writes raw samples plus a duplicate-effect audit. B owns interpretation.

Execution modes
---------------
plan      Validate the frozen profiles and write a run plan. No Docker needed.
scaling   For each profile: preload the backlog, attach N consumers, drain.
backlog   For each profile: publish at the frozen rate with no consumer, then
          attach N consumers and drain.

Only disposable containers named with the `c-w13-exp-` prefix are created.
Credentials are generated per run and are never written to evidence.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import dataclasses
import datetime as dt
import hashlib
import json
import os
import pathlib
import platform
import secrets
import shutil
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

PREFIX = "c-w13-exp"
QUEUE_PREFIX = "payment"
DATASET_SEED = "c-w13"
MANAGEMENT_PORT = 15672
AMQP_PORT = 5672
POSTGRES_DB = "payment_db"
POSTGRES_USER = "payment_app"
ALLOWED_COUNTS = [1, 2, 4]
TEST_PASSWORD = "c-w13-local-only"


def repo_root() -> pathlib.Path:
    return pathlib.Path(__file__).resolve().parents[2]


def utc_now() -> str:
    return dt.datetime.now(dt.timezone.utc).isoformat()


def sha256(path: pathlib.Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(command: list[str], *, check: bool = True, timeout: int | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(command, check=check, capture_output=True, text=True, timeout=timeout)


def docker(*args: str, check: bool = True, timeout: int | None = None) -> subprocess.CompletedProcess[str]:
    return run(["docker", *args], check=check, timeout=timeout)


def docker_available() -> tuple[bool, str]:
    if shutil.which("docker") is None:
        return False, "docker CLI is not on PATH"
    try:
        result = run(["docker", "info", "--format", "{{.ServerVersion}}"], check=False, timeout=20)
    except Exception as error:  # pragma: no cover - environment dependent
        return False, f"docker info failed: {error}"
    if result.returncode != 0:
        detail = (result.stderr or result.stdout).strip().splitlines()
        return False, detail[-1] if detail else "docker daemon unavailable"
    return True, result.stdout.strip()


# ---------------------------------------------------------------------------
# Frozen profile validation
# ---------------------------------------------------------------------------

@dataclasses.dataclass(frozen=True)
class Profile:
    path: pathlib.Path
    data: dict

    @property
    def consumers(self) -> int:
        return int(self.data["consumerCount"])

    @property
    def frozen(self) -> dict:
        return self.data["frozen"]

    @property
    def workload(self) -> dict:
        return self.data["workload"]


def load_profiles(directory: pathlib.Path) -> tuple[dict, list[Profile]]:
    manifest_path = directory / "manifest.json"
    if not manifest_path.is_file():
        raise SystemExit(f"manifest not found: {manifest_path}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    profiles: list[Profile] = []
    for name in manifest["profiles"]:
        path = directory / name
        if not path.is_file():
            raise SystemExit(f"profile not found: {path}")
        profiles.append(Profile(path, json.loads(path.read_text(encoding="utf-8"))))

    counts = sorted(profile.consumers for profile in profiles)
    if counts != ALLOWED_COUNTS:
        raise SystemExit(f"consumer profiles must be exactly {ALLOWED_COUNTS}, got {counts}")
    if manifest["prefetch"] != 4:
        raise SystemExit("prefetch must stay frozen at 4")
    if manifest["topologyVersion"] != "v1":
        raise SystemExit("topology must stay frozen at v1")
    if manifest["retry"] != {"maxAttempts": 3, "delayMilliseconds": 5000}:
        raise SystemExit("retry policy must stay frozen at 3 attempts / 5000 ms")

    baseline_frozen = None
    baseline_workload = None
    for profile in profiles:
        if profile.frozen["prefetch"] != manifest["prefetch"]:
            raise SystemExit(f"{profile.path.name}: prefetch differs from manifest")
        if profile.frozen["topologyVersion"] != manifest["topologyVersion"]:
            raise SystemExit(f"{profile.path.name}: topology version differs from manifest")
        if profile.frozen["retryPolicy"] != manifest["retry"]:
            raise SystemExit(f"{profile.path.name}: retry policy differs from manifest")
        if profile.frozen["queue"] != manifest["queue"]:
            raise SystemExit(f"{profile.path.name}: queue differs from manifest")
        if profile.frozen["exchange"] != manifest["exchange"]:
            raise SystemExit(f"{profile.path.name}: exchange differs from manifest")
        if profile.frozen["routingKey"] != manifest["routingKey"]:
            raise SystemExit(f"{profile.path.name}: routing key differs from manifest")
        if baseline_frozen is None:
            baseline_frozen = profile.frozen
            baseline_workload = profile.workload
        elif profile.frozen != baseline_frozen or profile.workload != baseline_workload:
            raise SystemExit(f"{profile.path.name}: a variable other than consumer count changed")
    return manifest, profiles


def profile_inventory(manifest: dict, profiles: list[Profile]) -> dict:
    return {
        "manifestSha256": sha256(profiles[0].path.parent / "manifest.json"),
        "prefetch": manifest["prefetch"],
        "topologyVersion": manifest["topologyVersion"],
        "retry": manifest["retry"],
        "queue": manifest["queue"],
        "exchange": manifest["exchange"],
        "routingKey": manifest["routingKey"],
        "profiles": [
            {
                "file": profile.path.name,
                "sha256": sha256(profile.path),
                "profileId": profile.data["profileId"],
                "consumerCount": profile.consumers,
                "frozen": profile.frozen,
                "workload": profile.workload,
            }
            for profile in profiles
        ],
    }


# ---------------------------------------------------------------------------
# RabbitMQ management API
# ---------------------------------------------------------------------------

class Rabbit:
    def __init__(self, base_url: str, user: str, password: str):
        self.base_url = base_url.rstrip("/")
        self.auth = "Basic " + __import__("base64").b64encode(
            f"{user}:{password}".encode()).decode()

    def call(self, path: str, method: str = "GET", body: dict | None = None) -> dict:
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(
            self.base_url + path, data=data, method=method,
            headers={"Content-Type": "application/json", "Authorization": self.auth})
        try:
            with urllib.request.urlopen(request, timeout=20) as response:
                payload = response.read()
                return json.loads(payload) if payload else {}
        except urllib.error.HTTPError as error:
            if error.code == 404:
                return {"_missing": True}
            raise

    def queue(self, name: str) -> dict:
        return self.call(f"/api/queues/%2F/{name}")

    def publish(self, exchange: str, routing_key: str, properties: dict, payload: dict) -> bool:
        result = self.call(f"/api/exchanges/%2F/{exchange}/publish", "POST", {
            "properties": properties,
            "routing_key": routing_key,
            "payload": json.dumps(payload),
            "payload_encoding": "string",
        })
        return bool(result.get("routed"))


def queue_snapshot(rabbit: Rabbit, queue: str) -> dict:
    main = rabbit.queue(queue)
    retry = rabbit.queue(queue + ".retry")
    dead = rabbit.queue(queue + ".dead")

    def stats(document: dict) -> dict:
        if document.get("_missing"):
            return {}
        return document.get("message_stats") or {}

    def number(document: dict, key: str) -> int:
        return 0 if document.get("_missing") else int(document.get(key) or 0)

    main_stats = stats(main)
    retry_stats = stats(retry)
    dead_stats = stats(dead)
    return {
        "messages": number(main, "messages"),
        "ready": number(main, "messages_ready"),
        "unacked": number(main, "messages_unacknowledged"),
        "consumers": number(main, "consumers"),
        "consumerUtilisation": None if main.get("_missing") else main.get("consumer_utilisation"),
        "publish": int(main_stats.get("publish") or 0),
        "deliverGet": int(main_stats.get("deliver_get") or 0),
        "ack": int(main_stats.get("ack") or 0),
        "redeliverGet": int(main_stats.get("redeliver_get") or 0),
        "retryDepth": number(retry, "messages"),
        "retryPublish": int(retry_stats.get("publish") or 0),
        "dlqDepth": number(dead, "messages"),
        "dlqPublish": int(dead_stats.get("publish") or 0),
    }


def queue_topology(rabbit: Rabbit, queue: str) -> dict:
    """Runtime evidence that the measured stream kept the frozen v1 shape."""
    main = rabbit.queue(queue)
    retry = rabbit.queue(queue + ".retry")
    dead = rabbit.queue(queue + ".dead")

    def view(document: dict) -> dict:
        if document.get("_missing"):
            return {"missing": True}
        return {
            "type": document.get("type"),
            "durable": document.get("durable"),
            "autoDelete": document.get("auto_delete"),
            "arguments": document.get("arguments"),
        }

    return {"queue": view(main), "retry": view(retry), "dead": view(dead)}


def wait_for(description: str, predicate, timeout_seconds: float, interval: float = 0.5):
    deadline = time.monotonic() + timeout_seconds
    last = None
    while time.monotonic() < deadline:
        last = predicate()
        if last:
            return last
        time.sleep(interval)
    raise TimeoutError(f"timed out waiting for {description}; last observation: {last}")


# ---------------------------------------------------------------------------
# Disposable stack
# ---------------------------------------------------------------------------

class Stack:
    def __init__(self, run_id: str, postgres_image: str, rabbit_image: str):
        safe = "".join(c for c in run_id.lower() if c.isalnum() or c in "-")[-24:]
        self.safe_run_id = safe or "run"
        self.network = f"{PREFIX}-net-{safe}"
        self.postgres = f"{PREFIX}-pg-{safe}"
        self.rabbit = f"{PREFIX}-rabbit-{safe}"
        self.postgres_image = postgres_image
        self.rabbit_image = rabbit_image
        self.run_id = run_id
        self.rabbit_password = secrets.token_urlsafe(24)
        self.management_port = 0
        self.rabbit_api: Rabbit | None = None

    def start(self) -> None:
        self.stop()
        docker("network", "create", self.network, check=False)
        docker("run", "-d", "--name", self.postgres, "--network", self.network,
               "-e", f"POSTGRES_USER={POSTGRES_USER}",
               "-e", f"POSTGRES_PASSWORD={TEST_PASSWORD}",
               "-e", f"POSTGRES_DB={POSTGRES_DB}",
               self.postgres_image)
        docker("run", "-d", "--name", self.rabbit, "--network", self.network,
               "-p", "127.0.0.1::15672", "-p", "127.0.0.1::5672",
               "-e", "RABBITMQ_DEFAULT_USER=ride",
               "-e", f"RABBITMQ_DEFAULT_PASS={self.rabbit_password}",
               self.rabbit_image)

        def postgres_ready() -> bool:
            return docker("exec", self.postgres, "pg_isready", "-U", POSTGRES_USER,
                          "-d", POSTGRES_DB, check=False).returncode == 0

        wait_for("PostgreSQL readiness", postgres_ready, 120)

        def mapped_port() -> bool:
            result = docker("port", self.rabbit, "15672/tcp", check=False)
            if result.returncode != 0:
                return False
            text = result.stdout.strip().splitlines()[0] if result.stdout.strip() else ""
            if ":" not in text:
                return False
            self.management_port = int(text.rsplit(":", 1)[1])
            return True

        wait_for("RabbitMQ management port", mapped_port, 90)
        self.rabbit_api = Rabbit(f"http://127.0.0.1:{self.management_port}", "ride", self.rabbit_password)
        wait_for("RabbitMQ management API", lambda: self._rabbit_ready(), 120)

    def _rabbit_ready(self) -> bool:
        try:
            self.rabbit_api.call("/api/overview")
            return True
        except Exception:
            return False

    def psql(self, sql: str) -> str:
        result = docker("exec", self.postgres, "psql", "-U", POSTGRES_USER, "-d", POSTGRES_DB,
                        "-t", "-A", "-v", "ON_ERROR_STOP=1", "-c", sql)
        return result.stdout.strip()

    def start_migration(self, image: str) -> None:
        name = f"{PREFIX}-migrate-{self.safe_run_id}"
        docker("rm", "-f", name, check=False)
        docker("run", "-d", "--name", name, "--network", self.network,
               "-e", "ASPNETCORE_ENVIRONMENT=Development",
               "-e", "Messaging__Enabled=true",
               "-e", f"ConnectionStrings__Payment={self.connection_string()}",
               "-e", f"Messaging__Host={self.rabbit}",
               "-e", f"Messaging__Port={AMQP_PORT}",
               "-e", "Messaging__VirtualHost=/",
               "-e", "Messaging__Username=ride",
               "-e", f"Messaging__Password={self.rabbit_password}",
               "-e", "Logging__LogLevel__Default=Warning",
               image)
        wait_for("Payment schema", lambda: self.psql(
            "SELECT to_regclass('public.payment_operations') IS NOT NULL") == "t", 120)
        # The worker declares the v1 topology after the schema. Keep the
        # bootstrap container alive until the command queue exists; otherwise a
        # publish to an undeclared exchange is unroutable.
        wait_for("v1 payment topology", lambda: not (self.rabbit_api.queue(
            "payment.commands.v1").get("_missing")), 120)
        docker("rm", "-f", name, check=False)

    def connection_string(self) -> str:
        return f"Host={self.postgres};Database={POSTGRES_DB};Username={POSTGRES_USER};Password={TEST_PASSWORD}"

    def start_consumers(self, image: str, count: int) -> list[str]:
        names = []
        for index in range(1, count + 1):
            name = f"{PREFIX}-pay-{self.safe_run_id}-{index}"
            docker("rm", "-f", name, check=False)
            docker("run", "-d", "--name", name, "--network", self.network,
                   "-e", "ASPNETCORE_ENVIRONMENT=Development",
                   "-e", "Messaging__Enabled=true",
                   "-e", f"ConnectionStrings__Payment={self.connection_string()}",
                   "-e", f"Messaging__Host={self.rabbit}",
                   "-e", f"Messaging__Port={AMQP_PORT}",
                   "-e", "Messaging__VirtualHost=/",
                   "-e", "Messaging__Username=ride",
                   "-e", f"Messaging__Password={self.rabbit_password}",
                   "-e", "Logging__LogLevel__Default=Warning",
                   image)
            names.append(name)
        return names

    def stop(self) -> None:
        containers = [self.postgres, self.rabbit,
                      f"{PREFIX}-migrate-{self.safe_run_id}"]
        containers += [f"{PREFIX}-pay-{self.safe_run_id}-{index}" for index in range(1, 9)]
        docker("rm", "-f", *containers, check=False)
        docker("network", "rm", self.network, check=False)


# ---------------------------------------------------------------------------
# Load and duplicate-effect audit
# ---------------------------------------------------------------------------

def payment_message(sequence: int) -> tuple[str, dict]:
    trip_id = str(uuid.uuid5(uuid.NAMESPACE_URL, f"{DATASET_SEED}/{sequence}"))
    message_id = str(uuid.uuid4())
    operation_key = f"c-w13-auth-{DATASET_SEED}-{sequence}-{message_id[:8]}"
    envelope = {
        "messageId": message_id,
        "messageType": "AuthorizePayment",
        "schemaVersion": 1,
        "occurredAt": utc_now(),
        "correlationId": "c-w13-experiment",
        "causationId": "create-ride",
        "aggregateId": trip_id,
        "aggregateVersion": 1,
        "payload": {
            "tripId": trip_id,
            "operationKey": operation_key,
            "amountMinor": 185000,
            "currency": "VND",
        },
    }
    return message_id, envelope


def publish_batch(rabbit: Rabbit, manifest: dict, count: int, concurrency: int) -> dict:
    started = time.monotonic()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        futures = [pool.submit(_publish_one, rabbit, manifest, index) for index in range(count)]
        results = [future.result() for future in futures]
    return {
        "requested": count,
        "routed": sum(1 for value in results if value),
        "elapsedSeconds": time.monotonic() - started,
    }


def _publish_one(rabbit: Rabbit, manifest: dict, index: int) -> bool:
    message_id, envelope = payment_message(index)
    return rabbit.publish(manifest["exchange"], manifest["routingKey"], {
        "message_id": message_id,
        "delivery_mode": 2,
        "content_type": "application/json",
        "type": "AuthorizePayment",
    }, envelope)


def publish_at_rate(rabbit: Rabbit, manifest: dict, rate: int, seconds: int) -> dict:
    total = rate * seconds
    started = time.monotonic()
    routed = 0
    for index in range(total):
        target = started + index / rate
        delay = target - time.monotonic()
        if delay > 0:
            time.sleep(delay)
        if _publish_one(rabbit, manifest, 100_000 + index):
            routed += 1
    return {"requested": total, "routed": routed, "elapsedSeconds": time.monotonic() - started}


def reset_payment(stack: Stack, rabbit: Rabbit, queue: str) -> None:
    rabbit.call(f"/api/queues/%2F/{queue}/contents", "DELETE")
    for suffix in (".retry", ".dead"):
        try:
            rabbit.call(f"/api/queues/%2F/{queue}{suffix}/contents", "DELETE")
        except Exception:
            pass
    stack.psql("TRUNCATE TABLE payment_events, processed_messages, payment_operations CASCADE")


def payment_audit(stack: Stack, expected: int) -> dict:
    sql = """
    SELECT json_build_object(
      'operations', (SELECT count(*) FROM payment_operations),
      'processedMessages', (SELECT count(*) FROM processed_messages),
      'events', (SELECT count(*) FROM payment_events),
      'providerEffects', (SELECT count(DISTINCT provider_effect_id) FROM payment_operations WHERE provider_effect_id IS NOT NULL),
      'duplicateOperationKeys', (SELECT count(*) FROM (SELECT operation_key FROM payment_operations GROUP BY 1 HAVING count(*) > 1) duplicate_operators),
      'duplicateProcessedMessages', (SELECT count(*) FROM (SELECT message_id FROM processed_messages GROUP BY 1 HAVING count(*) > 1) duplicate_messages),
      'duplicateEffectIds', (SELECT count(*) FROM (SELECT provider_effect_id FROM payment_operations WHERE provider_effect_id IS NOT NULL GROUP BY 1 HAVING count(*) > 1) duplicate_effects),
      'maxEventsPerOperation', (SELECT coalesce(max(event_count), 0) FROM (SELECT count(*) AS event_count FROM payment_events GROUP BY operation_id) per_operation),
      'states', (SELECT coalesce(json_object_agg(state, state_count), '{}'::json) FROM (SELECT state, count(*) AS state_count FROM payment_operations GROUP BY state) state_counts)
    )::text;
    """
    data = json.loads(stack.psql(sql))
    data["expected"] = expected
    expected_states = {"Authorized": expected}
    data["invariants"] = {
        "operationsMatchBacklog": data["operations"] == expected,
        "processedMatchesBacklog": data["processedMessages"] == expected,
        "eventsMatchBacklog": data["events"] == expected,
        "oneProviderEffectPerOperation": data["providerEffects"] == expected,
        "noDuplicateOperationKeys": data["duplicateOperationKeys"] == 0,
        "noDuplicateProcessedMessages": data["duplicateProcessedMessages"] == 0,
        "noDuplicateProviderEffectIds": data["duplicateEffectIds"] == 0,
        "oneEventPerOperation": data["maxEventsPerOperation"] == 1,
        "allAuthorized": data["states"] == expected_states,
    }
    data["pass"] = all(data["invariants"].values())
    return data


def drain(stack: Stack, rabbit: Rabbit, queue: str, expected: int,
          timeout_seconds: float, sample_seconds: float) -> dict:
    started = time.monotonic()
    samples: list[dict] = []
    durable_complete_at: float | None = None
    while time.monotonic() - started < timeout_seconds:
        stats = queue_snapshot(rabbit, queue)
        audit = payment_audit(stack, expected)
        elapsed = time.monotonic() - started
        samples.append({
            "t": round(elapsed, 3),
            **stats,
            "operations": audit["operations"],
            "processedMessages": audit["processedMessages"],
            "events": audit["events"],
        })
        if durable_complete_at is None and audit["operations"] >= expected:
            # RabbitMQ management counters are sampled on an interval; the
            # durable effect count is the authoritative completion signal.
            durable_complete_at = elapsed
        if durable_complete_at is not None and stats["ready"] == 0 and stats["unacked"] == 0:
            return {
                "drainSeconds": elapsed,
                "durableDrainSeconds": durable_complete_at,
                "queueSettleSeconds": elapsed - durable_complete_at,
                "timedOut": False,
                "queueSettled": True,
                "samples": samples,
                "finalAudit": audit,
            }
        time.sleep(sample_seconds)
    return {
        "drainSeconds": None,
        "durableDrainSeconds": durable_complete_at,
        "queueSettleSeconds": None,
        "timedOut": True,
        "queueSettled": False,
        "samples": samples,
        "finalAudit": payment_audit(stack, expected),
    }


def summarise(start: dict, end: dict, elapsed: float, audit: dict, samples: list[dict],
              durable_elapsed: float | None) -> dict:
    deltas = {key: end[key] - start[key] for key in (
        "publish", "deliverGet", "ack", "redeliverGet", "retryPublish", "dlqPublish")}
    utilisation = [sample["consumerUtilisation"] for sample in samples
                   if sample.get("consumerUtilisation") is not None]
    durable = durable_elapsed or elapsed
    return {
        "elapsedSeconds": elapsed,
        "durableDrainSeconds": durable_elapsed,
        "queueSettleSeconds": elapsed - durable if durable_elapsed is not None else None,
        "ackDelta": deltas["ack"],
        "redeliveryDelta": deltas["redeliverGet"],
        "retryDelta": deltas["retryPublish"],
        "dlqDelta": deltas["dlqPublish"],
        "publishDelta": deltas["publish"],
        "observedDurableProcessingRate": audit["expected"] / durable if durable > 0 else None,
        "consumerUtilisationMax": max(utilisation) if utilisation else None,
        "consumerUtilisationAtEnd": end["consumerUtilisation"],
        "retryQueueDepth": end["retryDepth"],
        "dlqDepth": end["dlqDepth"],
        "duplicateBusinessEffects": (audit["operations"] - audit["expected"]
                                     if audit["operations"] > audit["expected"] else 0),
        "invariantsPass": audit["pass"],
    }


# ---------------------------------------------------------------------------
# Metadata
# ---------------------------------------------------------------------------

def git_value(*args: str) -> str:
    root = repo_root()
    result = run(["git", "-c", f"safe.directory={root}", *args], check=False)
    return result.stdout.strip() if result.returncode == 0 else ""


def metadata(manifest: dict, profiles: list[Profile], stack: Stack | None) -> dict:
    root = repo_root()
    git = git_value("rev-parse", "HEAD") or os.environ.get("C_W13_COMMIT", "")
    branch = git_value("branch", "--show-current") or os.environ.get("C_W13_BRANCH", "")
    image_id = None
    if stack is not None:
        image_id = docker("image", "inspect", "--format", "{{.Id}}", os.environ.get(
            "C_W13_PAYMENT_IMAGE", ""), check=False).stdout.strip() or None
    return {
        "experiment": "C-W13 consumer profiles / broker metrics / backlog drain",
        "status": "planned" if stack is None else "measured",
        "commit": git,
        "branch": branch,
        "worktree": str(root),
        "timestampUtc": utc_now(),
        "python": sys.version.split()[0],
        "platform": platform.platform(),
        "processor": platform.processor(),
        "cpuCount": os.cpu_count(),
        "hostname": socket.gethostname(),
        "dockerImageId": image_id,
        "profiles": profile_inventory(manifest, profiles),
        "credentials": "generated per run; intentionally omitted from evidence",
    }


# ---------------------------------------------------------------------------
# Modes
# ---------------------------------------------------------------------------

def write_json(path: pathlib.Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")


def capture_consumer_logs(output: pathlib.Path, label: str, names: list[str]) -> list[str]:
    logs_dir = output / "logs"
    logs_dir.mkdir(parents=True, exist_ok=True)
    captured = []
    for name in names:
        result = docker("logs", "--timestamps", name, check=False)
        path = logs_dir / f"{label}-{name.rsplit('-', 1)[-1]}.log"
        text = (result.stdout or "") + (result.stderr or "")
        path.write_text(text, encoding="utf-8")
        captured.append(str(path.relative_to(output)).replace("\\", "/"))
    return captured


def run_scaling(stack: Stack, manifest: dict, profiles: list[Profile], output: pathlib.Path,
                timeout_seconds: float, sample_seconds: float, image: str) -> list[dict]:
    results = []
    queue = manifest["queue"]
    for profile in profiles:
        expected = int(profile.workload["backlogMessages"])
        reset_payment(stack, stack.rabbit_api, queue)
        baseline = queue_snapshot(stack.rabbit_api, queue)
        publication = publish_batch(stack.rabbit_api, manifest, expected,
                                    int(profile.workload["publisherConcurrency"]))
        if publication["routed"] != expected:
            raise RuntimeError(f"broker routed {publication['routed']} of {expected} backlog messages")
        backlog = wait_for("preloaded backlog", lambda: (
            lambda snapshot: snapshot if snapshot["messages"] >= expected else None
        )(queue_snapshot(stack.rabbit_api, queue)), 180)
        names = stack.start_consumers(image, profile.consumers)
        wait_for("consumer attach", lambda: queue_snapshot(
            stack.rabbit_api, queue)["consumers"] >= profile.consumers, 120)
        started_at = time.monotonic()
        drain_result = drain(stack, stack.rabbit_api, queue, expected, timeout_seconds, sample_seconds)
        elapsed = time.monotonic() - started_at
        end = queue_snapshot(stack.rabbit_api, queue)
        audit = drain_result["finalAudit"]
        summary = summarise(baseline, end, elapsed, audit, drain_result["samples"],
                            drain_result["durableDrainSeconds"])
        record = {
            "experiment": "C-W13-consumer-scaling",
            "profile": profile.data,
            "evidenceLevel": "real Payment consumer + PostgreSQL + RabbitMQ",
            "publication": publication,
            "backlogObserved": backlog,
            "consumerContainers": names,
            "frozenRuntime": {
                "prefetch": profile.frozen["prefetch"],
                "topologyVersion": profile.frozen["topologyVersion"],
                "broker": queue_topology(stack.rabbit_api, queue),
            },
            "consumerLogs": capture_consumer_logs(output, f"consumers-{profile.consumers}", names),
            "drain": drain_result,
            "summary": summary,
            "metadata": metadata(manifest, profiles, stack),
        }
        write_json(output / f"consumers-{profile.consumers}.json", record)
        results.append(record)
        # Stop only this profile's consumers before the next count.
        docker("rm", "-f", *names, check=False)
        wait_for("consumer detach", lambda: queue_snapshot(
            stack.rabbit_api, queue)["consumers"] == 0, 60)
    return results


def run_backlog(stack: Stack, manifest: dict, profiles: list[Profile], output: pathlib.Path,
                timeout_seconds: float, sample_seconds: float, image: str) -> list[dict]:
    results = []
    queue = manifest["queue"]
    for profile in profiles:
        outage = profile.workload["outage"]
        reset_payment(stack, stack.rabbit_api, queue)
        baseline = queue_snapshot(stack.rabbit_api, queue)
        publication = publish_at_rate(stack.rabbit_api, manifest,
                                      int(outage["publishRatePerSecond"]),
                                      int(outage["publishSeconds"]))
        expected = publication["routed"]
        if expected <= 0:
            raise RuntimeError("no outage message was routed; check queue binding")
        backlog = wait_for("observed backlog peak", lambda: (
            lambda snapshot: snapshot if snapshot["messages"] >= expected else None
        )(queue_snapshot(stack.rabbit_api, queue)), 60)
        names = stack.start_consumers(image, profile.consumers)
        wait_for("consumer attach", lambda: queue_snapshot(
            stack.rabbit_api, queue)["consumers"] >= profile.consumers, 120)
        started_at = time.monotonic()
        drain_result = drain(stack, stack.rabbit_api, queue, expected, timeout_seconds, sample_seconds)
        elapsed = time.monotonic() - started_at
        end = queue_snapshot(stack.rabbit_api, queue)
        audit = drain_result["finalAudit"]
        summary = summarise(baseline, end, elapsed, audit, drain_result["samples"],
                            drain_result["durableDrainSeconds"])
        record = {
            "experiment": "C-W13-backlog-drain",
            "profile": profile.data,
            "evidenceLevel": "real Payment consumer + PostgreSQL + RabbitMQ",
            "arrivalRatePerSecond": outage["publishRatePerSecond"],
            "publishSeconds": outage["publishSeconds"],
            "publication": publication,
            "backlogAtConsumerAttach": backlog,
            "consumerContainers": names,
            "frozenRuntime": {
                "prefetch": profile.frozen["prefetch"],
                "topologyVersion": profile.frozen["topologyVersion"],
                "broker": queue_topology(stack.rabbit_api, queue),
            },
            "consumerLogs": capture_consumer_logs(output, f"backlog-consumers-{profile.consumers}", names),
            "drain": drain_result,
            "summary": summary,
            "metadata": metadata(manifest, profiles, stack),
            "notClaimed": "Broker loss/replication is W14; this run removes consumers only.",
        }
        write_json(output / f"backlog-consumers-{profile.consumers}.json", record)
        results.append(record)
        docker("rm", "-f", *names, check=False)
        wait_for("consumer detach", lambda: queue_snapshot(
            stack.rabbit_api, queue)["consumers"] == 0, 60)
    return results


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["plan", "scaling", "backlog"])
    parser.add_argument("--profile-dir", type=pathlib.Path,
                        default=repo_root() / "infra/experiments/w13/consumer-profiles")
    parser.add_argument("--output-dir", type=pathlib.Path, default=None)
    parser.add_argument("--run-id", default=None)
    parser.add_argument("--postgres-image", default="postgres:18.6")
    parser.add_argument("--rabbit-image", default="rabbitmq:4.3.6-management")
    parser.add_argument("--timeout-seconds", type=float, default=600)
    parser.add_argument("--sample-seconds", type=float, default=0.5)
    parser.add_argument("--keep", action="store_true")
    args = parser.parse_args(argv)

    manifest, profiles = load_profiles(args.profile_dir)
    run_id = args.run_id or dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    global DATASET_SEED
    DATASET_SEED = hashlib.sha256(run_id.encode("utf-8")).hexdigest()[:16]
    output = args.output_dir or (repo_root() / "evidence/member-c/w13-experiments/raw" / run_id)

    if args.mode == "plan":
        plan = {
            "status": "planned",
            "runId": run_id,
            "requiresDocker": True,
            "notRun": "This plan validates inputs only. It is not performance evidence.",
            "metadata": metadata(manifest, profiles, None),
            "commands": [
                f"python scripts/perf/run-c-w13-consumer-profile.py scaling --run-id {run_id}",
                f"python scripts/perf/run-c-w13-consumer-profile.py backlog --run-id {run_id}",
            ],
        }
        write_json(output / "plan.json", plan)
        print(json.dumps(plan, indent=2))
        return 0

    image = os.environ.get("C_W13_PAYMENT_IMAGE")
    if not image:
        print("C_W13_PAYMENT_IMAGE must name the built Payment image.", file=sys.stderr)
        return 2
    available, detail = docker_available()
    if not available:
        write_json(output / "not-run.json", {
            "status": "NOT_EXECUTED",
            "mode": args.mode,
            "runId": run_id,
            "reason": detail,
            "requirements": ["Docker daemon", "Payment image", "PostgreSQL image", "RabbitMQ management image"],
            "metadata": metadata(manifest, profiles, None),
        })
        print(f"NOT_EXECUTED: {detail}", file=sys.stderr)
        return 2

    stack = Stack(run_id, args.postgres_image, args.rabbit_image)
    try:
        # A successful run must not leave a stale failure marker from an earlier attempt.
        for stale in ("run-failure.json", "not-run.json"):
            try:
                (output / stale).unlink()
            except FileNotFoundError:
                pass
        stack.start()
        stack.start_migration(image)
        if args.mode == "scaling":
            records = run_scaling(stack, manifest, profiles, output, args.timeout_seconds,
                                  args.sample_seconds, image)
        else:
            records = run_backlog(stack, manifest, profiles, output, args.timeout_seconds,
                                  args.sample_seconds, image)
        write_json(output / "run-metadata.json", {
            "runId": run_id,
            "mode": args.mode,
            "status": "COMPLETED_MEASUREMENT_NOT_INTERPRETED",
            "metadata": metadata(manifest, profiles, stack),
            "records": [
                {"profileId": record["profile"]["profileId"],
                 "consumers": record["profile"]["consumerCount"],
                 "drainSeconds": record["drain"]["drainSeconds"],
                 "durableDrainSeconds": record["drain"]["durableDrainSeconds"],
                 "queueSettleSeconds": record["drain"]["queueSettleSeconds"],
                 "invariantsPass": record["summary"]["invariantsPass"]}
                for record in records
            ],
            "interpretationOwner": "B (performance conclusion); C supplies raw data only.",
        })
        return 0 if all(record["summary"]["invariantsPass"] and not record["drain"]["timedOut"]
                        for record in records) else 1
    except Exception as error:
        write_json(output / "run-failure.json", {
            "status": "FAILED",
            "mode": args.mode,
            "runId": run_id,
            "error": type(error).__name__ + ": " + str(error),
            "metadata": metadata(manifest, profiles, stack),
        })
        print(f"FAILED: {type(error).__name__}: {error}", file=sys.stderr)
        return 1
    finally:
        if not args.keep:
            stack.stop()
        else:
            print(f"Kept containers on network {stack.network} (run {run_id}).")


if __name__ == "__main__":
    sys.exit(main())
