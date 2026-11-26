#!/usr/bin/env python3
"""Read-only F-01 checker for the W14 consumer-absence raw record.

Recomputes the corrected labels and fails if any published value, formula or
preserved final count changes. Does not write to the raw evidence.
"""
from __future__ import annotations

import hashlib
import json
import pathlib
import sys

MEMBER_B = pathlib.Path(__file__).resolve().parents[1]
RAW = MEMBER_B / "w14-ha-mobile" / "raw-results" / "run1" / "consumer-absence.json"
EXPECTED_SHA256 = "05a071bc9508edc83689259c1c01ebba1d63e262d255773778b9727e4a0037a0"


def main() -> int:
    payload = RAW.read_bytes()
    if hashlib.sha256(payload).hexdigest() != EXPECTED_SHA256:
        print("raw consumer-absence.json changed; correction provenance is stale", file=sys.stderr)
        return 1

    data = json.loads(payload)
    published = data["published"]["routed"]
    attach_publish = data["backlogAtAttach"]["publish"]
    observed_backlog = data["observedBacklog"]
    ready = data["backlogAtAttach"]["ready"]
    unacked = data["backlogAtAttach"]["unacked"]
    attach_inputs = published - observed_backlog
    published_after = published - attach_publish
    queue_depth = ready + unacked
    attach_to_final = float(data["drainSeconds"])
    publisher_join_to_final = float(data["drain"]["drain_seconds"])
    attach_to_join = attach_to_final - publisher_join_to_final
    completed = data["counts"]["inputs"] - attach_inputs
    throughput = completed / attach_to_final
    raw_throughput = float(data["serviceRatePerSecond"])
    count_based_depth = attach_publish - attach_inputs

    checks = {
        "source_sha256": True,
        "published_at_attach_snapshot": attach_publish == 660,
        "completed_inputs_at_attach_snapshot": attach_inputs == 180,
        "observed_ready_at_attach": ready == 587,
        "observed_unacked_at_attach": unacked == 4,
        "observed_queue_depth_at_attach": queue_depth == 591,
        "published_after_attach_snapshot": published_after == 340,
        "remaining_total_work_at_attach_including_future_arrivals": observed_backlog == 820,
        "attach_to_final_settlement_seconds": abs(attach_to_final - 15.183) < 1e-9,
        "publisher_join_to_final_settlement_seconds": abs(publisher_join_to_final - 7.607) < 1e-9,
        "attach_to_publisher_join_seconds": abs(attach_to_join - 7.576) < 1e-9,
        "completed_during_attach_to_final": completed == 820,
        "observed_completion_throughput_raw": abs(raw_throughput - 54.0060904512319) < 1e-9,
        "observed_completion_throughput_from_rounded_seconds": abs(throughput - 54.0077718500955) < 1e-9,
        "throughput_rounding_difference": abs(throughput - raw_throughput) < 0.002,
        "count_based_queue_depth_at_attach": count_based_depth == 480,
        "sampled_minus_count_depth": (queue_depth - count_based_depth) == 111,
        "final_inputs": data["counts"]["inputs"] == 1000,
        "final_rounds": data["counts"]["rounds"] == 1000,
        "final_receipts": data["counts"]["receipts"] == 1000,
        "duplicate_business_effects": data["duplicateBusinessEffects"] == 0,
        "audit_violations": data["audit"]["violations"] == [],
        "final_queue": data["finalQueue"]["ready"] == 0 and data["finalQueue"]["unacked"] == 0,
    }
    failed = [name for name, ok in checks.items() if not ok]
    print(json.dumps({
        "source": str(RAW),
        "published_at_attach_snapshot": attach_publish,
        "completed_inputs_at_attach_snapshot": attach_inputs,
        "observed_queue_depth_at_attach": queue_depth,
        "published_after_attach_snapshot": published_after,
        "remaining_total_work_at_attach_including_future_arrivals": observed_backlog,
        "attach_to_final_settlement_seconds": attach_to_final,
        "publisher_join_to_final_settlement_seconds": publisher_join_to_final,
        "observed_completion_throughput_msg_s": raw_throughput,
        "observed_completion_throughput_from_rounded_seconds": throughput,
        "independent_service_capacity": "NOT_MEASURED",
        "failed_checks": failed,
    }, indent=2))
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
