#!/usr/bin/env python3
"""Run the required Release build and every discovered backend test project."""
import datetime as dt
import argparse
import json
import pathlib
import re
import subprocess
import time
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip())
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--output-dir", type=pathlib.Path, default=pathlib.Path(__file__).resolve().parent)
OUT = parser.parse_args().output_dir.resolve()
OUT.mkdir(parents=True, exist_ok=True)
SOURCE = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
SUMMARY = OUT / "backend-tests-summary.json"
if SUMMARY.exists():
    raise SystemExit("Refusing to overwrite final validation")
BASE = ["docker", "run", "--rm", "--name", "b-repair-final-backend",
        "-v", "b-repair-nuget:/root/.nuget/packages", "-v", ROOT.as_posix() + ":/src", "-v", OUT.as_posix() + ":/results",
        "-v", "/var/run/docker.sock:/var/run/docker.sock", "-w", "/src/backend",
        "-e", "TESTCONTAINERS_RYUK_DISABLED=true", "-e", "TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal",
        "-e", "POSTGRES_TEST_HOST=192.168.65.254", "-e", "REDIS_TEST_HOST=192.168.65.254",
        "mcr.microsoft.com/dotnet/sdk:10.0.402"]
summary = {"sourceCommit": SOURCE, "startedAtUtc": dt.datetime.now(dt.timezone.utc).isoformat(),
           "sdkImage": "mcr.microsoft.com/dotnet/sdk:10.0.402", "projects": []}


def execute(name, command):
    started = time.monotonic()
    path = OUT / (name + ".log")
    with path.open("w", encoding="utf8") as stream:
        result = subprocess.run(BASE + command, stdout=stream, stderr=subprocess.STDOUT)
    return result.returncode, path, time.monotonic() - started


code, path, elapsed = execute("backend-release", ["dotnet", "build", "RideHailing.Backend.slnx", "-c", "Release", "--no-incremental", "-m:1"])
log = path.read_text()
warnings = re.findall(r"(\d+) Warning\(s\)", log)
summary["build"] = {"exit": code, "seconds": elapsed, "warnings": int(warnings[-1]) if warnings else None,
                    "log": path.name, "newNullableWarnings": bool(re.search(r"warning CS86\d+", log))}
SUMMARY.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf8")
print("Release build exit", code, flush=True)
if code:
    raise SystemExit(code)
projects = []
for entry in ET.parse(ROOT / "backend/RideHailing.Backend.slnx").getroot().iter("Project"):
    project = ROOT / "backend" / entry.attrib["Path"]
    packages = ET.parse(project).getroot().iter("PackageReference")
    if any(package.attrib.get("Include") == "Microsoft.NET.Test.Sdk" for package in packages):
        projects.append(project)
summary["discoveredTestProjects"] = [p.relative_to(ROOT / "backend").as_posix() for p in projects]
for project in sorted(projects):
    name = project.stem
    command = ["dotnet", "test", project.relative_to(ROOT / "backend").as_posix(), "-c", "Release", "--no-build", "--no-restore",
               "--logger", f"trx;LogFileName={name}.trx", "--results-directory",
               "/results/trx"]
    code, path, elapsed = execute("full-" + name, command)
    match = re.search(r"(?:Passed|Failed)!\s+- Failed:\s+(\d+), Passed:\s+(\d+), Skipped:\s+(\d+), Total:\s+(\d+)", path.read_text())
    row = {"project": name, "exit": code, "seconds": elapsed, "log": path.name,
           "filter": None, "summaryPresent": match is not None}
    if match:
        row.update(dict(zip(["failed", "passed", "skipped", "total"], map(int, match.groups()))))
    summary["projects"].append(row)
    SUMMARY.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf8")
    print(name, row, flush=True)
summary["totals"] = {field: sum(row.get(field, 0) for row in summary["projects"]) for field in ("passed", "failed", "skipped", "total")}
summary["status"] = "PASS" if summary["projects"] and all(
    row["exit"] == 0 and row["summaryPresent"] and row.get("failed") == 0 and
    row.get("skipped") == 0 and row.get("total", 0) > 0 for row in summary["projects"]) else "FAIL"
summary["completedAtUtc"] = dt.datetime.now(dt.timezone.utc).isoformat()
SUMMARY.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf8")
raise SystemExit(0 if summary["status"] == "PASS" else 1)
