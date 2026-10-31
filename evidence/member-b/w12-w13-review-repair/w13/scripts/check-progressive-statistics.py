#!/usr/bin/env python3
"""Recompute the revised publication from immutable historical aggregates.

--check verifies every generated table byte. --audit-historical reproduces the
old median-label and universal compute-interval errors and intentionally fails.
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import pathlib
import statistics
import sys

HERE = pathlib.Path(__file__).resolve()
ORIGINAL = HERE.parents[3] / "w13-performance" / "progressive-vs-nearest"
OUTPUT = HERE.parents[1]
FIELDS = {
    "success_rate": "SuccessRate", "attempts": "AvgAttempts",
    "run_mean_distance_m": "AvgFinalDistanceM", "run_median_distance_m": "P50FinalDistanceM",
    "run_p95_distance_m": "P95FinalDistanceM", "policy_compute_ms": "AvgPolicyComputeMs",
    "run_p95_compute_ms": "P95PolicyComputeMs", "stage_s0": "StageS0", "stage_s1": "StageS1",
    "stage_s2": "StageS2", "no_driver": "NoDriver", "stale_excluded": "StaleExcluded",
    "utilization": "Utilization",
}


def csv_text(rows: list[dict]) -> str:
    target = io.StringIO(newline="")
    writer = csv.DictWriter(target, fieldnames=list(rows[0]), lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
    return target.getvalue()


def recompute():
    groups = {}
    for path in sorted((ORIGINAL / "raw-results").glob("dataset-*-*-run*.json")):
        data = json.loads(path.read_text())
        groups.setdefault((data["datasetSize"], data["policy"]), []).append(data["result"])
    if len(groups) != 8 or any(len(runs) != 3 for runs in groups.values()):
        raise ValueError("Expected four sizes, two equal-budget policies and three retained JSON runs each")
    rows = []
    for (size, policy), runs in sorted(groups.items()):
        row = {"dataset_size": size, "policy": policy, "runs": len(runs)}
        for label, field in FIELDS.items():
            row[f"mean_{label}"] = statistics.fmean(run[field] for run in runs)
        for label in ("success_rate", "attempts"):
            row[f"min_{label}"] = min(run[FIELDS[label]] for run in runs)
            row[f"max_{label}"] = max(run[FIELDS[label]] for run in runs)
        row.update({"pooled_median_distance_m": "NOT_MEASURED", "assignment_time_p50_ms": "NOT_MEASURED",
                    "assignment_time_p95_ms": "NOT_MEASURED"})
        rows.append(row)
    by_key = {(row["dataset_size"], row["policy"]): row for row in rows}
    ratios = [{"dataset_size": size, "ratio_of_mean_policy_compute_ms":
               by_key[size, "progressive-s0-s1-s2"]["mean_policy_compute_ms"] /
               by_key[size, "nearest-only"]["mean_policy_compute_ms"]} for size in (50, 100, 300, 500)]
    # Historical uncapped JSON/per-trip observations were not retained. Preserve
    # their separate, explicitly rounded CSV-aggregate lineage.
    with (ORIGINAL / "comparison.csv").open() as source:
        uncapped_runs = [r for r in csv.DictReader(source) if r["policy"] == "nearest-only-uncapped"]
    uncapped = []
    for size in (50, 100, 300, 500):
        runs = [r for r in uncapped_runs if int(r["dataset_size"]) == size]
        if len(runs) != 3:
            raise ValueError("Missing historical uncapped aggregate")
        uncapped.append({"dataset_size": size, "policy": "nearest-only-uncapped", "runs": 3,
                         "mean_success_rate": statistics.fmean(float(r["success_rate"]) for r in runs),
                         "mean_attempts": statistics.fmean(float(r["avg_attempts"]) for r in runs),
                         "mean_run_mean_distance_m": statistics.fmean(float(r["avg_final_distance_m"]) for r in runs),
                         "source": "rounded historical per-run comparison.csv; individual observations unavailable"})
    return rows, by_key, ratios, uncapped


def render(rows, ratios, uncapped) -> str:
    text = """# Corrected Progressive/nearest statistics — evidence revision

Evidence level: DETERMINISTIC_SIMULATION. Equal-budget policies use identical
fixtures, eligibility and authority rules, with 35 maximum attempts. Each mean
below weights the three runs equally. Distance means average assigned Drivers
within each run before averaging runs; they are not pooled observation means.
Run medians/p95s are averaged quantiles, not pooled median/p95. CSV values retain
computed floating-point precision; this table rounds display values to six decimals.

| Drivers | Policy | Mean success rate | Mean attempts | Mean of run mean distance m | Mean of run medians m | Mean of run p95 distance m |
|---|---|---:|---:|---:|---:|---:|
"""
    for r in rows:
        values = [r[k] for k in ("mean_success_rate", "mean_attempts", "mean_run_mean_distance_m",
                                 "mean_run_median_distance_m", "mean_run_p95_distance_m")]
        text += f"| {r['dataset_size']} | {r['policy']} | " + " | ".join(f"{v:.6f}" for v in values) + " |\n"
    text += "\n| Drivers | Policy | Mean compute ms | Mean run p95 compute ms | Mean S0 / S1 / S2 | Mean no-driver | Mean stale excluded | Mean utilization |\n|---|---|---:|---:|---|---:|---:|---:|\n"
    for r in rows:
        text += (f"| {r['dataset_size']} | {r['policy']} | {r['mean_policy_compute_ms']:.6f} | "
                 f"{r['mean_run_p95_compute_ms']:.6f} | {r['mean_stage_s0']:.6f} / {r['mean_stage_s1']:.6f} / {r['mean_stage_s2']:.6f} | "
                 f"{r['mean_no_driver']:.6f} | {r['mean_stale_excluded']:.6f} | {r['mean_utilization']:.6f} |\n")
    text += "\n| Drivers | Progressive / nearest mean compute ratio |\n|---|---:|\n"
    for r in ratios:
        text += f"| {r['dataset_size']} | {r['ratio_of_mean_policy_compute_ms']:.9f} |\n"
    text += """
