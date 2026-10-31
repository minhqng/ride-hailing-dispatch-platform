#!/usr/bin/env python3
"""B-W13-05/06: real RabbitMQ consumer scaling and backlog recovery.

The consumer is the production Matching ordinary-intake worker (B-owned) over
real PostgreSQL and RabbitMQ. This is deliberately not a mocked consumer.
The canonical C-owned Payment/Notification consumer topology is a separate
team dependency; results here are labeled B-owned intake measurements.

Run from the Windows host with Docker Desktop running. All resources are
ephemeral and removed at the end unless KEEP=1.
"""
from __future__ import annotations

import base64
import importlib.util
import sys
import concurrent.futures
import datetime as dt
import json
import os
import pathlib
import secrets
import shutil
import subprocess
import threading
import time
import urllib.request
import uuid

EV_ROOT = pathlib.Path(__file__).resolve().parents[1]
_gate_spec = importlib.util.spec_from_file_location("benchmark_gates", pathlib.Path(__file__).with_name("benchmark-gates.py"))
_gates = importlib.util.module_from_spec(_gate_spec)
_gate_spec.loader.exec_module(_gates)
RUN_ID = os.environ.get("RUN_ID", "repair-run1")
SCALE_DIR = EV_ROOT / "corrected-consumer-results" / RUN_ID / "consumer-scaling"
BACKLOG_DIR = EV_ROOT / "corrected-consumer-results" / RUN_ID / "backlog-recovery"
CONTROL_DIR = EV_ROOT / "redelivery-positive-control" / RUN_ID
for output in (SCALE_DIR, CONTROL_DIR, BACKLOG_DIR):
    if output.exists() and any(output.iterdir()):
        raise FileExistsError(f"Refusing to overwrite retained evidence: {output}")
    output.mkdir(parents=True, exist_ok=True)

IMAGE = os.environ.get("MATCHING_IMAGE", "b-repair-matching:w12")
NET = "b-repair-cons"
PG = "b-repair-cons-pg"
REDIS = "b-repair-cons-redis"
RABBIT = "b-repair-cons-rabbit"
MIGRATE = "b-repair-cons-migrate"
RABBIT_HTTP = "http://127.0.0.1:15683"
PG_PASSWORD = secrets.token_urlsafe(24)
RABBIT_AUTH = base64.b64encode(("ride:" + PG_PASSWORD).encode()).decode()
DB_USER = "matching_app"
DB_NAME = "matching_db"
QUEUE = "matching.intake.v1"
EXCHANGE = "ride.commands.v1"
ROUTING_KEY = "ride.requested"
COMMIT = os.environ.get("W13_COMMIT", "unknown")
KEEP = os.environ.get("KEEP", "0") == "1"
CONSUMERS = [int(value) for value in os.environ.get("CONSUMER_COUNTS", "1 2 4").split()]
BACKLOG = int(os.environ.get("BACKLOG", "2000"))
DRAIN_TIMEOUT = float(os.environ.get("DRAIN_TIMEOUT_SECONDS", "300"))
if DRAIN_TIMEOUT <= 0:
    raise ValueError("DRAIN_TIMEOUT_SECONDS must be positive")
STOP = threading.Event()
OWNED_CONTAINERS: dict[str, str] = {}
OWNED_NETWORK: str | None = None


def run(command: list[str], check: bool = True) -> subprocess.CompletedProcess:
    return subprocess.run(command, check=check, capture_output=True, text=True)


def docker(*args: str, check: bool = True) -> subprocess.CompletedProcess:
    global OWNED_NETWORK
    if args[0] == "rm":
        identities = [OWNED_CONTAINERS[name] for name in args[1:] if name in OWNED_CONTAINERS]
        if not identities:
            return subprocess.CompletedProcess(["docker", *args], 0, "", "")
        return run(["docker", "rm", "-f", *identities], check=check)
    if args[:2] == ("network", "rm"):
        if OWNED_NETWORK is None:
            return subprocess.CompletedProcess(["docker", *args], 0, "", "")
        return run(["docker", "network", "rm", OWNED_NETWORK], check=check)
    result = run(["docker", *args], check=check)
    if result.returncode == 0 and args[0] == "run" and "--name" in args:
        OWNED_CONTAINERS[args[args.index("--name") + 1]] = result.stdout.strip()
    if result.returncode == 0 and args[:2] == ("network", "create"):
        OWNED_NETWORK = result.stdout.strip()
    return result


