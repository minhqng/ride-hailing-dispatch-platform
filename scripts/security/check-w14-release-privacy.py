#!/usr/bin/env python3
"""W14-M01/M03 final release/privacy checks (static, no device or FCM project).

These checks are intentionally narrow and executable:
- test-only faultpoints cannot be enabled outside Testing/Demo;
- release ASP.NET hosts gate /dev routes behind IsDevelopment();
- the notification signal and FCM data payload use the four-field allowlist;
- release Android sources do not reference debug/fault harnesses;
- W14 evidence contains no broker credential or clear PIN field.

They do not replace a Firebase device test, a production deployment review or a
human privacy review.
"""
from __future__ import annotations

import argparse
import datetime as _dt
import json
import pathlib
import re
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]


def text(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8")


def check(checks: list[dict], name: str, ok: bool, detail: str) -> None:
    checks.append({"check": name, "ok": bool(ok), "detail": detail})


def gate_check(checks: list[dict], program: str, route_prefix: str) -> None:
    source = text(ROOT / program)
    gate = source.find("app.Environment.IsDevelopment()")
    route_positions = [match.start() for match in re.finditer(re.escape(route_prefix), source)]
    check(
        checks,
        f"{program} gates {route_prefix} behind IsDevelopment",
        gate >= 0 and bool(route_positions) and all(position > gate for position in route_positions),
        f"gate={gate}, routes={len(route_positions)}",
    )


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--output",
        default="evidence/member-c/w14-rabbit-ha/static-security-checks.json",
        help="repository-relative output file",
    )
    args = parser.parse_args()
    checks: list[dict] = []

    fault_source = text(ROOT / "backend/src/BuildingBlocks/Messaging/FaultPointProvider.cs")
    check(
        checks,
        "faultpoints reject every environment except Testing/Demo",
        'environment is not ("Testing" or "Demo")' in fault_source,
        "FaultPointProvider constructor",
    )
    check(
        checks,
        "faultpoints are disabled by default and have no config switch",
        "bool enabled = false" in fault_source and "IConfiguration" not in fault_source,
        "explicit injection only",
    )
    production_faults = []
    for path in (ROOT / "backend/src").rglob("*.cs"):
        if "Messaging.Tests" in str(path):
            continue
        if "new FaultPointProvider(" in text(path):
            production_faults.append(str(path.relative_to(ROOT)))
    check(
        checks,
        "production source never constructs an enabled fault provider",
        not production_faults,
        ", ".join(production_faults) or "none",
    )

    dev_route_files = sorted(
        path.relative_to(ROOT).as_posix()
        for path in (ROOT / "backend/src").rglob("*.cs")
        if '"/dev/' in text(path)
    )
    check(checks, "development route files were found for gating review",
          dev_route_files == ["backend/src/Gateway/Program.cs", "backend/src/Services/Payment/Program.cs"],
          ", ".join(dev_route_files) or "none")
    for program in dev_route_files:
        gate_check(checks, program, "/dev/")

    signal = text(ROOT / "backend/src/Workers/Notification/NotificationSignal.cs")
    data_block = signal[signal.find("public Dictionary<string, string> Data()"):]
    allowlist = re.findall(r'\["([^"]+)"\]', data_block)
    check(
        checks,
        "FCM data payload is the exact four-field signal allowlist",
        allowlist == ["notificationId", "resourceType", "resourceId", "eventType"],
        ",".join(allowlist),
    )
    check(
        checks,
        "account identifier is not in the FCM data payload",
        "AccountId" not in data_block,
        "AccountId is routing context only",
    )
    check(
        checks,
        "notification source contains no clear PIN or business-success field",
        not re.search(r"pickupPin|clearPin|paymentSuccess|paymentStatus|assignedDriver", signal, re.IGNORECASE),
        "NotificationSignal.cs",
    )

    android_release = [
        path for path in (ROOT / "android").rglob("*")
        if path.is_file() and "src/main" in path.as_posix()
        and path.suffix in {".kt", ".java", ".xml"}
    ]
    forbidden_android = re.compile(
        r"ProcessKillRecoveryProbe|DriverPlatformHarness|FaultPointProvider|force_delivery_failure|/dev/"
    )
    hits = [str(path.relative_to(ROOT)) for path in android_release if forbidden_android.search(text(path))]
    check(checks, "Android release sources exclude debug/fault harnesses", not hits, ", ".join(hits) or "none")

    evidence = ROOT / "evidence/member-c/w14-rabbit-ha"
    evidence_hits = []
    if evidence.is_dir():
        for path in evidence.rglob("*"):
            if not path.is_file() or path.suffix not in {".json", ".md", ".log", ".txt"}:
                continue
            body = text(path)
            if re.search(r"RABBITMQ_(PASSWORD|HA_COOKIE)=[^\s<]", body):
                evidence_hits.append(f"{path.relative_to(ROOT)}:credential-assignment")
            if re.search(r'"(pickupPin|clearPin|pin)"\s*:', body, re.IGNORECASE):
                evidence_hits.append(f"{path.relative_to(ROOT)}:pin-field")
    check(checks, "W14 evidence contains no credential assignment or clear PIN field", not evidence_hits,
          ", ".join(evidence_hits) or "none")

    # Keep the same high-confidence checks as scripts/security/scan-secrets.sh
    # without requiring bash/WSL on the local Windows evidence host.
    tracked = subprocess.check_output(["git", "ls-files"], cwd=ROOT, text=True).splitlines()
    forbidden_files = [
        name for name in tracked
        if re.search(r"(^|/)(\.env|local\.properties|google-services\.json|[^/]+\.(jks|keystore|pfx))$", name)
    ]
    token_pattern = re.compile(
        r"(BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|AIza[0-9A-Za-z_-]{30,}|gh[pousr]_[A-Za-z0-9]{30,})"
    )
    token_hits = []
    for name in tracked:
        if name.endswith(".md") or name == ".env.example":
            continue
        path = ROOT / name
        if not path.is_file() or path.stat().st_size > 2_000_000:
            continue
        try:
            if token_pattern.search(path.read_text(encoding="utf-8", errors="ignore")):
                token_hits.append(name)
        except OSError:
            continue
    check(
        checks,
        "tracked-file secret scan passes",
        not forbidden_files and not token_hits,
        ", ".join(forbidden_files + token_hits) or "no forbidden file or high-confidence token",
    )

    result = {
        "scope": "W14-M01 payload/privacy and W14-M03 release faultpoint gate checks",
        "checkedAtUtc": _dt.datetime.now(_dt.timezone.utc).isoformat(),
        "commit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
        "ok": all(item["ok"] for item in checks),
        "checks": checks,
        "notProven": [
            "Live Firebase project/token/device delivery",
            "Production deployment/IAM validation",
            "Human privacy review of every structured log path",
        ],
    }
    output = ROOT / args.output
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))
    return 0 if result["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
