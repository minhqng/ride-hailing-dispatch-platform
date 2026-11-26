#!/usr/bin/env python3
"""B-W14 broker-failure support harness (bounded, isolated, non-production).

Modes
-----
broker-restart      B-local single-node RabbitMQ outage during ordinary Matching
                    intake drain. Proves reconnect, durable backlog retention,
                    redelivery handling and duplicate-free final states. This is
                    NOT a 3-node quorum node-loss campaign.
consumer-absence    The corrected W13 E04 accounting model on the current
                    source: consumer absence is not a broker outage.
cluster-info        Read-only inspection of a C-provided RabbitMQ cluster
                    (membership, queue type, leader/followers, consumers).
audit               Re-read durable states and print invariant violations.

The C-owned 3-node quorum topology is a separate team dependency. Use
`cluster-info` against the approved cluster, then run the documented node-loss
sequence in evidence/member-b/w14-ha-mobile/cluster-topology.md. Do not claim
three-node quorum proof from this harness's single-node mode.

Run from the Windows host with Docker Desktop running. All resources are
ephemeral and removed at the end unless KEEP=1.
"""
from __future__ import annotations

import argparse
import base64
import concurrent.futures
import datetime as dt
import json
import os
import pathlib
import subprocess
import threading
import time
import urllib.request
import uuid

ROOT = pathlib.Path(__file__).resolve().parents[2]
EVIDENCE = ROOT / "evidence" / "member-b" / "w14-ha-mobile" / "raw-results"
RUN_ID = os.environ.get("RUN_ID", "run1")
OUT = EVIDENCE / RUN_ID
IMAGE = os.environ.get("MATCHING_IMAGE", "b-w14-matching:w14")
NET = "b-w14-ha"
PG = "b-w14-ha-pg"
REDIS = "b-w14-ha-redis"
RABBIT = "b-w14-ha-rabbit"
MIGRATE = "b-w14-ha-migrate"
CONSUMER = "b-w14-ha-matching"
RABBIT_HTTP = os.environ.get("RABBIT_HTTP", "http://127.0.0.1:15675")
RABBIT_USER = os.environ.get("RABBIT_USER", "ride")
RABBIT_PASSWORD = os.environ.get("RABBIT_PASSWORD", "perf-local-only")
RABBIT_AUTH = base64.b64encode(f"{RABBIT_USER}:{RABBIT_PASSWORD}".encode()).decode()
PG_PASSWORD = "perf-local-only"
DB_USER = "matching_app"
DB_NAME = "matching_db"
QUEUE = "matching.intake.v1"
EXCHANGE = "ride.commands.v1"
ROUTING_KEY = "ride.requested"
KEEP = os.environ.get("KEEP", "0") == "1"
STOP = threading.Event()


def run(command: list[str], check: bool = True) -> subprocess.CompletedProcess:
    return subprocess.run(command, check=check, capture_output=True, text=True)


def docker(*args: str, check: bool = True) -> subprocess.CompletedProcess:
    return run(["docker", *args], check=check)


def psql(sql: str) -> str:
    result = run(["docker", "exec", PG, "psql", "-U", DB_USER, "-d", DB_NAME,
                  "-t", "-A", "-c", sql])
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


def queue_stats() -> dict:
    data = rabbit(f"/api/queues/%2F/{QUEUE}")
    stats = data.get("message_stats", {}) or {}
    return {
        "messages": data.get("messages", 0),
        "ready": data.get("messages_ready", 0),
        "unacked": data.get("messages_unacknowledged", 0),
        "consumers": data.get("consumers", 0),
        "type": data.get("type"),
        "leader": data.get("leader"),
        "members": data.get("members"),
        "deliver_get": stats.get("deliver_get", 0),
        "ack": stats.get("ack", 0),
        "redeliver_get": stats.get("redeliver_get", 0),
        "publish": stats.get("publish", 0),
    }


def db_counts() -> dict:
    return {
        "inputs": int(psql("SELECT count(*) FROM matching_inputs") or 0),
        "rounds": int(psql("SELECT count(*) FROM matching_rounds") or 0),
        "receipts": int(psql("SELECT count(*) FROM matching_receipts") or 0),
        "attempts": int(psql("SELECT count(*) FROM matching_attempts") or 0),
        "outbox": int(psql("SELECT count(*) FROM matching_outbox") or 0),
    }


