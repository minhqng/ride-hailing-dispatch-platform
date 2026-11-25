#!/usr/bin/env python3
"""C-W13 quality gates and evidence export.

Runs the targeted, container-free proofs available on this host, the PIN privacy
scan, the tracked-secret scan and the frozen-profile plan. Writes TRX/logs plus
a gate matrix and SHA-256 manifest. Container/device/live-FCM gates are listed
as NOT_EXECUTED with a reason; they are never silently reported as passing.

Use --with-containers when a Docker daemon is available. This script does not
change production code and does not claim a performance result.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
TRX_NS = "{http://microsoft.com/schemas/VisualStudio/TeamTest/2010}"


def sha256(path: pathlib.Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def utc_now() -> str:
    return dt.datetime.now(dt.timezone.utc).isoformat()


def git(*args: str) -> str:
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True).stdout.strip()


def parse_trx(path: pathlib.Path) -> dict:
    if not path.is_file():
        return {"available": False}
    try:
        root = ET.parse(path).getroot()
        counters = root.find(f".//{TRX_NS}ResultSummary/{TRX_NS}Counters")
        if counters is None:
            return {"available": True, "counters": {}}
        return {"available": True, "counters": dict(counters.attrib)}
    except ET.ParseError as error:
        return {"available": False, "error": str(error)}


def run_command(step_id: str, description: str, command: list[str],
                output: pathlib.Path, trx_name: str | None = None) -> dict:
    log_path = output / f"{step_id}.log"
    started = dt.datetime.now(dt.timezone.utc)
    arguments = list(command)
    if trx_name:
        arguments += ["--logger", f"trx;LogFileName={trx_name}.trx",
                      "--results-directory", str(output / "test-results")]
    with log_path.open("w", encoding="utf-8") as log:
        log.write("$ " + " ".join(arguments) + "\n")
        log.flush()
        result = subprocess.run(arguments, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
    trx = output / "test-results" / f"{trx_name}.trx" if trx_name else None
    return {
        "id": step_id,
        "description": description,
        "status": "PASS" if result.returncode == 0 else "FAILED",
        "exitCode": result.returncode,
        "startedAtUtc": started.isoformat(),
        "finishedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "log": str(log_path.relative_to(output)),
        "trx": parse_trx(trx) if trx else None,
    }


def secret_scan() -> dict:
    forbidden = []
    tracked = subprocess.run(["git", "ls-files", "-z"], cwd=ROOT, capture_output=True).stdout
    for raw in tracked.split(b"\0"):
        if not raw:
            continue
        name = raw.decode("utf-8", errors="replace").replace("\\", "/")
        base = name.rsplit("/", 1)[-1]
        if base in {".env", "local.properties", "google-services.json"} or \
                base.endswith((".jks", ".keystore", ".pfx")):
            forbidden.append(name)
    pattern = (r"(BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|AIza[0-9A-Za-z_-]{30,}|"
               r"gh[pousr]_[A-Za-z0-9]{30,})")
    grep = subprocess.run(
        ["git", "grep", "-n", "-I", "-E", pattern, "--", ":!*.md", ":!.env.example"],
        cwd=ROOT, capture_output=True, text=True)
    # Never retain the matching text: a secret scan must not leak the secret.
    match_files = []
    if grep.returncode == 0:
        for line in grep.stdout.splitlines():
            if ":" in line:
                match_files.append(line.split(":", 1)[0])
    status = "CLEAN" if not forbidden and not match_files else "LEAK"
    return {
        "status": status,
        "forbiddenTrackedFiles": forbidden,
        "filesWithHighConfidenceTokenMatches": sorted(set(match_files)),
        "patterns": ["forbidden local config/key files", "private key / AIza / GitHub token"],
    }


def docker_status() -> tuple[bool, str]:
    if shutil.which("docker") is None:
        return False, "docker CLI not on PATH"
    result = subprocess.run(["docker", "info", "--format", "{{.ServerVersion}}"],
                            capture_output=True, text=True)
    if result.returncode != 0:
        lines = (result.stderr or result.stdout).strip().splitlines()
        return False, lines[-1] if lines else "docker daemon unavailable"
    return True, result.stdout.strip()


def not_executed(reason: str) -> dict:
    return {"status": "NOT_EXECUTED", "reason": reason}


def perf_evidence() -> dict:
    raw = ROOT / "evidence/member-c/w13-experiments/raw"
    scaling = []
    backlog = []
    run_metadata = []
    failures = []
    if raw.is_dir():
        for path in sorted(raw.glob("*/run-failure.json")):
            failures.append({"path": str(path.relative_to(ROOT)).replace("\\", "/"),
                             "sha256": sha256(path)})
        for path in sorted(raw.glob("*/run-metadata.json")):
            try:
                data = json.loads(path.read_text(encoding="utf-8"))
            except Exception:
                continue
            records = data.get("records", [])
            record = {
                "path": str(path.relative_to(ROOT)).replace("\\", "/"),
                "sha256": sha256(path),
                "mode": data.get("mode"),
                "status": data.get("status"),
                "records": records,
                "allInvariantsPass": bool(records) and all(
                    entry.get("invariantsPass") for entry in records),
            }
            run_metadata.append(record)
            if data.get("mode") == "scaling":
                scaling.append(record)
        for path in sorted(raw.glob("*/backlog-consumers-*.json")):
            try:
                data = json.loads(path.read_text(encoding="utf-8"))
            except Exception:
                continue
            backlog.append({
                "path": str(path.relative_to(ROOT)).replace("\\", "/"),
                "sha256": sha256(path),
                "consumers": data["profile"]["consumerCount"],
                "routed": data["publication"]["routed"],
                "backlogPeak": data["backlogAtConsumerAttach"]["messages"],
                "durableDrainSeconds": data["summary"]["durableDrainSeconds"],
                "invariantsPass": data["summary"]["invariantsPass"],
            })
    source = raw / "source-context.json"
    return {
        "sourceContext": {
            "path": str(source.relative_to(ROOT)).replace("\\", "/"),
            "sha256": sha256(source),
        } if source.is_file() else None,
        "runMetadata": run_metadata,
        "scalingRuns": scaling,
        "backlogRuns": backlog,
        "failures": failures,
        "interpretation": "raw measurements only; B owns any performance conclusion",
    }


def write_json(path: pathlib.Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run-id", default=dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ"))
    parser.add_argument("--output-dir", type=pathlib.Path, default=None)
    parser.add_argument("--with-containers", action="store_true")
    parser.add_argument("--skip-dotnet", action="store_true")
    args = parser.parse_args(argv)

    output = args.output_dir or (ROOT / "evidence/member-c/w13-experiments/validation" / args.run_id)
    output.mkdir(parents=True, exist_ok=True)
    steps: list[dict] = []
    unexecuted: dict[str, dict] = {}

    dotnet = shutil.which("dotnet")
    docker_ok, docker_detail = docker_status()

    if not args.skip_dotnet and dotnet is None:
        unexecuted["dotnet-tests"] = not_executed(".NET SDK not found on PATH")
    elif not args.skip_dotnet:
        steps.append(run_command(
            "profile-contract",
            "C-W13-01/02 frozen consumer profiles against RetryPolicy/RabbitTopologyV1",
            [dotnet, "test", "backend/src/BuildingBlocks/Messaging.Tests/Messaging.Tests.csproj",
             "-c", "Release", "--nologo", "--filter", "FullyQualifiedName~ConsumerProfileContractTests"],
            output, "profile-contract"))
        steps.append(run_command(
            "security-baseline",
            "C-W13-M06 JWT/role baseline (wrong/expired/tampered/issuer/audience/subject)",
            [dotnet, "test", "backend/src/BuildingBlocks/Security.Tests/Security.Tests.csproj",
             "-c", "Release", "--nologo"],
            output, "security-baseline"))
        steps.append(run_command(
            "trip-trust-closure",
            "C-W13-M01/M02 notification-loss convergence and capture-failure receipt; Trip domain/snapshots",
            [dotnet, "test", "backend/tests/Trip.Tests/Trip.Tests.csproj",
             "-c", "Release", "--nologo", "--filter",
             "FullyQualifiedName~Trip.Tests.TrustClosure|FullyQualifiedName~Trip.Tests.Domain|FullyQualifiedName~Trip.Tests.Fixtures"],
            output, "trip-trust-closure"))
        steps.append(run_command(
            "payment-contracts",
            "Payment receipt/operation contract proofs used by the capture-failure receipt",
            [dotnet, "test", "backend/tests/Payment.Tests/Payment.Tests.csproj",
             "-c", "Release", "--nologo", "--filter",
             "FullyQualifiedName~Payment.Tests.PaymentContractTests|FullyQualifiedName~Payment.Tests.PaymentOperationTests|FullyQualifiedName~Payment.Tests.PaymentTelemetryTests"],
            output, "payment-contracts"))
        steps.append(run_command(
            "notification-fcm-unit",
            "C-W13-M03 FCM payload and forced-failure unit proofs",
            [dotnet, "test", "backend/tests/Notification.Tests/Notification.Tests.csproj",
             "-c", "Release", "--nologo", "--filter", "FullyQualifiedName~Notification.Tests.FcmSenderTests"],
            output, "notification-fcm-unit"))

    # PIN privacy scan: self-test, then every retained artifact and existing evidence.
    pin_script = ROOT / "scripts/security/scan-pin-privacy.py"
    pin_paths = [ROOT / "evidence", output]
    pin_command = [sys.executable, str(pin_script), "--self-test", "--json"]
    for path in pin_paths:
        pin_command += ["--path", str(path)]
    pin = run_command("pin-privacy", "C-W13-M03 clear-PIN scan (self-test + artifacts)",
                      pin_command, output)
    steps.append(pin)
    try:
        pin_result = json.loads((output / "pin-privacy.log").read_text(encoding="utf-8")
                                .split("\n", 1)[1])
    except Exception:
        pin_result = {"status": "UNPARSEABLE"}

    secrets = secret_scan()
    write_json(output / "secret-scan.json", secrets)

    # Plan-only harness validation. No Docker is started and no performance result is created.
    plan_command = [sys.executable, str(ROOT / "scripts/perf/run-c-w13-consumer-profile.py"),
                    "plan", "--run-id", args.run_id, "--output-dir", str(output / "profile-plan")]
    steps.append(run_command("profile-plan", "C-W13-01/02 profile plan validation (not performance evidence)",
                             plan_command, output))

    unexecuted["perf-consumer-scaling"] = not_executed(
        "Docker daemon unavailable" if not docker_ok else
        "Run with a built Payment image: C_W13_PAYMENT_IMAGE=<image> python scripts/perf/run-c-w13-consumer-profile.py scaling")
    unexecuted["perf-backlog-drain"] = not_executed(
        "Docker daemon unavailable" if not docker_ok else
        "Run with a built Payment image: C_W13_PAYMENT_IMAGE=<image> python scripts/perf/run-c-w13-consumer-profile.py backlog")
    unexecuted["notification-cross-db-isolation"] = not_executed(
        "Requires Docker/PostgreSQL: NotificationStoreTests")
    unexecuted["payment-commit-before-ack"] = not_executed(
        "Requires Docker/PostgreSQL: PaymentInboxTests")
    unexecuted["trip-saga-capture-integration"] = not_executed(
        "Requires Docker/PostgreSQL: TripSagaIntegrationTests.Completed_trip_never_regresses_under_capture_events")
    unexecuted["android-jvm"] = not_executed(
        "Android JVM evidence is D-owned and was not run in this C worktree")
    unexecuted["android-device-two-device"] = not_executed(
        "No emulator/device run; not claimed")
    unexecuted["live-fcm-delivery"] = not_executed(
        "No Firebase project/device; HTTP adapter failure proof only")
    unexecuted["ab-d-review"] = not_executed(
        "C-W13-07 A/B/D human review has not occurred")
    unexecuted["remote-ci"] = not_executed(
        "No push/merge/remote CI in this isolated worktree")

    perf = perf_evidence()
    if perf["scalingRuns"]:
        unexecuted.pop("perf-consumer-scaling", None)
    if perf["backlogRuns"]:
        unexecuted.pop("perf-backlog-drain", None)

    if args.with_containers and docker_ok:
        steps.append(run_command(
            "payment-inbox-containers",
            "C-W13-05 duplicate/commit-before-ACK proof on real PostgreSQL/RabbitMQ",
            [dotnet, "test", "backend/tests/Payment.Tests/Payment.Tests.csproj",
             "-c", "Release", "--nologo", "--filter", "FullyQualifiedName~PaymentInboxTests"],
            output, "payment-inbox-containers"))
        steps.append(run_command(
            "notification-containers",
            "C-W13-M01 cross-database notification failure and delivery dedup",
            [dotnet, "test", "backend/tests/Notification.Tests/Notification.Tests.csproj",
             "-c", "Release", "--nologo", "--filter",
             "FullyQualifiedName~NotificationPipelineTests|FullyQualifiedName~NotificationStoreTests"],
            output, "notification-containers"))
        unexecuted.pop("payment-commit-before-ack", None)
        unexecuted.pop("notification-cross-db-isolation", None)

    failed = [step for step in steps if step["status"] != "PASS"]
    perf_failed = bool(perf["failures"]) or any(
        not run["allInvariantsPass"] for run in perf["runMetadata"]) or any(
        not run["invariantsPass"] for run in perf["backlogRuns"])
    overall = "FAILED" if failed or perf_failed or secrets["status"] != "CLEAN" or \
        pin_result.get("scan", {}).get("status") != "CLEAN" else "PASS_WITH_UNEXECUTED_GATES"
    gates = {
        "runId": args.run_id,
        "timestampUtc": utc_now(),
        "commit": git("rev-parse", "HEAD"),
        "branch": git("branch", "--show-current"),
        "worktreeDirty": bool(git("status", "--porcelain")),
        "overall": overall,
        "environment": {
            "python": sys.version.split()[0],
            "dotnet": subprocess.run([dotnet, "--version"], capture_output=True, text=True).stdout.strip()
            if dotnet else None,
            "dockerAvailable": docker_ok,
            "dockerDetail": docker_detail,
        },
        "steps": steps,
        "pinPrivacyScan": pin_result,
        "secretScan": secrets,
        "perfEvidence": perf,
        "unexecutedGates": unexecuted,
        "notClaimed": [
            "performance conclusion (B owns interpretation)",
            "live FCM delivery or device receipt rendering",
            "two-device run",
            "A/B/D human review",
            "remote CI",
        ],
    }
    write_json(output / "gates.json", gates)

    artifacts = []
    for path in sorted(output.rglob("*")):
        if path.is_file() and path.name != "evidence-manifest.json":
            artifacts.append({
                "path": str(path.relative_to(output)).replace("\\", "/"),
                "bytes": path.stat().st_size,
                "sha256": sha256(path),
            })
    profile_dir = ROOT / "infra/experiments/w13/consumer-profiles"
    for path in sorted(profile_dir.glob("*.json")):
        artifacts.append({
            "path": str(path.relative_to(ROOT)).replace("\\", "/"),
            "bytes": path.stat().st_size,
            "sha256": sha256(path),
        })
    raw_dir = ROOT / "evidence/member-c/w13-experiments/raw"
    if raw_dir.is_dir():
        for path in sorted(raw_dir.rglob("*")):
            if path.is_file():
                artifacts.append({
                    "path": str(path.relative_to(ROOT)).replace("\\", "/"),
                    "bytes": path.stat().st_size,
                    "sha256": sha256(path),
                })
    manifest = {
        "runId": args.run_id,
        "commit": gates["commit"],
        "overall": overall,
        "artifacts": artifacts,
        "note": "Hashes cover this validation bundle and the frozen experiment profiles; no payload or credential is retained.",
    }
    write_json(output / "evidence-manifest.json", manifest)

    print(json.dumps({
        "output": str(output),
        "overall": overall,
        "steps": {step["id"]: step["status"] for step in steps},
        "pinScan": pin_result.get("scan", {}).get("status"),
        "secretScan": secrets["status"],
        "unexecuted": sorted(unexecuted),
    }, indent=2))
    return 0 if overall != "FAILED" else 1


if __name__ == "__main__":
    sys.exit(main())
