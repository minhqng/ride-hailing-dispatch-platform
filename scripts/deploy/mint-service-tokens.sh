#!/usr/bin/env bash
# Mint the three internal HS256 service tokens used by the TỚI pilot stack.
#
# These are NOT end-user credentials. They authenticate Trip -> Driver,
# Driver -> Trip and Matching -> Trip/Driver on the private network. The pilot
# has no service-token refresh endpoint, so tokens are deliberately long-lived
# and must be rotated together with a restart of trip/driver/matching.
#
# Usage:
#   bash scripts/deploy/mint-service-tokens.sh --write
#   bash scripts/deploy/mint-service-tokens.sh --print
#   bash scripts/deploy/mint-service-tokens.sh --env-file deploy/prod/.env.prod --days 30 --write
#
# Exit codes: 0 success, 2 configuration/usage error.
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
ENV_FILE="${TOI_ENV_FILE:-$REPO_ROOT/deploy/prod/.env.prod}"
DAYS=90
MODE=""

usage() {
  sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --env-file) ENV_FILE="${2:?--env-file needs a path}"; shift 2 ;;
    --days) DAYS="${2:?--days needs a number}"; shift 2 ;;
    --write) MODE="write"; shift ;;
    --print) MODE="print"; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown argument: $1" >&2; usage >&2; exit 2 ;;
  esac
done

if [[ -z "$MODE" ]]; then
  echo "choose --write or --print" >&2
  usage >&2
  exit 2
fi

if [[ ! -f "$ENV_FILE" ]]; then
  echo "env file not found: $ENV_FILE" >&2
  exit 2
fi

PYTHON="$(command -v python3 || command -v python || true)"
if [[ -z "$PYTHON" ]]; then
  echo "python3 is required to mint HS256 tokens" >&2
  exit 2
fi

"$PYTHON" - "$ENV_FILE" "$DAYS" "$MODE" <<'PY'
import base64
import hashlib
import hmac
import json
import os
import sys
import time

path, days_raw, mode = sys.argv[1], sys.argv[2], sys.argv[3]
try:
    days = int(days_raw)
except ValueError:
    sys.exit("--days must be an integer")
if not 1 <= days <= 365:
    sys.exit("--days must be between 1 and 365 (pilot rotation policy)")

raw = {}
with open(path, "r", encoding="utf-8") as handle:
    for line in handle:
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        raw[key.strip()] = value

def get(name, default=""):
    return raw.get(name, default).strip()

issuer = get("IDENTITY_AUTH_ISSUER")
audience = get("IDENTITY_AUTH_AUDIENCE")
key = get("IDENTITY_AUTH_SIGNING_KEY")
if not issuer or not audience or not key:
    sys.exit("IDENTITY_AUTH_ISSUER, IDENTITY_AUTH_AUDIENCE and IDENTITY_AUTH_SIGNING_KEY are required")
if len(key.encode("utf-8")) < 32:
    sys.exit("IDENTITY_AUTH_SIGNING_KEY must contain at least 32 bytes")
markers = ("change_me", "change-me", "changeme", "placeholder", "example",
           "replace-me", "your-", "todo", "not-a-real")
if any(marker in key.lower() for marker in markers):
    sys.exit("IDENTITY_AUTH_SIGNING_KEY is still a placeholder; generate a fresh key first")

roles = [
    ("TRIP_SERVICE_TOKEN", "TripService", get("TRIP_SERVICE_SUBJECT", "trip-service")),
    ("DRIVER_SERVICE_TOKEN", "DriverService", get("DRIVER_SERVICE_SUBJECT", "driver-service")),
    ("MATCHING_SERVICE_TOKEN", "MatchingService", get("MATCHING_SERVICE_SUBJECT", "matching-service")),
]
for _, _, subject in roles:
    if not subject:
        sys.exit("service subjects must be non-empty")

def b64url(value: bytes) -> str:
    return base64.urlsafe_b64encode(value).rstrip(b"=").decode("ascii")

now = int(time.time())
header = b64url(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
tokens = {}
for env_name, role, subject in roles:
    claims = {
        "iss": issuer,
        "aud": audience,
        "sub": subject,
        "role": role,
        "iat": now,
        "nbf": now - 5,
        "exp": now + days * 86400,
    }
    signing_input = header + "." + b64url(
        json.dumps(claims, separators=(",", ":")).encode("utf-8")
    )
    signature = hmac.new(key.encode("utf-8"), signing_input.encode("ascii"), hashlib.sha256).digest()
    tokens[env_name] = signing_input + "." + b64url(signature)

if mode == "print":
    for name, _, _ in roles:
        print(f"{name}={tokens[name]}")
    sys.exit(0)

# In-place update. Keep one assignment per key and preserve file mode.
out = []
seen = set()
with open(path, "r", encoding="utf-8") as handle:
    for line in handle:
        stripped = line.strip()
        if stripped and not stripped.startswith("#") and "=" in stripped:
            name = stripped.split("=", 1)[0].strip()
            if name in tokens:
                out.append(f"{name}={tokens[name]}\n")
                seen.add(name)
                continue
        out.append(line)
for name, _, _ in roles:
    if name not in seen:
        out.append(f"{name}={tokens[name]}\n")

tmp = path + ".tmp"
with open(tmp, "w", encoding="utf-8", newline="\n") as handle:
    handle.writelines(out)
os.chmod(tmp, 0o600)
os.replace(tmp, path)
print(f"updated {path} with service tokens valid for {days} days")
print("recreate trip, driver and matching to pick up the new tokens:")
print("  docker compose --env-file deploy/prod/.env.prod -f deploy/prod/compose.yaml up -d --no-deps --force-recreate trip driver matching")
PY