def audit() -> dict:
    """The W13 invariant assertions applied to the live durable rows."""
    if not psql("SELECT to_regclass('public.matching_inputs') IS NOT NULL") == "t":
        return {"ready": False, "violations": ["matching schema absent"]}
    counts = db_counts()
    duplicate_inputs = int(psql(
        "SELECT count(*) FROM (SELECT \"TripId\", \"MatchingRound\" FROM matching_inputs "
        "GROUP BY 1,2 HAVING count(*) > 1) d") or 0)
    duplicate_receipts = int(psql(
        "SELECT count(*) FROM (SELECT \"MessageId\" FROM matching_receipts "
        "GROUP BY 1 HAVING count(*) > 1) d") or 0)
    non_accepted = int(psql("SELECT count(*) FROM matching_receipts WHERE \"Result\" <> 'ACCEPTED'") or 0)
    attempts_without_round = int(psql(
        "SELECT count(*) FROM matching_attempts a LEFT JOIN matching_rounds r "
        "ON r.trip_id=a.trip_id AND r.matching_round=a.matching_round WHERE r.trip_id IS NULL") or 0)
    violations = []
    if counts["inputs"] != counts["rounds"]:
        violations.append(f"inputs({counts['inputs']}) != rounds({counts['rounds']})")
    if counts["inputs"] != counts["receipts"]:
        violations.append(f"inputs({counts['inputs']}) != receipts({counts['receipts']})")
    if duplicate_inputs:
        violations.append(f"duplicate logical inputs: {duplicate_inputs}")
    if duplicate_receipts:
        violations.append(f"duplicate transport receipts: {duplicate_receipts}")
    if non_accepted:
        violations.append(f"non-accepted receipts: {non_accepted}")
    if attempts_without_round:
        violations.append(f"attempts without round: {attempts_without_round}")
    return {"ready": True, "counts": counts, "violations": violations}


def message() -> tuple[str, dict]:
    trip = str(uuid.uuid4())
    message_id = str(uuid.uuid4())
    envelope = {
        "messageId": message_id,
        "messageType": "RideRequested",
        "schemaVersion": 1,
        "occurredAt": dt.datetime.now(dt.timezone.utc).isoformat(),
        "correlationId": "w14-broker-failure",
        "causationId": "create-ride",
        "aggregateId": trip,
        "aggregateVersion": 1,
        "payload": {"tripId": trip, "matchingRound": 0,
                    "pickupLatitude": 10.762, "pickupLongitude": 106.682},
    }
    return message_id, envelope


def publish_one() -> bool:
    message_id, envelope = message()
    body = {
        "properties": {"message_id": message_id, "delivery_mode": 2,
                       "content_type": "application/json", "type": "RideRequested"},
        "routing_key": ROUTING_KEY,
        "payload": json.dumps(envelope),
        "payload_encoding": "string",
    }
    try:
        result = rabbit(f"/api/exchanges/%2F/{EXCHANGE}/publish", "POST", body)
        return bool(result.get("routed"))
    except Exception:
        return False


def publish_batch(count: int, concurrency: int = 16) -> dict:
    started = time.monotonic()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        results = list(pool.map(lambda _: publish_one(), range(count)))
    return {"requested": count, "routed": sum(1 for value in results if value),
            "elapsed_seconds": round(time.monotonic() - started, 3)}


def wait_for(predicate, timeout: float, interval: float = 0.5) -> bool:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return True
        time.sleep(interval)
    return False


def wait_api(timeout: float = 120) -> bool:
    def probe() -> bool:
        try:
            rabbit("/api/overview")
            return True
        except Exception:
            return False
    return wait_for(probe, timeout, 1)


