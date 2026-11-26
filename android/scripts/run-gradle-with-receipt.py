"""Run one Android Gradle gate and retain its original, run-specific receipts.

Receipts default to android/build/test-receipts (ignored by Git). Review logcat
and Gradle logs for private data before copying any receipt into tracked evidence.
"""

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import uuid
import xml.etree.ElementTree as ET


ANDROID = Path(__file__).resolve().parents[1]
REPO = ANDROID.parent
MODULES = ("app", "data", "domain", "presentation")


def utc_now():
    return datetime.now(timezone.utc).isoformat()


def command_output(argv, cwd=REPO):
    try:
        result = subprocess.run(argv, cwd=cwd, capture_output=True, text=True,
                                encoding="utf-8", errors="replace", timeout=20, check=False)
        return {"exitCode": result.returncode, "stdout": result.stdout.strip(),
                "stderr": result.stderr.strip()}
    except (OSError, subprocess.TimeoutExpired) as exc:
        return {"exitCode": None, "error": str(exc)}


def xml_paths():
    paths = []
    for module in MODULES:
        build = ANDROID / module / "build"
        for subdir in ("test-results", "outputs/androidTest-results/connected"):
            root = build / subdir
            if root.is_dir():
                paths.extend(root.rglob("*.xml"))
    return sorted(set(paths))


def file_state(path):
    stat = path.stat()
    return (stat.st_mtime_ns, stat.st_size, hashlib.sha256(path.read_bytes()).hexdigest())


def select_device(adb, requested_serial):
    devices = command_output([adb, "devices", "-l"])
    online = []
    if devices["exitCode"] == 0:
        for line in devices["stdout"].splitlines()[1:]:
            fields = line.split()
            if len(fields) >= 2 and fields[1] == "device":
                online.append(fields[0])
    serial = requested_serial or (online[0] if len(online) == 1 else None)
    if serial not in online:
        return {"serial": serial, "online": False, "available": online,
                "adbDevices": devices}
    prefix = [adb, "-s", serial]
    queries = {
        "api": ["shell", "getprop", "ro.build.version.sdk"],
        "renderer": ["shell", "getprop", "debug.hwui.renderer"],
        "density": ["shell", "wm", "density"],
        "display": ["shell", "wm", "size"],
        "displayDetails": ["shell", "dumpsys", "display"],
        "navigationMode": ["shell", "settings", "get", "secure", "navigation_mode"],
        "fontScale": ["shell", "settings", "get", "system", "font_scale"],
    }
    return {"serial": serial, "online": True,
            "observations": {key: command_output(prefix + args) for key, args in queries.items()}}


def copy_new_xml(before, receipt):
    records = []
    for source in xml_paths():
        state = file_state(source)
        if before.get(source) == state:
            continue
        relative = source.relative_to(ANDROID)
        destination = receipt / "xml" / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, destination)
        records.append({"path": (Path("xml") / relative).as_posix(),
                        "sha256": state[2], "size": state[1]})
    return records


def summarize_xml(receipt, records):
    identities = []
    failures = errors = skipped = 0
    parse_errors = []
    for record in records:
        path = receipt / record["path"]
        try:
            root = ET.parse(path).getroot()
            for case in root.iter("testcase"):
                identity = f"{case.get('classname', '')}#{case.get('name', '')}"
                identities.append({"xml": record["path"], "id": identity})
                tags = {child.tag for child in case}
                if "error" in tags:
                    errors += 1
                elif "failure" in tags:
                    failures += 1
                elif "skipped" in tags:
                    skipped += 1
        except ET.ParseError as exc:
            parse_errors.append({"xml": record["path"], "error": str(exc)})
    return {"started": len(identities), "passed": len(identities) - failures - errors - skipped,
            "failures": failures, "errors": errors, "skipped": skipped,
            "identities": identities, "parseErrors": parse_errors}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--task", action="append", required=True,
                        help="Gradle task, e.g. :presentation:connectedDebugAndroidTest")
    parser.add_argument("--serial", help="ADB serial; required when multiple devices are online")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--output-root", type=Path, default=ANDROID / "build" / "test-receipts")
    args = parser.parse_args(argv)

    run_id = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-" + uuid.uuid4().hex[:8]
    receipt = args.output_root.resolve() / run_id
    receipt.mkdir(parents=True, exist_ok=False)
    gradle = str(ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    gradle_command = [gradle, *args.task, "--rerun-tasks", "--no-build-cache",
                      "--no-daemon", "--console=plain"]
    connected = any("connected" in task.lower() for task in args.task)
    device = select_device(args.adb, args.serial)
    before = {path: file_state(path) for path in xml_paths()}
    metadata = {
        "receiptVersion": 1, "runId": run_id, "source": {
            "head": command_output(["git", "rev-parse", "HEAD"])["stdout"],
            "tree": command_output(["git", "rev-parse", "HEAD^{tree}"])["stdout"],
            "dirty": bool(command_output(["git", "status", "--porcelain"])["stdout"]),
        },
        "gradleCommand": gradle_command, "device": device, "startedUtc": utc_now(),
    }
    exit_code = 2
    with (receipt / "gradle.txt").open("w", encoding="utf-8") as log:
        if connected and not device["online"]:
            log.write("Connected test not started: exactly one online device or --serial is required.\n")
        else:
            env = os.environ.copy()
            if device["online"]:
                env["ANDROID_SERIAL"] = device["serial"]
            try:
                process = subprocess.Popen(gradle_command, cwd=ANDROID, env=env,
                                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                           text=True, encoding="utf-8", errors="replace")
                for line in process.stdout:
                    log.write(line)
                    log.flush()
                    sys.stdout.write(line)
                exit_code = process.wait()
            except OSError as exc:
                log.write(f"Gradle launch failed: {exc}\n")
    records = copy_new_xml(before, receipt)
    metadata["xml"] = records
    metadata["testSummary"] = summarize_xml(receipt, records)
    if device["online"]:
        logcat = command_output([args.adb, "-s", device["serial"], "logcat", "-d", "-t", "3000"])
        (receipt / "logcat.txt").write_text(logcat.get("stdout", "") + "\n" +
                                            logcat.get("stderr", ""), encoding="utf-8")
        metadata["logcatExitCode"] = logcat["exitCode"]
    else:
        metadata["logcatExitCode"] = None
    metadata["endedUtc"] = utc_now()
    metadata["gradleExitCode"] = exit_code
    metadata["logFiles"] = [
        {"path": path.name, "size": path.stat().st_size,
         "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
        for path in (receipt / "gradle.txt", receipt / "logcat.txt") if path.is_file()
    ]
    requires_xml = any("test" in task.lower() for task in args.task)
    metadata["xmlStatus"] = "PRESENT" if records else "MISSING"
    metadata["result"] = ("PASS" if exit_code == 0 and not metadata["testSummary"]["parseErrors"]
                          and (records or not requires_xml) else "FAIL")
    (receipt / "receipt.json").write_text(json.dumps(metadata, indent=2), encoding="utf-8")
    print(f"Receipt: {receipt}")
    return exit_code if exit_code != 0 else (0 if metadata["result"] == "PASS" else 2)


if __name__ == "__main__":
    raise SystemExit(main())
