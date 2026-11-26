#!/usr/bin/env python3
"""Executable correctness gates shared by the versioned real benchmark runners.

Exit 2 means measurement/environment failure; exit 3 means an invariant failed.
Raw input is never rewritten. Each invocation retains a separate audit file.
"""
from __future__ import annotations

import argparse
import json
import math
import pathlib
import sys


class MeasurementError(ValueError):
    pass


def number(value, name: str) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value):
        raise MeasurementError(f"NOT_MEASURED or invalid numeric field: {name}")
    return value


def count(value, name: str) -> int:
    value = number(value, name)
    if value < 0 or int(value) != value:
        raise MeasurementError(f"Invalid counter: {name}")
    return int(value)


def k6_errors(data: dict, db: dict, exit_status: int, rate: int, seconds: float,
              p95_ms: float | None = None) -> list[str]:
    metrics = data["metrics"]

    def metric(name: str, field: str = "count"):
        item = metrics[name]
        return number(item.get("values", item)[field], f"{name}.{field}")

    errors = []
    if exit_status != 0:
        errors.append(f"k6 exited {exit_status}")
    for name, item in metrics.items():
        for threshold, result in item.get("thresholds", {}).items():
            # k6 0.54 summary-export booleans mean threshold FAILED when true.
            failed = result if isinstance(result, bool) else not result["ok"]
            if failed:
                errors.append(f"Threshold failed: {name} {threshold}")
    iterations = count(metric("iterations"), "iterations")
    requests = count(metric("http_reqs"), "http_reqs")
    reserved = count(metric("reserved_success"), "reserved_success")
    dropped = count(metric("dropped_iterations"), "dropped_iterations")
    achieved = metric("http_reqs", "rate")
    failure_rate = metric("http_req_failed", "value")
    checks = metric("checks", "value")
    expected = rate * seconds
    gates = [
        (dropped == 0, "Dropped iterations exceed declared zero gate"),
        (expected <= iterations <= expected + 1, "Offered versus achieved iteration count mismatch"),
        (abs(achieved - rate) <= max(rate * 0.02, 1 / seconds),
         "Achieved request rate exceeds 2% or one boundary-iteration quantization tolerance"),
        (requests == iterations == reserved, "Response/iteration/reserved classification mismatch"),
        (failure_rate == 0, "HTTP failure rate exceeds declared zero gate"),
        (checks == 1, "Response checks did not all pass"),
    ]
    for name in ("business_conflicts", "validation_failures", "unknown_responses"):
        gates.append((count(metric(name), name) == 0, f"Unexpected response classification: {name}"))
    for field in ("reserved", "history", "active_history"):
        gates.append((count(db[field], f"db.{field}") == reserved, f"Database {field} differs from successful responses"))
    for field in ("duplicates", "decisions"):
        gates.append((count(db[field], f"db.{field}") == 0, f"Database {field} is nonzero"))
    if p95_ms is not None:
        gates.append((metric("http_req_duration", "p(95)") < p95_ms, "Latency threshold failed"))
    errors.extend(message for passed, message in gates if not passed)
    return errors


def consumer_errors(data: dict) -> list[str]:
    expected = count(data["expectedInputs"], "expectedInputs")
    errors = []
    for field in ("inputs", "rounds", "receipts"):
        if count(data["counts"][field], field) != expected:
            errors.append(f"Expected {expected} durable {field}")
    if count(data["publish"]["routed"], "publish.routed") != expected:
        errors.append("Routed workload differs from expected inputs")
    if data.get("drainTimedOut") or data.get("drainSeconds") is None:
        errors.append("Consumer drain timed out")
    elif not 0 < number(data["drainSeconds"], "drainSeconds") <= number(data["drainTimeoutSeconds"], "drainTimeoutSeconds"):
        errors.append("Consumer drain exceeded its declared bound")
    for field in ("messages", "ready", "unacked"):
        if count(data["queueAtEnd"][field], f"queue.{field}") != 0:
            errors.append(f"Final queue {field} is nonzero")
    effect_difference = number(data["duplicateBusinessEffects"], "input effect difference")
    if effect_difference != 0:
        errors.append("Durable input effect count differs from declared workload")
    measurement = data["redelivery"]
    baseline = count(measurement["baseline"], "redelivery.baseline")
    end = count(measurement["end"], "redelivery.end")
    delta = count(measurement["delta"], "redelivery.delta")
    if measurement["scope"] != "queue-cumulative-counter" or end - baseline != delta:
        errors.append("Redelivery scope/delta is inconsistent")
    if delta != 0:
        errors.append("Unexpected redelivery in ordinary no-redelivery campaign")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kind", choices=("k6", "consumer"))
    parser.add_argument("result", type=pathlib.Path)
    parser.add_argument("--output", type=pathlib.Path, required=True)
    parser.add_argument("--db", type=pathlib.Path)
    parser.add_argument("--exit-status", type=int, default=0)
    parser.add_argument("--rate", type=int, default=50)
    parser.add_argument("--seconds", type=float, default=30)
    parser.add_argument("--p95-ms", type=float)
    args = parser.parse_args()
    try:
        data = json.loads(args.result.read_text(encoding="utf-8-sig"))
        if args.kind == "consumer":
            errors = consumer_errors(data)
        else:
            db = json.loads(args.db.read_text(encoding="utf-8-sig"))
            errors = k6_errors(data, db, args.exit_status, args.rate, args.seconds, args.p95_ms)
        audit = {"status": "INVARIANT_FAILURE" if errors else "PASS", "errors": errors}
        code = 3 if errors else 0
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
        audit = {"status": "ENVIRONMENT_OR_MEASUREMENT_FAILURE", "errors": [str(error)]}
        code = 2
    audit.update({"input": str(args.result), "exit": code})
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(audit, indent=2) + "\n", encoding="utf8")
    print(json.dumps(audit))
    return code


if __name__ == "__main__":
    sys.exit(main())