def consumer_env(migrate: bool) -> dict:
    return {
        "ASPNETCORE_ENVIRONMENT": "Development",
        "ConnectionStrings__MatchingDatabase": f"Host={PG};Database={DB_NAME};Username={DB_USER};Password={PG_PASSWORD}",
        "Messaging__Enabled": "true",
        "Messaging__Host": RABBIT,
        "Messaging__Username": RABBIT_USER,
        "Messaging__Password": RABBIT_PASSWORD,
        "Matching__Ordinary__Enabled": "true",
        "Matching__Ordinary__PollMilliseconds": "1000",
        "CandidateStartAuthority__BaseUrl": "http://127.0.0.1:1",
        "CandidateStartAuthority__BearerToken": "dummy-token-value",
        "DriverReservationAuthority__BaseUrl": "http://127.0.0.1:1",
        "DriverReservationAuthority__BearerToken": "dummy-token-value",
        "DatabaseMigrate__OnStartup": "true" if migrate else "false",
        "REDIS_HOST": REDIS,
        "Logging__LogLevel__Default": "Warning",
        "Logging__LogLevel__Microsoft.EntityFrameworkCore": "Warning",
    }


def start_stack() -> None:
    docker("network", "create", NET, check=False)
    docker("rm", "-f", PG, REDIS, RABBIT, MIGRATE, CONSUMER, check=False)
    docker("run", "-d", "--name", PG, "--network", NET,
           "-e", f"POSTGRES_USER={DB_USER}", "-e", f"POSTGRES_PASSWORD={PG_PASSWORD}",
           "-e", f"POSTGRES_DB={DB_NAME}", "postgres:18.6")
    docker("run", "-d", "--name", REDIS, "--network", NET, "redis:8.10.2")
    docker("run", "-d", "--name", RABBIT, "--network", NET,
           "-p", "127.0.0.1:15675:15672", "-p", "127.0.0.1:15676:5672",
           "-e", f"RABBITMQ_DEFAULT_USER={RABBIT_USER}",
           "-e", f"RABBITMQ_DEFAULT_PASS={RABBIT_PASSWORD}",
           "rabbitmq:4.3.6-management")
    assert wait_for(lambda: run(["docker", "exec", PG, "pg_isready", "-U", DB_USER,
                                 "-d", DB_NAME], check=False).returncode == 0, 120, 1)
    assert wait_api()
    migrate = ["run", "-d", "--name", MIGRATE, "--network", NET]
    for key, value in consumer_env(migrate=True).items():
        migrate += ["-e", f"{key}={value}"]
    migrate.append(IMAGE)
    docker(*migrate)
    assert wait_for(lambda: psql("SELECT to_regclass('public.matching_inputs') IS NOT NULL") == "t", 120, 1)
    assert wait_for(lambda: probe_queue_declared(), 60, 1)
    docker("rm", "-f", MIGRATE, check=False)


def probe_queue_declared() -> bool:
    try:
        rabbit(f"/api/queues/%2F/{QUEUE}")
        return True
    except Exception:
        return False


def start_consumer() -> None:
    arguments = ["run", "-d", "--name", CONSUMER, "--network", NET,
                 "--log-driver=json-file", "--log-opt", "max-size=10m"]
    for key, value in consumer_env(migrate=False).items():
        arguments += ["-e", f"{key}={value}"]
    arguments.append(IMAGE)
    docker(*arguments)
    assert wait_for(lambda: queue_stats()["consumers"] >= 1, 120, 1)


def stop_consumer() -> None:
    docker("rm", "-f", CONSUMER, check=False)
    time.sleep(1)


def reset_state() -> None:
    stop_consumer()
    try:
        rabbit(f"/api/queues/%2F/{QUEUE}/contents", "DELETE")
    except Exception:
        pass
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


def metadata() -> dict:
    return {
        "commit": run(["git", "rev-parse", "HEAD"], check=False).stdout.strip() or "unknown",
        "image": IMAGE,
        "python": ".".join(map(str, __import__("sys").version_info[:3])),
        "os": os.name,
        "processor_count": os.cpu_count(),
        "postgres": run(["docker", "exec", PG, "psql", "-U", DB_USER, "-d", DB_NAME,
                         "-t", "-A", "-c", "SELECT version()"], check=False).stdout.strip(),
        "rabbitmq": run(["docker", "exec", RABBIT, "rabbitmq-diagnostics", "-q", "version"],
                        check=False).stdout.strip(),
        "redis": run(["docker", "exec", REDIS, "redis-server", "--version"], check=False).stdout.strip(),
    }