def psql(sql: str) -> str:
    result = run([
        "docker", "exec", PG, "psql", "-U", DB_USER, "-d", DB_NAME,
        "-t", "-A", "-c", sql,
    ])
    return result.stdout.strip()


def rabbit(path: str, method: str = "GET", body: dict | None = None) -> dict:
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(
        RABBIT_HTTP + path, data=data, method=method,
        headers={"Content-Type": "application/json", "Authorization": "Basic " + RABBIT_AUTH},
    )
    with urllib.request.urlopen(request, timeout=15) as response:
        payload = response.read()
        return json.loads(payload) if payload else {}


def queue_stats(queue: str = QUEUE) -> dict:
    started = time.monotonic()
    data = rabbit(f"/api/queues/%2F/{queue}")
    stats = data.get("message_stats", {}) or {}
    return {
        "messages": data.get("messages"),
        "ready": data.get("messages_ready"),
        "unacked": data.get("messages_unacknowledged"),
        "consumers": data.get("consumers"),
        "redeliver": stats.get("redeliver"),
        "raw": data,
        "sampledAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "pollLatencySeconds": time.monotonic() - started,
        "publish": stats.get("publish"),
    }


def db_counts() -> dict:
    return {
        "inputs": int(psql("SELECT count(*) FROM matching_inputs")),
        "rounds": int(psql("SELECT count(*) FROM matching_rounds")),
        "receipts": int(psql("SELECT count(*) FROM matching_receipts")),
        "cancellations": int(psql("SELECT count(*) FROM matching_cancellations")),
    }


def message() -> tuple[str, dict]:
    trip = str(uuid.uuid4())
    message_id = str(uuid.uuid4())
    envelope = {
        "messageId": message_id,
        "messageType": "RideRequested",
        "schemaVersion": 1,
        "occurredAt": dt.datetime.now(dt.timezone.utc).isoformat(),
        "correlationId": "perf-consumer",
        "causationId": "create-ride",
        "aggregateId": trip,
        "aggregateVersion": 1,
        "payload": {
            "tripId": trip,
            "matchingRound": 0,
            "pickupLatitude": 10.762,
            "pickupLongitude": 106.682,
        },
    }
    return message_id, envelope


def publish_one() -> bool:
    message_id, envelope = message()
    body = {
        "properties": {
            "message_id": message_id,
            "delivery_mode": 2,
            "content_type": "application/json",
            "type": "RideRequested",
        },
        "routing_key": ROUTING_KEY,
        "payload": json.dumps(envelope),
        "payload_encoding": "string",
    }
    result = rabbit(f"/api/exchanges/%2F/{EXCHANGE}/publish", "POST", body)
    return bool(result.get("routed"))


def publish_batch(count: int, concurrency: int = 16) -> dict:
    started = time.monotonic()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        results = list(pool.map(lambda _: publish_one(), range(count)))
    return {
        "requested": count,
        "routed": sum(1 for value in results if value),
        "elapsed_seconds": time.monotonic() - started,
    }


def wait_for_no_consumers(timeout_seconds: int = 30) -> None:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        if queue_stats()["consumers"] == 0:
            return
        time.sleep(0.5)
    raise RuntimeError(f"consumers still attached: {queue_stats()}")


def wait_for_backlog(expected: int, timeout_seconds: int = 120) -> dict:
    # RabbitMQ management statistics lag publishing; wait until the durable
    # queue depth reflects the full batch before starting consumers.
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        stats = queue_stats()
        if isinstance(stats["messages"], int) and stats["messages"] >= expected:
            return stats
        time.sleep(0.5)
    raise _gates.MeasurementError("NOT_MEASURED: complete backlog did not become observable")


