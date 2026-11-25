#!/usr/bin/env python3
"""C-W13-M03: clear-Pickup-PIN privacy scan for generic artifacts.

Scope is deliberately logs/traces/FCM evidence/test artifacts, not source or
normative docs. The scanner reports file/line and a reason, never the matched
value, so a positive finding cannot copy the secret into a new log.

Detected:
  - JSON/object keys named pin, clearPin, pickupPin, pinCode, pin_code;
  - key/value assignments whose value is a 4-8 digit clear PIN.
Safe names such as `p95`, `pinned`, `spin`, or `pinVerified` do not match.
"""
from __future__ import annotations

import argparse
import json
import pathlib
import re
import sys
import tempfile

TEXT_SUFFIXES = {
    ".log", ".txt", ".json", ".jsonl", ".trx", ".xml", ".csv", ".yaml", ".yml",
    ".md", ".out", ".err", ".trace", ".har",
}
KEY_PATTERN = re.compile(
    r'(?i)["\'](?:clear[_-]?pin|pickup[_-]?pin|pin[_-]?code|pin)["\']\s*:')
VALUE_PATTERN = re.compile(
    r'(?i)\b(?:clear[_-]?pin|pickup[_-]?pin|pin[_-]?code|pin)\b\s*[=:]\s*["\']?[0-9]{4,8}\b')
MAX_BYTES = 2 * 1024 * 1024


def candidate_files(paths: list[pathlib.Path]) -> list[pathlib.Path]:
    files: list[pathlib.Path] = []
    for root in paths:
        if not root.exists():
            continue
        if root.is_file():
            if root.suffix.lower() in TEXT_SUFFIXES:
                files.append(root)
            continue
        for path in root.rglob("*"):
            if path.is_file() and path.suffix.lower() in TEXT_SUFFIXES:
                try:
                    if path.stat().st_size <= MAX_BYTES:
                        files.append(path)
                except OSError:
                    continue
    return sorted(set(files))


def scan(paths: list[pathlib.Path]) -> dict:
    matches = []
    scanned = 0
    for path in candidate_files(paths):
        try:
            text = path.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        scanned += 1
        for number, line in enumerate(text.splitlines(), 1):
            if KEY_PATTERN.search(line):
                matches.append({"path": str(path), "line": number, "reason": "forbidden PIN property key"})
            elif VALUE_PATTERN.search(line):
                matches.append({"path": str(path), "line": number, "reason": "clear PIN-looking value"})
    return {
        "status": "LEAK" if matches else "CLEAN",
        "scannedFiles": scanned,
        "matches": matches,
        "matchCount": len(matches),
        "scope": [str(path) for path in paths],
    }


def self_test() -> dict:
    with tempfile.TemporaryDirectory(prefix="c-w13-pin-scan-") as temp:
        root = pathlib.Path(temp)
        (root / "safe.log").write_text(
            "resourceType=Trip pinVerified=false p95=120 spin=9 amount=1234 notificationId=abc\n",
            encoding="utf-8")
        result = scan([root])
        if result["status"] != "CLEAN":
            raise SystemExit("self-test failed: safe sample was flagged")
        (root / "leak.json").write_text('{"pickupPin":"482913"}\n', encoding="utf-8")
        result = scan([root])
        if result["status"] != "LEAK" or result["matchCount"] < 1:
            raise SystemExit("self-test failed: planted clear PIN was not detected")
        if "482913" in json.dumps(result):
            raise SystemExit("self-test failed: scanner output copied the value")
    return {"status": "SELF_TEST_PASS", "detectsPlantedLeak": True, "safeSampleIgnored": True}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--path", action="append", type=pathlib.Path, default=[])
    parser.add_argument("--json", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args(argv)

    results = {}
    if args.self_test:
        results["selfTest"] = self_test()
    if args.path:
        results["scan"] = scan(args.path)
    if not results:
        parser.error("provide --path and/or --self-test")
    if args.json:
        print(json.dumps(results, indent=2))
    else:
        if "selfTest" in results:
            print("PIN privacy scanner self-test passed.")
        if "scan" in results:
            result = results["scan"]
            print(f"PIN privacy scan: {result['status']} ({result['scannedFiles']} files, {result['matchCount']} matches)")
            for match in result["matches"]:
                print(f"  {match['path']}:{match['line']} - {match['reason']}")
    if "scan" in results and results["scan"]["status"] != "CLEAN":
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