Compute ratios divide the mean Progressive AvgPolicyComputeMs by the mean nearest
AvgPolicyComputeMs. They do not average per-run ratios. Fixed policy order and
asymmetric warmup/JIT exposure make these exploratory host measurements.

The experiment measures policy computation, not full assignment latency.
Per-trip assignment-time quantiles and pooled distance quantiles are NOT_MEASURED.
The canonical assignment-time requirement remains NOT_MEASURED.

One geographic fixture family is sampled at four sizes, with three authority
seeds per size. These are not three independent geography datasets. Before Driver
consumption, SHA256-first-byte modulo 100 yields 45/256 conflict, 30/256 rejection
and 181/256 success (17.578125%, 11.71875%, 70.703125%); later consumption changes
observed outcomes. The old 15/10/75 probability description was inaccurate.

Equal-attempt comparisons are primary. Under this model Progressive and capped
nearest-only can perform similarly; neither universally dominates. Stage progress
does not establish superiority. The uncapped sensitivity comparison spends more
attempts and can reach farther Drivers. It has different work cost.

## Uncapped sensitivity (rounded historical CSV aggregates)

| Drivers | Mean success rate | Mean attempts | Mean of run mean distance m |
|---|---:|---:|---:|
"""
    for r in uncapped:
        text += f"| {r['dataset_size']} | {r['mean_success_rate']:.6f} | {r['mean_attempts']:.6f} | {r['mean_run_mean_distance_m']:.6f} |\n"
    text += """
Uncapped historical individual observations and JSON results are unavailable;
its source CSV has rounded per-run values. No exact pooled statistics are claimed.
The equal-budget table uses full retained JSON aggregate precision.

## Fixture lineage

| Drivers | Whole fixture-file SHA-256 | Embedded canonical dataset hash |
|---|---|---|
"""
    for size in (50, 100, 300, 500):
        path = ORIGINAL / "fixtures" / f"dataset-{size:03}.json"
        fixture = json.loads(path.read_text())
        text += f"| {size} | {hashlib.sha256(path.read_bytes()).hexdigest()} | {fixture['Hash']} |\n"
    text += """
Embedded hashes cover canonical dataset serialization; whole-file hashes cover
the retained fixture bytes. They are different hash subjects.

Source: historical `../../w13-performance/progressive-vs-nearest/`. Raw files and
the original manifest are unchanged. Regenerate with `python scripts/check-progressive-statistics.py`;
verify with `--check`. `--audit-historical` intentionally exits nonzero to reproduce
the old publication's mean-as-median label and incomplete compute interval.
A/C interpretation review remains PENDING; this is not a production SLO claim.
"""
    return text


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--audit-historical", action="store_true")
    parser.add_argument("--audit-output", type=pathlib.Path)
    parser.add_argument("--publication-dir", type=pathlib.Path, default=OUTPUT)
    args = parser.parse_args()
    rows, by_key, ratios, uncapped = recompute()
    errors = []
    if args.audit_historical:
        for line in (ORIGINAL / "summary.md").read_text(encoding="utf8").splitlines():
            fields = [field.strip() for field in line.split("|")]
            if len(fields) < 7 or not fields[1].isdigit() or fields[2] not in ("nearest-only", "progressive"):
                continue
            key = int(fields[1]), "nearest-only" if fields[2] == "nearest-only" else "progressive-s0-s1-s2"
            published = float(fields[5].split("/")[0])
            actual = by_key[key]["mean_run_median_distance_m"]
            if abs(published - actual) > 0.5:
                errors.append({"dataset": key[0], "policy": key[1], "mislabeled_p50": published, "mean_run_medians": actual})
        if max(r["ratio_of_mean_policy_compute_ms"] for r in ratios) > 1.7:
            errors.append({"error": "Historical universal 1.3–1.7 compute interval excludes a measured dataset"})
    else:
        outputs = {"corrected-progressive-statistics.csv": csv_text(rows),
                   "corrected-compute-ratios.csv": csv_text(ratios),
                   "corrected-uncapped-statistics.csv": csv_text(uncapped),
                   "corrected-progressive-summary.md": render(rows, ratios, uncapped)}
        for name, content in outputs.items():
            path = args.publication_dir / name
            if args.check:
                if not path.exists() or path.read_text(encoding="utf8") != content:
                    errors.append({"error": "Published table differs from immutable raw source", "path": str(path)})
            else:
                path.write_text(content, encoding="utf8")
    audit = {"status": "FAIL" if errors else "PASS", "errors": errors,
             "historical_audit": args.audit_historical, "equal_budget_rows": len(rows), "source": str(ORIGINAL)}
    if args.audit_output:
        args.audit_output.parent.mkdir(parents=True, exist_ok=True)
        args.audit_output.write_text(json.dumps(audit, indent=2) + "\n", encoding="utf8")
    print(json.dumps(audit))
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