def publish_at_rate(rate: int, seconds: int, out: dict) -> None:
    total = rate * seconds
    started = time.monotonic()
    routed = 0
    for index in range(total):
        if STOP.is_set():
            break
        target = started + index / rate
        delay = target - time.monotonic()
        if delay > 0:
            time.sleep(delay)
        if publish_one():
            routed += 1
            out["routed_so_far"] = routed
    out["published"] = total
    out["routed"] = routed
    out["elapsed_seconds"] = time.monotonic() - started


def start_consumers(count: int) -> tuple[list[str], float]:
    started_at = time.monotonic()
    names = []
    env = consumer_env(migrate=False)
    for index in range(1, count + 1):
        name = f"b-repair-cons-m{index}"
        docker("rm", "-f", name, check=False)
        arguments = ["run", "-d", "--name", name, "--network", NET,
                     "--log-driver=json-file", "--log-opt", "max-size=10m"]
        for key, value in env.items():
            arguments += ["-e", f"{key}={value}"]
        arguments.append(IMAGE)
        docker(*arguments)
        names.append(name)
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        observed = queue_stats()["consumers"]
        if isinstance(observed, int) and observed >= count:
            return names, started_at
        time.sleep(0.5)
    raise RuntimeError(f"consumers did not attach: {queue_stats()}")


def stop_consumers() -> None:
    names = [f"b-repair-cons-m{index}" for index in range(1, 9)]
    docker("rm", "-f", *names, check=False)
    time.sleep(1)
    wait_for_no_consumers()


def consumer_env(migrate: bool) -> dict:
    env = {
        "ASPNETCORE_ENVIRONMENT": "Development",
        "ConnectionStrings__MatchingDatabase": f"Host={PG};Database={DB_NAME};Username={DB_USER};Password={PG_PASSWORD}",
        "Messaging__Enabled": "true",
        "Messaging__Host": RABBIT,
        "Messaging__Username": "ride",
        "Messaging__Password": PG_PASSWORD,
        "Matching__Ordinary__Enabled": "true",
        "Matching__Ordinary__PollMilliseconds": "2000",
        "CandidateStartAuthority__BaseUrl": "http://127.0.0.1:1",
        "CandidateStartAuthority__BearerToken": "dummy-token-value",
        "DriverReservationAuthority__BaseUrl": "http://127.0.0.1:1",
        "DriverReservationAuthority__BearerToken": "dummy-token-value",
        "DatabaseMigrate__OnStartup": "true" if migrate else "false",
        "REDIS_HOST": REDIS,
        "Logging__LogLevel__Default": "Warning",
        "Logging__LogLevel__Microsoft.EntityFrameworkCore": "Warning",
    }
    return env


def reset_state() -> None:
    stop_consumers()
    rabbit(f"/api/queues/%2F/{QUEUE}/contents", "DELETE")
    psql("""
DO $$
DECLARE t record;
BEGIN
  FOR t IN SELECT tablename FROM pg_tables
           WHERE schemaname = 'public' AND tablename <> '__EFMigrationsHistory'
  LOOP
    EXECUTE format('TRUNCATE TABLE public.%I CASCADE', t.tablename);
  END LOOP;
END $$;
""")
    time.sleep(0.5)


def sampler(names: list[str], path: pathlib.Path, db_path: pathlib.Path) -> threading.Thread:
    def loop() -> None:
        with path.open("w", encoding="utf-8") as resources, db_path.open("w", encoding="utf-8") as connections:
            resources.write("timestamp_utc,container,cpu_percent,memory\n")
            connections.write("timestamp_utc,db_connections\n")
            while not STOP.is_set():
                stamp = dt.datetime.now(dt.timezone.utc).isoformat()
                try:
                    stats = run(["docker", "stats", "--no-stream", "--format",
                                 "{{.Name}},{{.CPUPerc}},{{.MemUsage}}", *names]).stdout
                    for line in stats.splitlines():
                        if line.strip():
                            resources.write(stamp + "," + line.strip() + "\n")
                            resources.flush()
                except Exception:
                    pass
                try:
                    count = psql("SELECT count(*) FROM pg_stat_activity WHERE datname='matching_db'")
                    connections.write(f"{stamp},{count}\n")
                    connections.flush()
                except Exception:
                    pass
                time.sleep(1)
    STOP.clear()
    thread = threading.Thread(target=loop, daemon=True)
    thread.start()
    return thread