def drain(expected: int, timeout_seconds: int = 300) -> dict:
    started = time.monotonic()
    samples = []
    while time.monotonic() - started < timeout_seconds:
        stats = queue_stats()
        counts = db_counts()
        samples.append({"t": round(time.monotonic() - started, 3), "ready": stats["ready"],
                        "unacked": stats["unacked"], "consumers": stats["consumers"],
                        "inputs": counts["inputs"]})
        if stats["ready"] == 0 and stats["unacked"] == 0 and counts["inputs"] >= expected:
            return {"drain_seconds": round(time.monotonic() - started, 3), "samples": samples}
        time.sleep(0.25)
    return {"drain_seconds": None, "samples": samples, "timed_out": True}


def run_broker_restart(batch: int, outage_seconds: int) -> dict:
    reset_state()
    baseline = queue_stats()
    publication = publish_batch(batch)
    assert wait_for(lambda: queue_stats()["messages"] >= publication["routed"], 120)
    backlog = queue_stats()
    start_consumer()
    time.sleep(0.5)  # let deliveries enter the unacked window
    pre_stop = queue_stats()
    stop_started = time.monotonic()
    docker("stop", RABBIT)
    stopped_at = time.monotonic()
    time.sleep(outage_seconds)
    docker("start", RABBIT)
    assert wait_api(150)
    restarted_at = time.monotonic()
    reattached = wait_for(lambda: queue_stats()["consumers"] >= 1, 150, 1)
    after_restart = queue_stats()
    result = drain(publication["routed"], 300)
    final_stats = queue_stats()
    counts = db_counts()
    audit_result = audit()
    record = {
        "experiment": "W14-broker-restart",
        "evidenceLevel": "real-service-and-real-database-and-real-broker",
        "topology": "single-node RabbitMQ 4.3.6-management (NOT quorum node loss)",
        "published": publication,
        "backlogBeforeConsumers": backlog,
        "preStop": pre_stop,
        "outageSecondsRequested": outage_seconds,
        "outageWallSeconds": round(restarted_at - stopped_at, 3),
        "consumerReattached": reattached,
        "readyAfterRestart": after_restart,
        "drain": result,
        "finalQueue": final_stats,
        "counts": counts,
        "expectedInputs": publication["routed"],
        "duplicateBusinessEffects": counts["inputs"] - publication["routed"],
        "redeliverGetDelta": final_stats["redeliver_get"] - baseline["redeliver_get"],
        "deliverGetDelta": final_stats["deliver_get"] - baseline["deliver_get"],
        "ackDelta": final_stats["ack"] - baseline["ack"],
        "audit": audit_result,
        "timeline": {
            "publishStarted": dt.datetime.now(dt.timezone.utc).isoformat(),
            "brokerStopIssued": stopped_at - stop_started,
            "brokerRestarted": restarted_at - stopped_at,
        },
        "metadata": metadata(),
    }
    return record


