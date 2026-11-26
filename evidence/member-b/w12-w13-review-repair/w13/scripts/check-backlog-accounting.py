#!/usr/bin/env python3
"""Publish a retrospective accounting check, never an independent forecast."""
import argparse
import csv
import io
import json
import math
import pathlib

HERE = pathlib.Path(__file__).resolve()
ROOT = HERE.parents[3] / "w13-performance" / "backlog-recovery" / "raw-results"
OUTPUT = HERE.parents[1]


def outputs():
    rows = []
    for path in sorted(ROOT.glob("run*/backlog-recovery.json")):
        data = json.loads(path.read_text())
        duration = data["drainSeconds"]
        completed = data["counts"]["inputs"] - data["inputsAtConsumerAttach"]["inputs"]
        arrivals = data["published"]["routed"] - data["routedAtConsumerAttach"]
        backlog = data["routedAtConsumerAttach"] - data["inputsAtConsumerAttach"]["inputs"]
        mu = completed / duration
        effective = arrivals / duration
        identity = backlog / (mu - effective)
        if not math.isclose(identity, duration, rel_tol=1e-12):
            raise ValueError(f"Inconsistent final accounting in {path}")
        rows.append({"run": path.parent.name, "observed_backlog": backlog,
                     "observed_drain_seconds": duration, "completed_during_drain": completed,
                     "arrivals_during_drain": arrivals, "retrospective_mu": mu,
                     "retrospective_lambda": effective, "accounting_identity_seconds": identity,
                     "independent_prediction": "NOT_MEASURED"})
    if len(rows) != 3:
        raise ValueError("Expected three retained historical runs")
    target = io.StringIO(newline="")
    writer = csv.DictWriter(target, fieldnames=list(rows[0]), lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
    text = """# Corrected E04 — Consumer absence and backlog recovery

This revision corrects interpretation of the three immutable historical runs.
RabbitMQ itself was not stopped. Consumers were absent while publishing
continued; this proves durable intake recovery under consumer absence, not
broker node loss, quorum loss, partition tolerance or W14 completion.

## Observed drain and retrospective accounting

| Run | Observed backlog | Observed drain seconds | Completed during drain | Arrivals during drain | Derived service rate | Derived effective arrival rate | Accounting identity seconds |
|---|---:|---:|---:|---:|---:|---:|---:|
"""
    for r in rows:
        text += f"| {r['run']} | {r['observed_backlog']} | {r['observed_drain_seconds']:.9f} | {r['completed_during_drain']} | {r['arrivals_during_drain']} | {r['retrospective_mu']:.9f} | {r['retrospective_lambda']:.9f} | {r['accounting_identity_seconds']:.9f} |\n"
    text += """
The equation is a **retrospective accounting identity**, not an independent
prediction. Both rates divide final accounting totals by the same observed T:
mu = completed/T; lambda_effective = arrivals/T. Because completed minus arrivals
equals the initial backlog B, B/(mu-lambda_effective) must equal T. Agreement
checks arithmetic and accounting consistency; it does not validate capacity or
forecast recovery. Independent recovery prediction is NOT_MEASURED.

Publishing ceased during part of the drain. Treating arrivals as a continuing
50/s stream throughout recovery is inaccurate. Historical queue sampling began
after publisher.join and missed early drain; management and database observations
also lag and are not atomic. The revised runner preserves that sampling boundary
and records polling latency and counter-settling time rather than claiming a
complete queue-time curve.

Each historical run retained 1,000 inputs, rounds and receipts with an empty
final ready/unacked queue. Those counts support durable intake recovery. Historical
redelivery zeros were NOT_MEASURED by a valid detector; they are not retroactively
replaced with invented corrected values. New queue-scoped redelivery controls and
fresh campaign records are published separately in this evidence revision.

The intake experiment does not create Driver reservations or measure completed
assignments. C Payment/Notification topology remains a team dependency.
Original raw data and manifests are unchanged. Regenerate with
`python scripts/check-backlog-accounting.py`; verify with `--check`.
"""
    return {"corrected-backlog-accounting.csv": target.getvalue(),
            "corrected-backlog-interpretation.md": text}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--publication-dir", type=pathlib.Path, default=OUTPUT)
    args = parser.parse_args()
    for name, content in outputs().items():
        path = args.publication_dir / name
        if args.check:
            if not path.exists() or path.read_text(encoding="utf8") != content:
                raise SystemExit(f"FAIL: publication differs from retained raw accounting: {name}")
        else:
            path.write_text(content, encoding="utf8")
    print("PASS: historical drain accounting; independent prediction NOT_MEASURED")