def drain(expected: int, timeout_seconds: float = DRAIN_TIMEOUT) -> dict:
    started = time.monotonic()
    samples = []
    while time.monotonic() - started < timeout_seconds:
        stats = queue_stats()
        counts = db_counts()
        samples.append({
            "t": round(time.monotonic() - started, 3),
            "ready": stats["ready"],
            "unacked": stats["unacked"],
            "consumers": stats["consumers"],
            "inputs": counts["inputs"],
        })
        if stats["ready"] == 0 and stats["unacked"] == 0 and counts["inputs"] >= expected:
            return {"drain_seconds": time.monotonic() - started, "samples": samples, "counts": counts}
        time.sleep(0.25)
    return {"drain_seconds": None, "samples": samples, "counts": db_counts(), "timed_out": True}


def metadata() -> dict:
    try:
        commit = subprocess.run(["git", "rev-parse", "HEAD"], cwd=EV_ROOT.parents[1],
                                capture_output=True, text=True, check=False).stdout.strip() or COMMIT
    except Exception:
        commit = COMMIT
    return {
        "commit": commit,
        "image": IMAGE,
        "runtime": "python " + ".".join(map(str, __import__("sys").version_info[:3])),
        "os": os.name,
        "processor_count": os.cpu_count(),
        "postgres": run(["docker", "exec", PG, "psql", "-U", DB_USER, "-d", DB_NAME, "-t", "-A",
                         "-c", "SELECT version()"]).stdout.strip(),
        "rabbitmq": run(["docker", "exec", RABBIT, "rabbitmq-diagnostics", "-q", "version"]).stdout.strip(),
        "redis": run(["docker", "exec", REDIS, "redis-server", "--version"]).stdout.strip(),
    }


class InvariantFailure(AssertionError):
    pass


def wait_snapshot(predicate, queue: str = QUEUE, timeout: float = 30) -> dict:
    started = time.monotonic()
    samples = []
    while time.monotonic() - started < timeout:
        sample = queue_stats(queue)
        samples.append(sample)
        if predicate(sample):
            sample["settlingSeconds"] = time.monotonic() - started
            return sample
        time.sleep(0.25)
    path = CONTROL_DIR / f"settling-timeout-{uuid.uuid4().hex}.json"
    path.write_text(json.dumps(samples, indent=2) + "\n", encoding="utf8")
    raise _gates.MeasurementError(f"NOT_MEASURED: management counters did not settle; {path}")


def take(queue: str, requeue: bool) -> dict:
    replies = rabbit(f"/api/queues/%2F/{queue}/get", "POST", {
        "count": 1, "ackmode": "ack_requeue_true" if requeue else "ack_requeue_false",
        "encoding": "auto", "truncate": 10000,
    })
    if len(replies) != 1:
        raise InvariantFailure("Expected one actual broker delivery")
    return replies[0]


def publish_control(queue: str, payload: str) -> None:
    result = rabbit("/api/exchanges/%2F/amq.default/publish", "POST", {
        "properties": {"delivery_mode": 2}, "routing_key": queue,
        "payload": payload, "payload_encoding": "string",
    })
    if result.get("routed") is not True:
        raise InvariantFailure("Control message was not routed")


