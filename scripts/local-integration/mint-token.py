#!/usr/bin/env python3
"""Mint a short-lived local integration JWT (HS256).

LOCAL INTEGRATION ONLY. This is not an Identity service, is not referenced by
any deployable, and must never be used to issue production credentials. It
exists so the isolated compose.integration.yaml profile can exercise the real
JWT validation and authorization paths without a fake issuer baked into a
service.

The signing key is read from INTEGRATION_AUTH_SIGNING_KEY (export it or source
the untracked .env). The key is never printed, logged or committed. Tokens are
bounded to at most 7 days for local demos. Production credentials must be short-lived; never reuse this script for production.

Known example/placeholder keys are rejected even when they satisfy the length
rule. Replace the empty key in the untracked .env (keep one assignment; the
command writes it without printing it):

  sed -i "s|^INTEGRATION_AUTH_SIGNING_KEY=.*|INTEGRATION_AUTH_SIGNING_KEY=$(python3 -c 'import secrets; print(secrets.token_urlsafe(48))')|" .env

Examples:
  set -a; . ./.env; set +a
  python3 scripts/local-integration/mint-token.py --role TripService --subject trip-service
  python3 scripts/local-integration/mint-token.py --role MatchingService --subject matching-service
  python3 scripts/local-integration/mint-token.py --role Driver --subject driver-1 \
      --driver-session-epoch 7 --driver-session-id session-1

Negative controls for the runtime verification script:
  ... --role TripService --subject driver-service          # wrong service subject
  ... --role DriverService --subject trip-service          # wrong service role
  ... --role TripService --subject trip-service --audience wrong-audience
  ... --role TripService --subject trip-service --expired
"""

import argparse
import base64
import hashlib
import hmac
import json
import os
import sys
import time


def b64url(value: bytes) -> str:
    return base64.urlsafe_b64encode(value).rstrip(b"=").decode("ascii")


# Values shipped in documentation or copied from .env.example. Length alone is
# not key strength: the example is 41 bytes and would otherwise mint tokens.
PLACEHOLDER_MARKERS = (
    "change-me", "changeme", "placeholder", "example", "replace-me",
    "your-", "todo", "not-a-real", "local-only-at-least",
)


def is_placeholder_key(key: str) -> bool:
    normalized = key.strip().lower()
    return any(marker in normalized for marker in PLACEHOLDER_MARKERS)


def main() -> int:
    parser = argparse.ArgumentParser(description="Mint a LOCAL-ONLY integration JWT.")
    parser.add_argument("--role", required=True,
                        choices=["Rider", "Driver", "TripService", "DriverService", "MatchingService"])
    parser.add_argument("--subject", required=True)
    parser.add_argument("--minutes", type=int, default=15)
    parser.add_argument("--audience", default=None,
                        help="Override the audience for a negative-control probe.")
    parser.add_argument("--expired", action="store_true",
                        help="Mint an already-expired token for a negative-control probe.")
    parser.add_argument("--driver-session-epoch", type=int, default=None)
    parser.add_argument("--driver-session-id", default=None)
    args = parser.parse_args()

    if not 1 <= args.minutes <= 10080:
        parser.error("--minutes must be between 1 and 10080 (7 days, local demo only).")
    if not args.subject.strip():
        parser.error("--subject must be non-empty.")
    if args.role == "Driver" and (args.driver_session_epoch is None or not args.driver_session_id):
        parser.error("Driver tokens require --driver-session-epoch and --driver-session-id.")

    key = os.environ.get("INTEGRATION_AUTH_SIGNING_KEY", "")
    if len(key.encode("utf-8")) < 32:
        print("INTEGRATION_AUTH_SIGNING_KEY must be set and contain at least 32 bytes.", file=sys.stderr)
        return 2
    if is_placeholder_key(key):
        print("INTEGRATION_AUTH_SIGNING_KEY is a known example/placeholder value; "
              "generate an ephemeral key for this local profile.", file=sys.stderr)
        return 2
    issuer = os.environ.get("INTEGRATION_AUTH_ISSUER", "ride-hailing-local")
    audience = args.audience or os.environ.get("INTEGRATION_AUTH_AUDIENCE", "ride-hailing-mobile")

    now = int(time.time())
    claims = {
        "iss": issuer,
        "aud": audience,
        "sub": args.subject,
        "role": args.role,
        "iat": now - 600 if args.expired else now,
        "nbf": now - 600 if args.expired else now - 5,
        "exp": now - 300 if args.expired else now + args.minutes * 60,
    }
    if args.role == "Driver":
        # Gateway, Trip and Driver refuse Driver tokens without Identity's approval claim.
        claims["driverApproved"] = True
        claims["driver_session_epoch"] = str(args.driver_session_epoch)
        claims["driver_session_id"] = args.driver_session_id

    header = {"alg": "HS256", "typ": "JWT"}
    signing_input = (
        b64url(json.dumps(header, separators=(",", ":")).encode("utf-8")) + "." +
        b64url(json.dumps(claims, separators=(",", ":")).encode("utf-8"))
    )
    signature = hmac.new(key.encode("utf-8"), signing_input.encode("ascii"), hashlib.sha256).digest()
    print(signing_input + "." + b64url(signature))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
