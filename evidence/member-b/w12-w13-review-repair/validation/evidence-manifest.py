#!/usr/bin/env python3
"""Inventory exact repair-evidence bytes; never rewrite historical manifests."""
import argparse
import datetime as dt
import hashlib
import json
import pathlib
import platform
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MANIFEST = ROOT / "evidence-manifest.json"
SOURCE = "5a10d8f04207ddb6dcc0d3d9e417220b8cf87df7"


def artifacts():
    return sorted(p for p in ROOT.rglob("*") if p.is_file() and p != MANIFEST and
                  "__pycache__" not in p.parts and p.suffix not in (".pyc", ".tmp"))


def lineage(path):
    name = path.relative_to(ROOT).as_posix()
    for run in ("repair-run1", "repair-run2", "drain-timeout-negative-v2", "drain-timeout-negative"):
        if f"/{run}/" in name:
            record = ROOT / "w13/corrected-consumer-results" / run / "consumer-scaling/consumers-1.json"
            if record.exists():
                source = json.loads(record.read_text()).get("metadata", {}).get("commit")
                if source and source != "unknown":
                    return source, "EXPLORATORY_WORKING_TREE_HARNESS"
    if "original-w12-evidence.zip" in name:
        return "f6372c4757a6a4e239e07e2cf6bc2f0f6d033337", "ORIGINAL_BYTE_SNAPSHOT"
    if "original-w13-evidence.zip" in name or "legacy-k6-exit/" in name:
        return "1bf85164c19ea93419a030ab119572786069d217", "ORIGINAL_SOURCE_CONTROL"
    if any(part in name for part in ("r1-before", "r3-before", "r3-driver-negative", "r3-matching-negative", "r6-original-invalid")):
        return "1bf85164c19ea93419a030ab119572786069d217", "ORIGINAL_SOURCE_REGRESSION_CONTROL"
    if "pre-timeout-provenance-audit/" in name or "/verified-source/" in name or "/fresh-simulation/" in name:
        return "617879da7f6380fe8d508cd4f0eb3003261f60e1", "SUPERSEDED_EXECUTION"
    if "r2-before" in name:
        return "1bc1078", "DEFECTIVE_BREAKER_CONTROL"
    if "r1-after" in name:
        return "1bc1078", "FOCUSED_WORKING_TREE_PROOF"
    if "r2-after" in name:
        return "370e12f", "FOCUSED_WORKING_TREE_PROOF"
    if name.startswith("validation/w12-") or "r3-driver-after" in name or "r3-matching-after" in name:
        return "4bf78a8", "INITIAL_INTEGRATED_W12_PROOF"
    if "budget-provenance-before" in name:
        return "617879d", "OLD_ADAPTER_WITH_NEW_REGRESSION_ORACLE"
    if "budget-provenance-after" in name:
        return "030b810", "FOCUSED_TIMEOUT_PROVENANCE_PROOF"
    if name.startswith("validation/r6-"):
        return "d2814e3", "SIMULATION_EXPORT_CONTROL"
    if name.startswith("validation/image-build-") or name == "validation/image-identities.json":
        return "44d7101", "INITIAL_SOURCE_IMAGE_RECEIPT"
    if any(part in name for part in ("consumer-repair-run1", "k6-repair-run1", "k6-repair-run2", "k6-live-threshold-negative", "consumer-live-drain-timeout")):
        return "c08293b", "EXPLORATORY_EXECUTION_SEE_CORRECTION_LEDGER"
    if any(part in name for part in ("/repair-run1/", "/repair-run2/", "/threshold-negative/", "/drain-timeout-negative")):
        return "c08293bdd1e56ba7247a256bcdd6815b0aa466b3", "EXPLORATORY_WORKING_TREE_HARNESS"
    if "component-v" in name:
        return "290970d", "COMPONENT_NEGATIVE_CONTROL"
    return SOURCE, "FINAL_REVISION_CONTEXT"


def digest(path):
    data = path.read_bytes()
    return len(data), hashlib.sha256(data).hexdigest()


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--write", action="store_true")
args = parser.parse_args()
if args.write:
    entries = []
    resolved_sources = {}
    for path in artifacts():
        size, sha = digest(path)
        source, state = lineage(path)
        if source not in resolved_sources:
            resolved_sources[source] = subprocess.check_output(["git", "rev-parse", source], cwd=ROOT, text=True).strip()
        source = resolved_sources[source]
        entries.append({"path": path.relative_to(ROOT).as_posix(), "bytes": size,
                        "sha256": sha, "source_sha": source, "record_role": state,
                        "execution_environment": "local-windows-docker-sdk-and-jvm"})
    data = {"revision": "member-b-w12-w13-review-repair", "source_sha": SOURCE,
            "source_tree": subprocess.check_output(["git", "rev-parse", SOURCE + "^{tree}"], cwd=ROOT, text=True).strip(),
            "generatedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
            "execution_environment": {"host": platform.platform(), "python": platform.python_version(),
                "sdk": "mcr.microsoft.com/dotnet/sdk:10.0.402", "clientTimezone": "Asia/Saigon",
                "infrastructureVersions": "validation/final-environment.json"},
            "lineage_note": "Original manifests are unchanged. Byte-exact archives validate 15/245 authored records; 66 W13 CRLF/LF Git differences are documented. Exploratory working-tree harness records are not final-source acceptance. Final executions and immutable image IDs identify accepted source explicitly.",
            "artifact_count": len(entries), "total_bytes": sum(e["bytes"] for e in entries), "artifacts": entries}
    MANIFEST.write_text(json.dumps(data, indent=2) + "\n", encoding="utf8")
else:
    data = json.loads(MANIFEST.read_text(encoding="utf8"))
    expected = {entry["path"] for entry in data["artifacts"]}
    actual = {p.relative_to(ROOT).as_posix() for p in artifacts()}
    errors = []
    if expected != actual:
        errors.append({"missing": sorted(expected - actual), "unlisted": sorted(actual - expected)})
    for entry in data["artifacts"]:
        path = ROOT / entry["path"]
        if not path.resolve().is_relative_to(ROOT.resolve()) or not path.exists() or digest(path) != (entry["bytes"], entry["sha256"]):
            errors.append(entry["path"])
    if len(data["artifacts"]) != data["artifact_count"] or sum(e["bytes"] for e in data["artifacts"]) != data["total_bytes"]:
        errors.append("Manifest totals inconsistent")
    print(json.dumps({"status": "FAIL" if errors else "PASS", "artifacts": data["artifact_count"],
                      "bytes": data["total_bytes"], "errors": errors}))
    sys.exit(1 if errors else 0)