def positive_control() -> None:
    queue = "repair-redelivery-" + uuid.uuid4().hex
    rabbit(f"/api/queues/%2F/{queue}", "PUT", {
        "durable": True, "auto_delete": False, "arguments": {"x-queue-type": "classic"},
    })
    record = {"queue": queue, "evidenceLevel": "REAL_RABBITMQ"}
    try:
        # An ordinary delivery initializes the broker's real counters. Missing
        # counter data is never replaced by an assumed zero baseline.
        publish_control(queue, "ordinary-" + uuid.uuid4().hex)
        ordinary = take(queue, False)
        baseline = wait_snapshot(lambda s: isinstance(s["redeliver"], int), queue)
        if ordinary["redelivered"] or baseline["redeliver"] != 0:
            raise InvariantFailure("Ordinary no-redelivery control failed")
        publish_control(queue, "unique-requeued-" + uuid.uuid4().hex)
        first = take(queue, True)
        second = take(queue, False)
        end = wait_snapshot(lambda s: isinstance(s["redeliver"], int) and
                            s["redeliver"] > baseline["redeliver"], queue)
        if first["redelivered"] or second["redelivered"] is not True:
            raise InvariantFailure("Actual delivered flags did not prove redelivery")
        record.update({"firstDelivery": first, "secondDelivery": second,
                       "ordinaryNoRedelivery": True, "baseline": baseline, "end": end,
                       "correctedCounterDelta": end["redeliver"] - baseline["redeliver"],
                       "legacyBrokenLookup": end["raw"]["message_stats"].get("redeliver_get", 0),
                       "status": "PASS"})
    finally:
        rabbit(f"/api/queues/%2F/{queue}", "DELETE")
        record["queueDeleted"] = True
        (CONTROL_DIR / "broker-control.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf8")


def prime_queue_measurement() -> None:
    publish_control(QUEUE, "measurement-warmup-" + uuid.uuid4().hex)
    delivery = take(QUEUE, False)
    sample = wait_snapshot(lambda s: isinstance(s["redeliver"], int) and s["messages"] == 0)
    (CONTROL_DIR / "intake-counter-warmup.json").write_text(json.dumps({
        "purpose": "Initialize real queue counters before benchmark baseline; no business consumer attached",
        "redelivered": delivery["redelivered"], "snapshot": sample,
    }, indent=2) + "\n", encoding="utf8")


def settled_queue(baseline: dict, expected_acks: int) -> dict:
    previous_acks = baseline["raw"].get("message_stats", {}).get("ack")
    _gates.count(previous_acks, "baseline.ack")
    return wait_snapshot(lambda s: isinstance(s["redeliver"], int) and
                         s["raw"].get("message_stats", {}).get("ack", -1) >= previous_acks + expected_acks and
                         s["messages"] == 0 and s["ready"] == 0 and s["unacked"] == 0)


def redelivery_measurement(baseline: dict, end: dict) -> dict:
    before = _gates.count(baseline["redeliver"], "redelivery.baseline")
    after = _gates.count(end["redeliver"], "redelivery.end")
    return {"scope": "queue-cumulative-counter", "baseline": before, "end": after,
            "delta": after - before, "field": "message_stats.redeliver"}


def enforce_record(record: dict, audit_path: pathlib.Path) -> None:
    errors = _gates.consumer_errors(record)
    audit_path.write_text(json.dumps({"status": "INVARIANT_FAILURE" if errors else "PASS",
                                     "errors": errors}, indent=2) + "\n", encoding="utf8")
    if errors:
        raise InvariantFailure("; ".join(errors))


