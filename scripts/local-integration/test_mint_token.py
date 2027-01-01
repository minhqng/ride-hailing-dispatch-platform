#!/usr/bin/env python3
"""Executable negative controls for the local integration token minter."""

import base64
import json
import os
import secrets
import subprocess
import sys
import time
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("mint-token.py")


def run_minter(key: str | None, *args: str) -> subprocess.CompletedProcess[str]:
    environment = {**os.environ, "INTEGRATION_AUTH_ISSUER": "ride-hailing-local",
                   "INTEGRATION_AUTH_AUDIENCE": "ride-hailing-mobile"}
    if key is None:
        environment.pop("INTEGRATION_AUTH_SIGNING_KEY", None)
    else:
        environment["INTEGRATION_AUTH_SIGNING_KEY"] = key
    return subprocess.run([sys.executable, str(SCRIPT), *args],
                          capture_output=True, text=True, env=environment, check=False)


def claims_of(token: str) -> dict:
    payload = token.split(".")[1]
    padded = payload + "=" * (-len(payload) % 4)
    return json.loads(base64.urlsafe_b64decode(padded.encode("ascii")))


class MintTokenTests(unittest.TestCase):
    def test_known_example_key_is_rejected_without_echoing_it(self) -> None:
        key = "change-me-local-only-at-least-32-bytes"
        result = run_minter(key, "--role", "TripService", "--subject", "trip-service")
        self.assertEqual(2, result.returncode)
        self.assertEqual("", result.stdout)
        self.assertIn("placeholder", result.stderr)
        self.assertNotIn(key, result.stderr)

    def test_short_key_is_rejected(self) -> None:
        result = run_minter("too-short", "--role", "TripService", "--subject", "trip-service")
        self.assertEqual(2, result.returncode)
        self.assertEqual("", result.stdout)

    def test_ephemeral_key_mints_a_bounded_token(self) -> None:
        key = secrets.token_urlsafe(48)
        result = run_minter(key, "--role", "TripService", "--subject", "trip-service", "--minutes", "5")
        self.assertEqual(0, result.returncode, result.stderr)
        token = result.stdout.strip()
        self.assertEqual(3, len(token.split(".")))
        claims = claims_of(token)
        self.assertEqual(300, claims["exp"] - claims["iat"])
        self.assertNotIn(key, result.stdout)

    def test_expired_negative_control_is_explicit(self) -> None:
        key = secrets.token_urlsafe(48)
        result = run_minter(key, "--role", "TripService", "--subject", "trip-service", "--expired")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertLess(claims_of(result.stdout.strip())["exp"], int(time.time()))

    def test_driver_token_carries_approval_and_session(self) -> None:
        key = secrets.token_urlsafe(48)
        result = run_minter(key, "--role", "Driver", "--subject", "driver-1",
                            "--driver-session-epoch", "3", "--driver-session-id", "session-1")
        self.assertEqual(0, result.returncode, result.stderr)
        claims = claims_of(result.stdout.strip())
        self.assertIs(True, claims["driverApproved"])
        self.assertEqual(("3", "session-1"), (claims["driver_session_epoch"], claims["driver_session_id"]))

    def test_service_token_has_no_driver_claims(self) -> None:
        key = secrets.token_urlsafe(48)
        result = run_minter(key, "--role", "TripService", "--subject", "trip-service")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("driverApproved", claims_of(result.stdout.strip()))


if __name__ == "__main__":
    unittest.main()