def run_consumer_absence(rate: int, seconds: int, outage: int) -> dict:
    reset_state()
    baseline = queue_stats()
    progress: dict = {}
    started = time.monotonic()

    def publish_at_rate() -> None:
        routed = 0
        for index in range(rate * seconds):
            if STOP.is_set():
                break
            target = started + index / rate
            delay = target - time.monotonic()
            if delay > 0:
                time.sleep(delay)
            routed += 1 if publish_one() else 0
            progress["routed_so_far"] = routed
        progress["published"] = rate * seconds
        progress["routed"] = routed

    publisher = threading.Thread(target=publish_at_rate, daemon=True)
    publisher.start()
    time.sleep(outage)
    start_consumer()
    attach_time = time.monotonic()
    attach_stats = queue_stats()
    attach_inputs = db_counts()["inputs"]
    publisher.join(timeout=60)
    published = progress.get("routed", 0)
    result = drain(published, 300)
    drain_seconds = time.monotonic() - attach_time
    final_stats = queue_stats()
    counts = db_counts()
    observed_backlog = max(0, progress.get("routed_so_far", 0) - attach_inputs)
    service_rate = (counts["inputs"] - attach_inputs) / drain_seconds if drain_seconds > 0 else None
    record = {
        "experiment": "W14-consumer-absence",
        "evidenceLevel": "real-service-and-real-database",
        "note": "Consumer absence is not a broker outage; this is not quorum evidence.",
        "arrivalRate": rate,
        "publishSeconds": seconds,
        "consumerAbsenceSeconds": outage,
        "observedBacklog": observed_backlog,
        "published": progress,
        "backlogAtAttach": attach_stats,
        "drainSeconds": round(drain_seconds, 3),
        "serviceRatePerSecond": service_rate,
        "approximation": {
            "B": observed_backlog,
            "mu": service_rate,
            "lambda": rate,
            "retrospectiveIdentity": None if service_rate is None
            else observed_backlog / max(0.001, service_rate - rate),
            "observedDrainSeconds": round(drain_seconds, 3),
        },
        "counts": counts,
        "duplicateBusinessEffects": counts["inputs"] - published,
        "redeliverGetDelta": final_stats["redeliver_get"] - baseline["redeliver_get"],
        "finalQueue": final_stats,
        "drain": result,
        "audit": audit(),
        "metadata": metadata(),
    }
    return record


def cluster_info(api_urls: list[str]) -> dict:
    nodes = []
    for url in api_urls:
        request = urllib.request.Request(url.rstrip("/") + "/api/nodes",
                                         headers={"Authorization": "Basic " + RABBIT_AUTH})
        with urllib.request.urlopen(request, timeout=15) as response:
            for node in json.loads(response.read()):
                nodes.append({key: node.get(key) for key in
                              ("name", "running", "type", "is_running", "uptime", "partitions")})
    queue = queue_stats()
    return {"experiment": "W14-cluster-info", "managementEndpoints": api_urls,
            "nodes": nodes, "queue": queue,
            "timestampUtc": dt.datetime.now(dt.timezone.utc).isoformat()}


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--mode", required=True,
                        choices=["broker-restart", "consumer-absence", "cluster-info", "audit"])
    parser.add_argument("--batch", type=int, default=400)
    parser.add_argument("--outage-seconds", type=int, default=8)
    parser.add_argument("--rate", type=int, default=50)
    parser.add_argument("--publish-seconds", type=int, default=20)
    parser.add_argument("--consumer-absence-seconds", type=int, default=10)
    parser.add_argument("--rabbit-api", default="")
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    started = dt.datetime.now(dt.timezone.utc)

    if args.mode == "cluster-info":
        endpoints = [value for value in args.rabbit_api.split(",") if value]
        if not endpoints:
            raise SystemExit("--rabbit-api is required for cluster-info")
        record = cluster_info(endpoints)
    else:
        if not run(["docker", "image", "inspect", IMAGE], check=False).returncode == 0:
            raise SystemExit(
                f"Missing {IMAGE}. Build with: docker build -f backend/Dockerfile "
                f"--build-arg PROJECT_PATH=src/Services/Matching "
                f"--build-arg ASSEMBLY_NAME=Matching -t {IMAGE} .")
        start_stack()
        if args.mode == "broker-restart":
            record = run_broker_restart(args.batch, args.outage_seconds)
        elif args.mode == "consumer-absence":
            record = run_consumer_absence(args.rate, args.publish_seconds,
                                          args.consumer_absence_seconds)
        else:
            record = {"experiment": "W14-audit", "audit": audit(), "metadata": metadata()}

    record["startedAtUtc"] = started.isoformat()
    record["finishedAtUtc"] = dt.datetime.now(dt.timezone.utc).isoformat()
    destination = OUT / f"{args.mode}.json"
    destination.write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
    print(f"{args.mode}: {destination}")
    print(json.dumps(record.get("audit", {}), indent=2))
    if record.get("audit", {}).get("violations"):
        raise SystemExit("INVARIANT_FAILURE")


if __name__ == "__main__":
    try:
        main()
    finally:
        STOP.set()
        if not KEEP:
            docker("rm", "-f", PG, REDIS, RABBIT, MIGRATE, CONSUMER, check=False)
            docker("network", "rm", NET, check=False)