def business_dedup_control() -> None:
    reset_state()
    baseline = queue_stats()
    message_id, envelope = message()
    for _ in range(2):
        body = {"properties": {"message_id": message_id, "delivery_mode": 2, "content_type": "application/json"},
                "routing_key": ROUTING_KEY, "payload": json.dumps(envelope), "payload_encoding": "string"}
        if not rabbit(f"/api/exchanges/%2F/{EXCHANGE}/publish", "POST", body).get("routed"):
            raise InvariantFailure("Dedup control was not routed")
    take(QUEUE, True)
    start_consumers(1)
    result = drain(1)
    end = settled_queue(baseline, 2)
    counts = db_counts()
    stop_consumers()
    measurement = redelivery_measurement(baseline, end)
    errors = []
    if result.get("timed_out") or any(counts[k] != 1 for k in ("inputs", "rounds", "receipts")):
        errors.append("Repeated/redelivered logical input did not deduplicate durably")
    if measurement["delta"] < 1:
        errors.append("Expected real business-input redelivery was not measured")
    record = {"evidenceLevel": ["REAL_RABBITMQ", "REAL_POSTGRESQL"],
              "messageId": message_id, "tripId": envelope["payload"]["tripId"],
              "routedDeliveries": 2, "counts": counts, "queueAtEnd": end,
              "baseline": baseline, "redelivery": measurement, "errors": errors,
              "status": "INVARIANT_FAILURE" if errors else "PASS"}
    (CONTROL_DIR / "business-dedup.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf8")
    if errors:
        raise InvariantFailure("; ".join(errors))


