#!/usr/bin/env python3
"""Relevant JVM tests only; no device instrumentation is claimed."""
import datetime as dt
import argparse
import json
import os
import pathlib
import subprocess
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip())
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--output-dir", type=pathlib.Path, default=pathlib.Path(__file__).resolve().parent)
OUT = parser.parse_args().output_dir.resolve()
OUT.mkdir(parents=True, exist_ok=True)
summary_path = OUT / "android-relevant-summary.json"
if summary_path.exists():
    raise SystemExit("Refusing to overwrite final Android validation")
env = os.environ.copy()
env["ANDROID_HOME"] = str(pathlib.Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk")
command = [str(ROOT / "android/gradlew.bat"), ":domain:test", ":data:testDebugUnitTest", "--no-daemon",
           "--max-workers=1", "--no-build-cache", "--rerun-tasks", "-Pkotlin.compiler.execution.strategy=in-process"]
started = dt.datetime.now(dt.timezone.utc).isoformat()
with (OUT / "android-relevant.log").open("w", encoding="utf8") as stream:
    result = subprocess.run(command, cwd=ROOT / "android", env=env, stdout=stream, stderr=subprocess.STDOUT)
rows = []
for module, task in (("domain", "test"), ("data", "testDebugUnitTest")):
    files = sorted((ROOT / f"android/{module}/build/test-results/{task}").glob("TEST-*.xml"))
    totals = dict.fromkeys(("tests", "failures", "errors", "skipped"), 0)
    for path in files:
        suite = ET.parse(path).getroot()
        for field in totals:
            totals[field] += int(suite.attrib.get(field, "0"))
    rows.append({"module": module, "task": task, "xmlFiles": len(files), **totals})
summary = {"sourceCommit": subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip(),
           "startedAtUtc": started, "exit": result.returncode, "suites": rows,
           "evidenceLevel": "UNIT/COMPONENT", "deviceInstrumentation": "NOT_RUN", "dOwnedDiagnosticsScreen": "NOT_RUN"}
summary["status"] = "PASS" if result.returncode == 0 and all(r["xmlFiles"] and r["tests"] and not r["failures"] and not r["errors"] for r in rows) else "FAIL"
summary_path.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf8")
print(json.dumps(summary))
raise SystemExit(0 if summary["status"] == "PASS" else 1)
