#!/usr/bin/env python3
"""Negative controls mutate copies of real results, never benchmark raw sources.

Every case invokes the exact gate CLI used by the real runners and preserves
its input, audit and process output. These are UNIT/COMPONENT harness tests.
"""
import copy
import argparse
import csv
import hashlib
import io
import json
import pathlib
import shutil
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve()
ROOT = HERE.parents[1]
OUT = ROOT / "runner-negative-controls" / "component-v2"
GATE = HERE.with_name("benchmark-gates.py")


def main():
    global OUT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", type=pathlib.Path, default=OUT)
    OUT = parser.parse_args().output_dir
    if OUT.exists():
        raise SystemExit("Refusing to overwrite retained controls")
    OUT.mkdir(parents=True)
    k6 = json.loads((ROOT / "k6-results/repair-run2/summary-r50.json").read_text())
    db = json.loads((ROOT / "k6-results/repair-run2/db-r50.json").read_text())
    consumer = json.loads((ROOT / "corrected-consumer-results/repair-run1/consumer-scaling/consumers-1.json").read_text())
    cases = []

    def run_case(name, kind="k6", mutate=None, expected=3, extra=None, corrupt=False):
        folder = OUT / name
        folder.mkdir()
        data, database = copy.deepcopy(k6 if kind == "k6" else consumer), copy.deepcopy(db)
        if mutate:
            mutate(data, database)
        result = folder / "result.json"
        result.write_text("{broken" if corrupt else json.dumps(data, indent=2) + "\n", encoding="utf8")
        (folder / "database.json").write_text(json.dumps(database, indent=2) + "\n", encoding="utf8")
        command = [sys.executable, str(GATE), kind, str(result), "--output", str(folder / "audit.json")]
        if kind == "k6":
            command += ["--db", str(folder / "database.json"), "--rate", "50", "--seconds", "10"]
        command += extra or []
        process = subprocess.run(command, capture_output=True, text=True)
        (folder / "process.log").write_text(process.stdout + process.stderr, encoding="utf8")
        (folder / "process.exit").write_text(str(process.returncode) + "\n")
        case = {"name": name, "expectedExit": expected, "actualExit": process.returncode,
                "pass": process.returncode == expected, "evidenceLevel": "UNIT/COMPONENT"}
        cases.append(case)
        if not case["pass"]:
            raise AssertionError(f"Control {name} returned {process.returncode}, expected {expected}")

    run_case("positive-k6", expected=0)
    run_case("positive-consumer", kind="consumer", expected=0)
    run_case("k6-nonzero-exit", extra=["--exit-status", "99"])
    run_case("latency-threshold", extra=["--p95-ms", "0.001"])
    run_case("http-error-rate", mutate=lambda d, b: d["metrics"]["http_req_failed"].update(value=0.1))
    run_case("dropped-iterations", mutate=lambda d, b: d["metrics"]["dropped_iterations"].update(count=1))
    run_case("incorrect-database-count", mutate=lambda d, b: b.update(history=b["history"] - 1))
    run_case("duplicate-active-reservation", mutate=lambda d, b: b.update(duplicates=1))
    run_case("offered-workload-mismatch", mutate=lambda d, b: d["metrics"]["iterations"].update(count=1))
    run_case("unknown-response", mutate=lambda d, b: d["metrics"]["unknown_responses"].update(count=1))
    run_case("consumer-drain-timeout", kind="consumer", mutate=lambda d, b: d.update(drainTimedOut=True))
    run_case("missing-receipt", kind="consumer", mutate=lambda d, b: d["counts"].update(receipts=0))
    run_case("nonempty-final-queue", kind="consumer", mutate=lambda d, b: d["queueAtEnd"].update(ready=1, messages=1))
    run_case("nonempty-unacked", kind="consumer", mutate=lambda d, b: d["queueAtEnd"].update(unacked=1))
    run_case("missing-required-statistic", kind="consumer", mutate=lambda d, b: d["redelivery"].update(end=None), expected=2)
    run_case("consumer-duplicate-effect", kind="consumer", mutate=lambda d, b: d.update(duplicateBusinessEffects=1))
    run_case("corrupt-result-file", corrupt=True, expected=2)

    publication = OUT / "statistics-mean-as-median"
    publication.mkdir()
    names = ["corrected-progressive-statistics.csv", "corrected-compute-ratios.csv",
             "corrected-uncapped-statistics.csv", "corrected-progressive-summary.md"]
    for name in names:
        shutil.copyfile(ROOT / name, publication / name)
    target = publication / names[0]
    rows = list(csv.DictReader(io.StringIO(target.read_text())))
    for row in rows:
        row["mean_run_median_distance_m"] = row["mean_run_mean_distance_m"]
    with target.open("w", newline="", encoding="utf8") as stream:
        writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    process = subprocess.run([sys.executable, str(HERE.with_name("check-progressive-statistics.py")),
                              "--check", "--publication-dir", str(publication),
                              "--audit-output", str(publication / "audit.json")], capture_output=True, text=True)
    (publication / "process.log").write_text(process.stdout + process.stderr, encoding="utf8")
    cases.append({"name": "statistics-mean-as-median", "expectedExit": 1, "actualExit": process.returncode,
                  "pass": process.returncode == 1, "evidenceLevel": "UNIT/COMPONENT"})
    if process.returncode != 1:
        raise AssertionError("Statistics checker accepted a mean presented as median")
    (OUT / "summary.json").write_text(json.dumps({"status": "PASS", "cases": cases,
        "gateSha256": hashlib.sha256(GATE.read_bytes()).hexdigest(),
        "source": "copies of real repair-run2 k6 and repair-run1 consumer records"}, indent=2) + "\n", encoding="utf8")
    print(f"PASS: {len(cases)} executable positive/negative controls; artifacts {OUT}")


if __name__ == "__main__":
    main()