def main() -> None:
    for name in (PG, REDIS, RABBIT, MIGRATE, *[f"b-repair-cons-m{i}" for i in range(1, 9)]):
        if docker("container", "inspect", name, check=False).returncode == 0:
            raise RuntimeError(f"Refusing to replace existing resource {name}")
    if any(SCALE_DIR.iterdir()) or any(BACKLOG_DIR.iterdir()) or any(CONTROL_DIR.iterdir()):
        raise RuntimeError("Result directory is not empty; use a new RUN_ID")
    docker("network", "create", NET)
    docker("run", "-d", "--name", PG, "--network", NET,
           "-e", f"POSTGRES_USER={DB_USER}", "-e", f"POSTGRES_PASSWORD={PG_PASSWORD}",
           "-e", f"POSTGRES_DB={DB_NAME}", "postgres:18.6")
    docker("run", "-d", "--name", REDIS, "--network", NET, "redis:8.10.2")
    docker("run", "-d", "--name", RABBIT, "--network", NET,
           "-p", "127.0.0.1:15683:15672", "-p", "127.0.0.1:15684:5672",
           "-e", "RABBITMQ_DEFAULT_USER=ride", "-e", "RABBITMQ_DEFAULT_PASS=" + PG_PASSWORD,
           "rabbitmq:4.3.6-management")
    for _ in range(120):
        if run(["docker", "exec", PG, "pg_isready", "-U", DB_USER, "-d", DB_NAME], check=False).returncode == 0:
            break
        time.sleep(1)
    for _ in range(120):
        try:
            rabbit("/api/overview")
            break
        except Exception:
            time.sleep(1)

    migrate_command = ["run", "-d", "--name", MIGRATE, "--network", NET]
    for key, value in consumer_env(migrate=True).items():
        migrate_command += ["-e", f"{key}={value}"]
    migrate_command.append(IMAGE)
    docker(*migrate_command)
    for _ in range(120):
        if psql("SELECT to_regclass('public.matching_inputs') IS NOT NULL") == "t":
            break
        time.sleep(1)
    else:
        raise RuntimeError("Matching migration did not complete")
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        try:
            rabbit(f"/api/queues/%2F/{QUEUE}")
            break
        except Exception:
            time.sleep(1)
    docker("rm", "-f", MIGRATE, check=False)
    time.sleep(1)

    positive_control()
    prime_queue_measurement()
    meta = metadata()
    scale_results = []
    for consumers in CONSUMERS:
        reset_state()
        baseline = queue_stats()
        publication = publish_batch(BACKLOG)
        (SCALE_DIR / f"publication-c{consumers}.json").write_text(json.dumps(publication, indent=2) + "\n", encoding="utf8")
        if publication["routed"] != BACKLOG:
            raise InvariantFailure("Published E03 workload was not fully routed")
        backlog_stats = wait_for_backlog(BACKLOG)
        names, container_start = start_consumers(consumers)
        attach_counts = db_counts()
        sample_thread = sampler(names + [PG, RABBIT], SCALE_DIR / f"resources-c{consumers}.csv",
                                SCALE_DIR / f"db-connections-c{consumers}.csv")
        result = drain(BACKLOG)
        container_start_to_drain = time.monotonic() - container_start
        samples = result["samples"]
        observed_rate = None
        if len(samples) >= 2 and samples[-1]["t"] > samples[0]["t"]:
            observed_rate = (samples[-1]["inputs"] - samples[0]["inputs"]) / (samples[-1]["t"] - samples[0]["t"])
        STOP.set()
        sample_thread.join(timeout=10)
        final_stats = queue_stats() if result.get("timed_out") else settled_queue(baseline, BACKLOG)
        counts = db_counts()
        stop_consumers()
        record = {
            "experiment": "E03-consumer-scaling",
            "evidenceLevel": ["REAL_POSTGRESQL", "REAL_RABBITMQ", "REAL_REDIS"],
            "consumerRole": "production Matching ordinary intake (B-owned)",
            "consumers": consumers,
            "backlogMessages": BACKLOG,
            "publish": publication,
            "backlogObserved": backlog_stats,
            "drainSeconds": result["drain_seconds"],
            "drainTimedOut": result.get("timed_out", False),
            "drainTimeoutSeconds": DRAIN_TIMEOUT,
            "containerStartToDrainSeconds": container_start_to_drain,
            "inputsAtConsumerAttach": attach_counts["inputs"],
            "consumedAfterAttach": counts["inputs"] - attach_counts["inputs"],
            "throughputPerSecond": BACKLOG / container_start_to_drain,
            "observedConsumptionRate": observed_rate,
            "counts": counts,
            "expectedInputs": BACKLOG,
            "duplicateBusinessEffects": counts["inputs"] - BACKLOG,
            "roundsMatchInputs": counts["rounds"] == counts["inputs"],
            "receipts": counts["receipts"],
            "redelivery": redelivery_measurement(baseline, final_stats),
            "queueAtEnd": final_stats,
            "samples": result["samples"],
            "metadata": meta,
            "completedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
        }
        scale_results.append(record)
        (SCALE_DIR / f"consumers-{consumers}.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
        enforce_record(record, SCALE_DIR / f"audit-consumers-{consumers}.json")
        print(f"E03 consumers={consumers} drain={result['drain_seconds']} inputs={counts['inputs']}")

    reset_state()
    STOP.clear()
    baseline = queue_stats()
    publish_progress: dict = {}
    publish_started = time.monotonic()
    publisher = threading.Thread(target=publish_at_rate, args=(50, 20, publish_progress), daemon=True)
    publisher.start()
    time.sleep(10)
    names, container_start = start_consumers(1)
    attach_stats = queue_stats()
    attach_counts = db_counts()
    attach_time = time.monotonic()
    routed_at_attach = publish_progress.get("routed_so_far", 0)
    observed_backlog = max(0, routed_at_attach - attach_counts["inputs"])
    outage_seconds = attach_time - publish_started
    sample_thread = sampler(names + [PG, RABBIT], BACKLOG_DIR / "resources.csv", BACKLOG_DIR / "db-connections.csv")
    publisher.join(timeout=60)
    if publisher.is_alive() or "routed" not in publish_progress:
        raise RuntimeError("E04 publisher did not finish successfully")
    published = publish_progress.get("routed", 0)
    result = drain(published, timeout_seconds=DRAIN_TIMEOUT)
    drain_seconds = time.monotonic() - attach_time
    STOP.set()
    sample_thread.join(timeout=10)
    final_stats = queue_stats() if result.get("timed_out") else settled_queue(baseline, published)
    counts = db_counts()
    stop_consumers()
    consumed_during_drain = counts["inputs"] - attach_counts["inputs"]
    service_rate = consumed_during_drain / drain_seconds if drain_seconds > 0 else None
    backlog_record = {
        "experiment": "E04-backlog-recovery",
        "evidenceLevel": ["REAL_POSTGRESQL", "REAL_RABBITMQ", "REAL_REDIS"],
        "consumerRole": "production Matching ordinary intake (B-owned)",
        "arrivalRate": 50,
        "publish": {"routed": published},
        "expectedInputs": 50 * 20,
        "drainTimedOut": result.get("timed_out", False),
        "drainTimeoutSeconds": DRAIN_TIMEOUT,
        "outageSeconds": 10,
        "publishSeconds": 20,
        "published": publish_progress,
        "backlogAtConsumerAttach": attach_stats,
        "routedAtConsumerAttach": routed_at_attach,
        "inputsAtConsumerAttach": attach_counts,
        "observedBacklog": observed_backlog,
        "observedOutageSeconds": outage_seconds,
        "drainSeconds": drain_seconds,
        "counts": counts,
        "consumedDuringDrain": consumed_during_drain,
        "serviceRatePerSecond": service_rate,
        "effectiveLambdaDuringDrain": None if service_rate is None
            else (published - routed_at_attach) / drain_seconds,
        "retrospectiveAccounting": {
            "interpretation": "Accounting identity using the observed drain time, not an independent prediction",
            "lambda": 50,
            "outage": 10,
            "BApprox": 500,
            "observedB": observed_backlog,
            "hypotheticalConstantArrivalSeconds": None if service_rate is None or service_rate <= 50
                else observed_backlog / (service_rate - 50),
            "accountingIdentitySeconds": None if service_rate is None
                else observed_backlog / max(0.001, service_rate - (published - routed_at_attach) / drain_seconds),
            "observedDrainSeconds": drain_seconds,
        },
        "duplicateBusinessEffects": counts["inputs"] - published,
        "roundsMatchInputs": counts["rounds"] == counts["inputs"],
        "redelivery": redelivery_measurement(baseline, final_stats),
        "queueAtEnd": final_stats,
        "samples": result["samples"],
        "metadata": meta,
        "completedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
    }
    (BACKLOG_DIR / "backlog-recovery.json").write_text(json.dumps(backlog_record, indent=2) + "\n", encoding="utf-8")
    enforce_record(backlog_record, BACKLOG_DIR / "audit-backlog.json")
    business_dedup_control()
    print(f"E04 backlog={attach_stats['messages']} drain={drain_seconds} inputs={counts['inputs']}")

    scale_csv = SCALE_DIR / "consumer-scaling.csv"
    with scale_csv.open("w", encoding="utf-8") as csv:
        csv.write("consumers,backlog,container_start_to_drain_seconds,drain_seconds,throughput_per_second,"
                  "observed_consumption_rate,inputs,rounds,receipts,duplicates,redelivery_delta\n")
        for record in scale_results:
            csv.write(",".join(str(value) for value in [
                record["consumers"], BACKLOG, record["containerStartToDrainSeconds"],
                record["drainSeconds"], record["throughputPerSecond"], record["observedConsumptionRate"],
                record["counts"]["inputs"], record["counts"]["rounds"], record["counts"]["receipts"],
                record["duplicateBusinessEffects"], record["redelivery"]["delta"],
            ]) + "\n")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        (CONTROL_DIR / "runner-failure.json").write_text(json.dumps({
            "status": "INVARIANT_FAILURE" if isinstance(error, InvariantFailure) else "ENVIRONMENT_OR_MEASUREMENT_FAILURE",
            "type": type(error).__name__, "message": str(error)}, indent=2) + "\n", encoding="utf8")
        raise
    finally:
        STOP.set()
        for name, identity in OWNED_CONTAINERS.items():
            logs = docker("logs", identity, check=False)
            if logs.returncode == 0:
                (CONTROL_DIR / f"{name}.log").write_text(logs.stdout + logs.stderr, encoding="utf8")
        if not KEEP:
            docker("rm", "-f", PG, REDIS, RABBIT, MIGRATE, *[f"b-repair-cons-m{i}" for i in range(1, 9)],
                   check=False)
            docker("network", "rm", NET, check=False)
