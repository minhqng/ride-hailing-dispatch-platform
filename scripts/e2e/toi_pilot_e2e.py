#!/usr/bin/env python3
"""TOI pilot API E2E (backend only, no devices, no Docker control).

Drives the post-login pilot path through the public Gateway:
  rider auth lifecycle -> driver approval/login/online/location ->
  quote (valid + invalid promo) -> create ride with quoteId -> matching offer ->
  accept -> arrive -> rider PIN -> verify -> start -> chat send/replay/read/unread
  -> complete -> CASH pending/confirmation/replay -> receipt/earnings/membership
  -> wrong-rider 404 -> terminal chat 409
  -> cancel path -> cleanup -> driver OFFLINE.

Secrets come from environment variables only. Tokens, passwords, admin key and
the pickup PIN are never printed. The script is safe to re-run: it cancels or
completes its own active rides and returns the Driver to OFFLINE.

Python 3.9+ standard library only. Run from the repository root:
    python scripts/e2e/toi_pilot_e2e.py
"""

from __future__ import annotations

import base64
import json
import math
import os
import secrets
import sys
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Callable, Optional
from urllib import error, parse, request


TERMINAL_STATES = {"COMPLETED", "CANCELLED", "MATCH_FAILED"}
CANCELLABLE_STATES = {
    "MATCHING",
    "DRIVER_RESERVED",
    "DRIVER_ACCEPTED",
    "DRIVER_ARRIVED",
    "READY_TO_START",
    "RECOVERING",
}
CASH_TEST_TIP = 15_000
CASH_EARNINGS_FIELDS = (
    "paymentAuthorizedTrips", "capturedTrips", "grossFareMinor", "tipsMinor",
    "totalMinor", "taxMinor", "commissionMinor", "driverNetMinor", "netTotalMinor",
)
_SECRETS: set[str] = set()


def add_secret(value: Optional[str]) -> None:
    if value and len(value) >= 4:
        _SECRETS.add(value)


def redact(text: str) -> str:
    result = text
    for secret in sorted(_SECRETS, key=len, reverse=True):
        result = result.replace(secret, "***")
    return result


def utc_now_iso() -> str:
    return (
        datetime.now(timezone.utc)
        .isoformat(timespec="milliseconds")
        .replace("+00:00", "Z")
    )


class ConfigFailure(RuntimeError):
    pass


class StepFailure(RuntimeError):
    pass


class TransportFailure(RuntimeError):
    pass


@dataclass
class Response:
    status: int
    json: Optional[Any]
    text: str
    headers: dict[str, str]

    @property
    def code(self) -> str:
        if isinstance(self.json, dict):
            value = self.json.get("code")
            if isinstance(value, str):
                return value
            value = self.json.get("errorCode")
            if isinstance(value, str):
                return value
        return "NO_CODE"

    @property
    def message(self) -> str:
        if isinstance(self.json, dict):
            value = self.json.get("message")
            if isinstance(value, str):
                return value
        return ""


def describe(response: Response) -> str:
    message = " ".join(response.message.split())
    if len(message) > 160:
        message = message[:157] + "..."
    suffix = f" message={message}" if message else ""
    return f"code={response.code}{suffix}"


class Api:
    def __init__(self, base_url: str, timeout_seconds: int) -> None:
        self.base_url = base_url
        self.timeout_seconds = timeout_seconds

    def request(
        self,
        method: str,
        path: str,
        token: Optional[str] = None,
        body: Optional[Any] = None,
        headers: Optional[dict[str, str]] = None,
    ) -> Response:
        if not path.startswith("/"):
            raise ValueError("API path must start with '/'.")
        url = self.base_url + path
        request_headers = {
            "Accept": "application/json",
            "User-Agent": "toi-pilot-e2e/1.0",
        }
        data: Optional[bytes] = None
        if body is not None:
            data = json.dumps(body, separators=(",", ":"), ensure_ascii=False).encode(
                "utf-8"
            )
            request_headers["Content-Type"] = "application/json; charset=utf-8"
        if token:
            request_headers["Authorization"] = "Bearer " + token
        if headers:
            request_headers.update(headers)

        req = request.Request(
            url, data=data, headers=request_headers, method=method.upper()
        )
        try:
            with request.urlopen(req, timeout=self.timeout_seconds) as raw_response:
                raw = raw_response.read()
                status = int(raw_response.status)
                response_headers = dict(raw_response.headers.items())
        except error.HTTPError as exc:
            raw = exc.read()
            status = int(exc.code)
            response_headers = dict(exc.headers.items()) if exc.headers else {}
        except (error.URLError, TimeoutError, OSError) as exc:
            reason = getattr(exc, "reason", exc)
            raise TransportFailure(
                f"transport failure for {method.upper()} {path}: {reason}"
            ) from exc

        text = raw.decode("utf-8", errors="replace") if raw else ""
        parsed: Optional[Any] = None
        if text:
            try:
                parsed = json.loads(text)
            except json.JSONDecodeError:
                parsed = None
        return Response(status=status, json=parsed, text=text, headers=response_headers)

    def get(
        self,
        path: str,
        token: Optional[str] = None,
        headers: Optional[dict[str, str]] = None,
    ) -> Response:
        return self.request("GET", path, token=token, headers=headers)

    def post(
        self,
        path: str,
        token: Optional[str] = None,
        body: Optional[Any] = None,
        headers: Optional[dict[str, str]] = None,
    ) -> Response:
        return self.request("POST", path, token=token, body=body, headers=headers)


@dataclass
class Config:
    base_url: str
    rider_identifier: str
    rider_password: str
    driver_identifier: str
    driver_password: str
    admin_key: str
    rider_token: Optional[str]
    driver_token: Optional[str]
    driver_session_epoch: Optional[int]
    driver_session_id: Optional[str]
    wrong_rider_identifier: Optional[str]
    wrong_rider_password: Optional[str]
    wrong_rider_token: Optional[str]
    promo_code: str
    invalid_promo: str
    pickup_lat: float
    pickup_lon: float
    dropoff_lat: float
    dropoff_lon: float
    service_tier: str
    payment_method: str
    http_timeout_seconds: int
    offer_timeout_seconds: int
    payment_timeout_seconds: int
    state_timeout_seconds: int
    cleanup_timeout_seconds: int
    driver_settle_seconds: float
    poll_seconds: float
    driver_sequence_base: Optional[int]


@dataclass
class Context:
    rider_token: Optional[str] = None
    rider_login_token: Optional[str] = None
    driver_login_token: Optional[str] = None
    driver_token: Optional[str] = None
    driver_id: Optional[str] = None
    driver_session_epoch: Optional[int] = None
    driver_session_id: Optional[str] = None
    wrong_rider_token: Optional[str] = None
    trip_id: Optional[str] = None
    trip: Optional[dict[str, Any]] = None
    offer: Optional[dict[str, Any]] = None
    main_fare_minor: int = 0
    driver_offline_done: bool = False
    last_sequence: int = 0


class Steps:
    def __init__(self) -> None:
        self.passed = 0
        self.failed = 0

    def record(
        self, name: str, ok: bool, status: Any = "-", detail: str = ""
    ) -> None:
        if ok:
            self.passed += 1
        else:
            self.failed += 1
        label = "PASS" if ok else "FAIL"
        status_text = f" HTTP {status}" if status not in ("", None, "-") else ""
        detail_text = f" {detail}" if detail else ""
        print(redact(f"[{label}] {name}{status_text}{detail_text}"), flush=True)

    def pass_(self, name: str, status: Any = "-", detail: str = "") -> None:
        self.record(name, True, status, detail)

    def fail(self, name: str, status: Any = "-", detail: str = "") -> None:
        self.record(name, False, status, detail)
        raise StepFailure(f"{name}: {detail}")

    def summary(self) -> None:
        print(f"\nSUMMARY: {self.passed} passed, {self.failed} failed", flush=True)
        print("RESULT: " + ("PASS" if self.failed == 0 else "FAIL"), flush=True)


def finish_step(
    steps: Steps,
    name: str,
    response: Response,
    ok: bool,
    ok_detail: str,
    fail_detail: str,
) -> Response:
    if not ok:
        steps.fail(name, response.status, f"{fail_detail}; {describe(response)}")
    steps.pass_(name, response.status, ok_detail)
    return response


def env_value(name: str, default: Optional[str] = None) -> Optional[str]:
    value = os.environ.get(name)
    if value is None or value == "":
        return default
    return value


def required_env(name: str) -> str:
    value = os.environ.get(name)
    if value is None or value == "":
        raise ConfigFailure(f"{name} is required")
    return value


def parse_int_env(name: str, default: int, minimum: int, maximum: int) -> int:
    raw = env_value(name)
    if raw is None:
        return default
    try:
        parsed = int(raw)
    except ValueError as exc:
        raise ConfigFailure(f"{name} must be an integer") from exc
    if parsed < minimum or parsed > maximum:
        raise ConfigFailure(f"{name} must be between {minimum} and {maximum}")
    return parsed


def parse_float_env(name: str, default: float, minimum: float, maximum: float) -> float:
    raw = env_value(name)
    if raw is None:
        return default
    try:
        parsed = float(raw)
    except ValueError as exc:
        raise ConfigFailure(f"{name} must be a number") from exc
    if not math.isfinite(parsed) or parsed < minimum or parsed > maximum:
        raise ConfigFailure(f"{name} must be between {minimum} and {maximum}")
    return parsed


def parse_coordinate(name: str, default: float, latitude: bool) -> float:
    raw = env_value(name)
    try:
        value = float(raw) if raw is not None else default
    except ValueError as exc:
        raise ConfigFailure(f"{name} must be a number") from exc
    limit = 90.0 if latitude else 180.0
    if not math.isfinite(value) or value < -limit or value > limit:
        raise ConfigFailure(f"{name} is outside WGS-84 bounds")
    return value


def load_config() -> Config:
    raw_base = required_env("E2E_BASE_URL").strip()
    parsed = parse.urlparse(raw_base)
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        raise ConfigFailure("E2E_BASE_URL must be an absolute http(s) URL")
    if parsed.path not in ("", "/") or parsed.query or parsed.fragment:
        raise ConfigFailure("E2E_BASE_URL must be a bare origin without path/query")
    base_url = f"{parsed.scheme}://{parsed.netloc}".rstrip("/")

    rider_identifier = required_env("E2E_RIDER_IDENTIFIER").strip()
    rider_password = required_env("E2E_RIDER_PASSWORD")
    driver_identifier = required_env("E2E_DRIVER_IDENTIFIER").strip()
    driver_password = required_env("E2E_DRIVER_PASSWORD")
    admin_key = required_env("E2E_ADMIN_KEY")

    for value in (rider_password, driver_password, admin_key):
        add_secret(value)

    service_tier = (env_value("E2E_SERVICE_TIER", "CAR") or "CAR").strip().upper()
    if service_tier not in ("MOTORBIKE", "CAR", "LARGE_CAR"):
        raise ConfigFailure("E2E_SERVICE_TIER must be MOTORBIKE, CAR or LARGE_CAR")
    payment_method = (env_value("E2E_PAYMENT_METHOD", "CASH") or "CASH").strip().upper()
    if payment_method not in ("CASH", "CARD", "WALLET"):
        raise ConfigFailure("E2E_PAYMENT_METHOD must be CASH, CARD or WALLET")

    promo_code = (env_value("E2E_PROMO_CODE", "TOI20") or "TOI20").strip().upper()
    invalid_promo = (
        env_value("E2E_INVALID_PROMO", "NO_SUCH_PROMO") or "NO_SUCH_PROMO"
    ).strip().upper()
    if not promo_code or len(promo_code) > 32:
        raise ConfigFailure("E2E_PROMO_CODE must be 1..32 characters")
    if not invalid_promo or len(invalid_promo) > 32 or invalid_promo == promo_code:
        raise ConfigFailure("E2E_INVALID_PROMO must be 1..32 characters and differ from E2E_PROMO_CODE")

    driver_epoch: Optional[int] = None
    if env_value("E2E_DRIVER_SESSION_EPOCH") is not None:
        driver_epoch = parse_int_env("E2E_DRIVER_SESSION_EPOCH", 0, 0, 2**63 - 1)
    driver_session_id = env_value("E2E_DRIVER_SESSION_ID")
    if driver_session_id:
        add_secret(driver_session_id.strip())

    sequence_base: Optional[int] = None
    if env_value("E2E_DRIVER_SEQUENCE_NO") is not None:
        sequence_base = parse_int_env("E2E_DRIVER_SEQUENCE_NO", 0, 0, 2**63 - 2)

    wrong_identifier = env_value("E2E_WRONG_RIDER_IDENTIFIER")
    wrong_password = env_value("E2E_WRONG_RIDER_PASSWORD")
    if (wrong_identifier is None) != (wrong_password is None):
        raise ConfigFailure(
            "E2E_WRONG_RIDER_IDENTIFIER and E2E_WRONG_RIDER_PASSWORD must be set together"
        )

    result = Config(
        base_url=base_url,
        rider_identifier=rider_identifier,
        rider_password=rider_password,
        driver_identifier=driver_identifier,
        driver_password=driver_password,
        admin_key=admin_key,
        rider_token=(env_value("E2E_RIDER_TOKEN") or "").strip() or None,
        driver_token=(env_value("E2E_DRIVER_TOKEN") or "").strip() or None,
        driver_session_epoch=driver_epoch,
        driver_session_id=driver_session_id.strip() if driver_session_id else None,
        wrong_rider_identifier=wrong_identifier.strip() if wrong_identifier else None,
        wrong_rider_password=wrong_password,
        wrong_rider_token=(env_value("E2E_WRONG_RIDER_TOKEN") or "").strip() or None,
        promo_code=promo_code,
        invalid_promo=invalid_promo,
        pickup_lat=parse_coordinate("E2E_PICKUP_LAT", 21.0287, True),
        pickup_lon=parse_coordinate("E2E_PICKUP_LON", 105.8524, False),
        dropoff_lat=parse_coordinate("E2E_DROPOFF_LAT", 21.0313, True),
        dropoff_lon=parse_coordinate("E2E_DROPOFF_LON", 105.8128, False),
        service_tier=service_tier,
        payment_method=payment_method,
        http_timeout_seconds=parse_int_env("E2E_HTTP_TIMEOUT_SECONDS", 20, 1, 120),
        offer_timeout_seconds=parse_int_env("E2E_OFFER_TIMEOUT_SECONDS", 90, 10, 300),
        payment_timeout_seconds=parse_int_env("E2E_PAYMENT_TIMEOUT_SECONDS", 90, 10, 300),
        state_timeout_seconds=parse_int_env("E2E_STATE_TIMEOUT_SECONDS", 30, 5, 120),
        cleanup_timeout_seconds=parse_int_env("E2E_CLEANUP_TIMEOUT_SECONDS", 30, 5, 120),
        driver_settle_seconds=parse_float_env("E2E_DRIVER_SETTLE_SECONDS", 3.0, 0.0, 20.0),
        poll_seconds=parse_float_env("E2E_POLL_SECONDS", 1.0, 0.2, 5.0),
        driver_sequence_base=sequence_base,
    )

    for token in (
        result.rider_token,
        result.driver_token,
        result.wrong_rider_token,
        result.wrong_rider_password,
    ):
        add_secret(token)
    return result


def normalize_identifier(identifier: str) -> str:
    trimmed = identifier.strip()
    return trimmed.lower() if "@" in trimmed else trimmed


def encode_path_segment(value: str) -> str:
    return parse.quote(value, safe="")


def jwt_claims(token: Optional[str]) -> dict[str, Any]:
    if not token:
        return {}
    parts = token.split(".")
    if len(parts) != 3:
        return {}
    try:
        payload = parts[1].replace("-", "+").replace("_", "/")
        payload += "=" * ((4 - len(payload) % 4) % 4)
        decoded = base64.b64decode(payload)
        value = json.loads(decoded.decode("utf-8"))
        return value if isinstance(value, dict) else {}
    except (ValueError, json.JSONDecodeError, UnicodeDecodeError):
        return {}


def claim_int(claims: dict[str, Any], name: str) -> Optional[int]:
    value = claims.get(name)
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, str):
        try:
            return int(value)
        except ValueError:
            return None
    return None


def claim_text(claims: dict[str, Any], name: str) -> Optional[str]:
    value = claims.get(name)
    if isinstance(value, str) and value.strip():
        return value.strip()
    return None


def next_sequence(ctx: Context, cfg: Config) -> int:
    candidate = time.time_ns()
    if ctx.last_sequence == 0 and cfg.driver_sequence_base is not None:
        candidate = max(candidate, cfg.driver_sequence_base)
    if candidate <= ctx.last_sequence:
        candidate = ctx.last_sequence + 1
    ctx.last_sequence = candidate
    return candidate


def login(
    api: Api,
    steps: Steps,
    identifier: str,
    password: str,
    label: str,
    expected_role: str,
) -> dict[str, Any]:
    response = api.post(
        "/auth/login",
        body={"accountIdentifier": identifier, "password": password},
    )
    ok = (
        response.status == 200
        and isinstance(response.json, dict)
        and not response.json.get("mfaRequired")
        and isinstance(response.json.get("accessToken"), str)
        and response.json.get("role") == expected_role
    )
    finish_step(
        steps,
        label,
        response,
        ok,
        f"role={expected_role}",
        f"expected 200 {expected_role} access token (MFA is not supported)",
    )
    body = response.json or {}
    add_secret(body.get("accessToken"))
    add_secret(body.get("refreshToken"))
    return body


def read_session(
    api: Api, steps: Steps, token: str, label: str, expected_role: str
) -> dict[str, Any]:
    response = api.get("/auth/session", token=token)
    ok = (
        response.status == 200
        and isinstance(response.json, dict)
        and response.json.get("role") == expected_role
    )
    finish_step(
        steps,
        label,
        response,
        ok,
        f"role={expected_role}",
        f"expected 200 {expected_role} session",
    )
    return response.json or {}


def refresh_session(
    api: Api, steps: Steps, refresh_token: str, label: str
) -> dict[str, Any]:
    response = api.post("/auth/refresh", body={"refreshToken": refresh_token})
    ok = (
        response.status == 200
        and isinstance(response.json, dict)
        and isinstance(response.json.get("accessToken"), str)
        and isinstance(response.json.get("refreshToken"), str)
    )
    finish_step(
        steps,
        label,
        response,
        ok,
        "rotated token pair",
        "expected 200 rotated access+refresh tokens",
    )
    body = response.json or {}
    add_secret(body.get("accessToken"))
    add_secret(body.get("refreshToken"))
    return body


def logout_session(api: Api, steps: Steps, token: str, label: str) -> None:
    response = api.post("/auth/logout", token=token)
    ok = response.status == 204
    finish_step(
        steps,
        label,
        response,
        ok,
        "revoked",
        "expected 204 No Content",
    )


def approve_driver(api: Api, steps: Steps, cfg: Config) -> None:
    identifier = normalize_identifier(cfg.driver_identifier)
    path = f"/auth/accounts/{encode_path_segment(identifier)}/approve"
    response = api.post(
        path, headers={"X-Identity-Admin-Key": cfg.admin_key}
    )
    if response.status == 404 and identifier != cfg.driver_identifier.strip():
        # Legacy accounts may retain original casing. Try the exact value once.
        raw = cfg.driver_identifier.strip()
        response = api.post(
            f"/auth/accounts/{encode_path_segment(raw)}/approve",
            headers={"X-Identity-Admin-Key": cfg.admin_key},
        )
    ok = response.status == 200
    finish_step(
        steps,
        "driver.approve",
        response,
        ok,
        "approved",
        "expected 200 (check E2E_DRIVER_IDENTIFIER and E2E_ADMIN_KEY)",
    )


def get_driver_state(api: Api, token: str) -> Response:
    return api.get("/driver/state", token=token)


def ensure_wrong_rider(
    api: Api, steps: Steps, cfg: Config, ctx: Context
) -> None:
    if cfg.wrong_rider_token:
        ctx.wrong_rider_token = cfg.wrong_rider_token
        steps.pass_("wrong-rider.token", "ENV", "using E2E_WRONG_RIDER_TOKEN")
        return
    if cfg.wrong_rider_identifier and cfg.wrong_rider_password:
        pair = login(
            api,
            steps,
            cfg.wrong_rider_identifier,
            cfg.wrong_rider_password,
            "wrong-rider.login",
            "Rider",
        )
        ctx.wrong_rider_token = pair["accessToken"]
        return

    # Provision a throwaway Rider so the wrong-owner read is an authenticated 404.
    suffix = uuid.uuid4().hex[:12]
    identifier = f"e2e-wrong-{suffix}@example.invalid"
    password = secrets.token_urlsafe(24)
    add_secret(password)
    response = api.post(
        "/auth/accounts",
        headers={"X-Identity-Admin-Key": cfg.admin_key},
        body={
            "accountIdentifier": identifier,
            "password": password,
            "role": "Rider",
            "displayName": "E2E wrong rider",
        },
    )
    if response.status in (404, 405):
        response = api.post(
            "/auth/register",
            body={
                "accountIdentifier": identifier,
                "password": password,
                "role": "Rider",
                "displayName": "E2E wrong rider",
            },
        )
    ok = response.status == 201
    finish_step(
        steps,
        "wrong-rider.provision",
        response,
        ok,
        "throwaway Rider created",
        "expected 201 (admin create or public register)",
    )
    pair = login(api, steps, identifier, password, "wrong-rider.login", "Rider")
    ctx.wrong_rider_token = pair["accessToken"]


def wait_no_active_trip(
    api: Api, rider_token: str, timeout_seconds: int
) -> Response:
    deadline = time.monotonic() + timeout_seconds
    last = api.get("/rides/active", token=rider_token)
    while time.monotonic() < deadline:
        if last.status == 404:
            return last
        time.sleep(1.0)
        last = api.get("/rides/active", token=rider_token)
    return last


def driver_command_body(
    snapshot: dict[str, Any], reservation_id: str, matching_round: int
) -> dict[str, Any]:
    return {
        "operationId": str(uuid.uuid4()),
        "reservationId": reservation_id,
        "matchingRound": int(matching_round),
        "expectedVersion": int(snapshot.get("statusVersion") or 0),
    }


def best_effort_cancel(
    api: Api, rider_token: str, trip_id: str, snapshot: dict[str, Any]
) -> Response:
    response = api.post(
        f"/rides/{trip_id}/cancel",
        token=rider_token,
        body={"expectedVersion": int(snapshot.get("statusVersion") or 0)},
    )
    if response.status == 409 and response.code == "CANCEL_CONFLICT":
        fresh = api.get(f"/rides/{trip_id}", token=rider_token)
        if fresh.status == 200 and isinstance(fresh.json, dict):
            response = api.post(
                f"/rides/{trip_id}/cancel",
                token=rider_token,
                body={"expectedVersion": int(fresh.json.get("statusVersion") or 0)},
            )
    return response


def cleanup_startup(
    api: Api,
    cfg: Config,
    steps: Steps,
    ctx: Context,
) -> None:
    if not ctx.rider_token:
        return
    active = api.get("/rides/active", token=ctx.rider_token)
    if active.status == 404:
        steps.pass_("cleanup.startup", 404, "no active Rider trip")
        return
    if active.status != 200 or not isinstance(active.json, dict):
        steps.fail("cleanup.startup", active.status, f"active-trip read failed; {describe(active)}")

    snapshot = active.json
    trip_id = str(snapshot.get("tripId") or "")
    state = str(snapshot.get("state") or "UNKNOWN")
    if not trip_id:
        steps.fail("cleanup.startup", active.status, "active trip has no tripId")

    if state == "IN_PROGRESS":
        if not ctx.driver_token or not ctx.driver_id:
            steps.fail(
                "cleanup.startup",
                active.status,
                "an IN_PROGRESS trip exists and cannot be cancelled; Driver token needed to complete it",
            )
        if str(snapshot.get("assignedDriverId") or "") != ctx.driver_id:
            steps.fail(
                "cleanup.startup",
                active.status,
                "an IN_PROGRESS trip belongs to another Driver; resolve it manually",
            )
        reservation_id = str(snapshot.get("reservationId") or "")
        matching_round = int(snapshot.get("matchingRound") or 0)
        if not reservation_id:
            steps.fail("cleanup.startup", active.status, "IN_PROGRESS trip has no reservationId")
        response = api.post(
            f"/driver/rides/{trip_id}/complete",
            token=ctx.driver_token,
            body=driver_command_body(snapshot, reservation_id, matching_round),
        )
        ok = response.status == 200 and isinstance(response.json, dict)
        finish_step(
            steps,
            "cleanup.startup",
            response,
            ok,
            f"completed stale IN_PROGRESS trip={trip_id}",
            f"could not complete stale trip={trip_id}",
        )
    elif state in CANCELLABLE_STATES:
        response = best_effort_cancel(api, ctx.rider_token, trip_id, snapshot)
        ok = response.status == 200 and isinstance(response.json, dict)
        finish_step(
            steps,
            "cleanup.startup",
            response,
            ok,
            f"cancelled stale trip={trip_id}",
            f"could not cancel stale trip={trip_id} state={state}",
        )
    else:
        steps.fail(
            "cleanup.startup",
            active.status,
            f"active trip={trip_id} is in unexpected state={state}",
        )

    gone = wait_no_active_trip(api, ctx.rider_token, cfg.cleanup_timeout_seconds)
    if gone.status != 404:
        steps.fail(
            "cleanup.startup",
            gone.status,
            f"trip={trip_id} still appears active after cleanup; {describe(gone)}",
        )


def ensure_driver_free(
    api: Api,
    cfg: Config,
    steps: Steps,
    ctx: Context,
    label: str,
) -> dict[str, Any]:
    if not ctx.driver_token:
        steps.fail(label, "-", "Driver token is unavailable")
    deadline = time.monotonic() + cfg.cleanup_timeout_seconds
    last = get_driver_state(api, ctx.driver_token or "")
    last_state = "UNKNOWN"
    while time.monotonic() < deadline:
        if last.status == 200 and isinstance(last.json, dict):
            last_state = str(last.json.get("status") or "UNKNOWN")
            if last_state in ("AVAILABLE", "OFFLINE"):
                steps.pass_(label, last.status, f"status={last_state}")
                ctx.driver_id = str(last.json.get("driverId") or ctx.driver_id or "")
                return last.json
        elif last.status in (401, 403, 404):
            steps.fail(label, last.status, f"driver state read failed; {describe(last)}")
        time.sleep(1.0)
        last = get_driver_state(api, ctx.driver_token or "")
    steps.fail(
        label,
        last.status,
        f"Driver did not become free (last={last_state}); finish the trip or re-mint E2E_DRIVER_TOKEN",
    )
    raise AssertionError("unreachable")


def send_driver_online(
    api: Api, cfg: Config, steps: Steps, ctx: Context, attempt: int = 0
) -> dict[str, Any]:
    assert ctx.driver_token
    state_response = get_driver_state(api, ctx.driver_token)
    if state_response.status != 200 or not isinstance(state_response.json, dict):
        steps.fail(
            "driver.online",
            state_response.status,
            f"driver state read failed; {describe(state_response)}",
        )
    state = state_response.json
    status = str(state.get("status") or "UNKNOWN")
    ctx.driver_id = str(state.get("driverId") or ctx.driver_id or "")
    ctx.driver_session_epoch = int(state.get("sessionEpoch") or 0)

    if status == "AVAILABLE":
        steps.pass_("driver.online", state_response.status, "already AVAILABLE")
        return state
    if status == "OFFLINE":
        body = {
            "deviceSessionId": ctx.driver_session_id,
            "sequenceNo": next_sequence(ctx, cfg),
            "messageId": str(uuid.uuid4()),
            "lat": cfg.pickup_lat,
            "lon": cfg.pickup_lon,
            "capturedAt": utc_now_iso(),
            "accuracyMeters": 15.0,
            "sessionEpoch": int(ctx.driver_session_epoch or 0),
        }
        response = api.post("/driver/go-online", token=ctx.driver_token, body=body)
        if response.status == 200:
            ctx.driver_id = str(
                (response.json or {}).get("driverId") or ctx.driver_id or ""
            )
            steps.pass_("driver.online", response.status, "status=AVAILABLE")
            return response.json or state
        if (
            response.status == 409
            and response.code in ("STALE_COMMAND", "STALE_FIX")
            and attempt < 2
        ):
            time.sleep(0.5)
            return send_driver_online(api, cfg, steps, ctx, attempt + 1)
        if response.status == 409 and response.code == "STATE_CONFLICT":
            fresh = get_driver_state(api, ctx.driver_token)
            if (
                fresh.status == 200
                and isinstance(fresh.json, dict)
                and str(fresh.json.get("status") or "") == "AVAILABLE"
            ):
                steps.pass_("driver.online", fresh.status, "already AVAILABLE")
                return fresh.json
        steps.fail(
            "driver.online",
            response.status,
            f"could not go online; {describe(response)}",
        )
    steps.fail(
        "driver.online",
        state_response.status,
        f"Driver is {status}; an active assignment blocks go-online",
    )
    raise AssertionError("unreachable")


def send_driver_location(
    api: Api, cfg: Config, steps: Steps, ctx: Context
) -> None:
    assert ctx.driver_token
    last: Optional[Response] = None
    for _ in range(3):
        body = {
            "deviceSessionId": ctx.driver_session_id,
            "sequenceNo": next_sequence(ctx, cfg),
            "messageId": str(uuid.uuid4()),
            "lat": cfg.pickup_lat,
            "lon": cfg.pickup_lon,
            "capturedAt": utc_now_iso(),
            "accuracyMeters": 15.0,
            "sessionEpoch": int(ctx.driver_session_epoch or 0),
        }
        last = api.post("/driver/location", token=ctx.driver_token, body=body)
        if last.status == 200:
            steps.pass_("driver.location", last.status, "fresh at pickup")
            return
        if last.status == 409 and last.code in ("STALE_COMMAND", "STALE_FIX"):
            time.sleep(0.3)
            continue
        break
    assert last is not None
    steps.fail(
        "driver.location",
        last.status,
        f"location heartbeat rejected; {describe(last)}",
    )


def make_quote(
    api: Api,
    cfg: Config,
    steps: Steps,
    rider_token: str,
    promo_code: Optional[str],
    label: str,
) -> dict[str, Any]:
    body: dict[str, Any] = {
        "pickup": {"latitude": cfg.pickup_lat, "longitude": cfg.pickup_lon},
        "dropoff": {"latitude": cfg.dropoff_lat, "longitude": cfg.dropoff_lon},
        "serviceTier": cfg.service_tier,
        "paymentMethod": cfg.payment_method,
    }
    if promo_code:
        body["promoCode"] = promo_code
    response = api.post("/quotes", token=rider_token, body=body)
    quote = response.json if isinstance(response.json, dict) else {}
    pricing = quote.get("pricing") if isinstance(quote.get("pricing"), dict) else {}
    fare = quote.get("fare") if isinstance(quote.get("fare"), dict) else {}
    total = int(pricing.get("totalMinor") or 0)
    ok = (
        response.status == 200
        and bool(quote.get("quoteId"))
        and total > 0
        and int(fare.get("amountMinor") or 0) == total
    )
    if promo_code:
        ok = (
            ok
            and int(pricing.get("promoDiscountMinor") or 0) > 0
            and str(pricing.get("promoCode") or "").upper() == promo_code.upper()
        )
    finish_step(
        steps,
        label,
        response,
        ok,
        f"quote={quote.get('quoteId')} total={total}",
        "expected 200 quoteId, positive total, and applied promo discount",
    )
    return quote


def make_invalid_promo_quote(
    api: Api, cfg: Config, steps: Steps, rider_token: str
) -> None:
    body = {
        "pickup": {"latitude": cfg.pickup_lat, "longitude": cfg.pickup_lon},
        "dropoff": {"latitude": cfg.dropoff_lat, "longitude": cfg.dropoff_lon},
        "serviceTier": cfg.service_tier,
        "paymentMethod": cfg.payment_method,
        "promoCode": cfg.invalid_promo,
    }
    response = api.post("/quotes", token=rider_token, body=body)
    ok = response.status == 400 and response.code == "PROMO_INVALID"
    finish_step(
        steps,
        "quote.invalid-promo",
        response,
        ok,
        "PROMO_INVALID",
        "expected 400 PROMO_INVALID",
    )


def create_ride(
    api: Api,
    cfg: Config,
    steps: Steps,
    ctx: Context,
    quote: dict[str, Any],
    promo_code: Optional[str],
    label: str,
) -> dict[str, Any]:
    assert ctx.rider_token
    body: dict[str, Any] = {
        "pickup": {"latitude": cfg.pickup_lat, "longitude": cfg.pickup_lon},
        "dropoff": {"latitude": cfg.dropoff_lat, "longitude": cfg.dropoff_lon},
        "serviceTier": cfg.service_tier,
        "paymentMethod": cfg.payment_method,
        "quoteId": str(quote.get("quoteId") or ""),
    }
    if promo_code:
        body["promoCode"] = promo_code
    response = api.post(
        "/rides",
        token=ctx.rider_token,
        body=body,
        headers={"Idempotency-Key": str(uuid.uuid4())},
    )
    snapshot = response.json if isinstance(response.json, dict) else {}
    pricing = snapshot.get("pricing") if isinstance(snapshot.get("pricing"), dict) else {}
    quote_pricing = quote.get("pricing") if isinstance(quote.get("pricing"), dict) else {}
    total = int(pricing.get("totalMinor") or 0)
    quote_total = int(quote_pricing.get("totalMinor") or 0)
    ok = (
        response.status == 201
        and bool(snapshot.get("tripId"))
        and str(snapshot.get("state") or "") in {
            "MATCHING",
            "DRIVER_RESERVED",
            "DRIVER_ACCEPTED",
            "READY_TO_START",
        }
        and total == quote_total
    )
    finish_step(
        steps,
        label,
        response,
        ok,
        f"trip={snapshot.get('tripId')} state={snapshot.get('state')} total={total}",
        "expected 201 ride with frozen quote total",
    )
    snapshot["_quoteTotal"] = quote_total
    return snapshot


def poll_offer(
    api: Api, cfg: Config, steps: Steps, ctx: Context
) -> dict[str, Any]:
    assert ctx.driver_token and ctx.rider_token and ctx.trip_id
    deadline = time.monotonic() + cfg.offer_timeout_seconds
    last: Optional[Response] = None
    last_outcome = "UNKNOWN"
    while time.monotonic() < deadline:
        last = api.get("/driver-offers/current", token=ctx.driver_token)
        if last.status == 200 and isinstance(last.json, dict):
            last_outcome = str(last.json.get("outcome") or "UNKNOWN")
            offer = last.json.get("offer")
            if (
                last_outcome == "CURRENT"
                and isinstance(offer, dict)
                and str(offer.get("tripId") or "") == ctx.trip_id
            ):
                steps.pass_(
                    "offer.wait",
                    last.status,
                    f"reservation={offer.get('reservationId')} round={offer.get('matchingRound')}",
                )
                return offer
            if last_outcome == "EXPIRED":
                steps.fail("offer.wait", last.status, "offer expired before accept")
        elif last.status in (401, 403):
            steps.fail(
                "offer.wait",
                last.status,
                f"offer read rejected; {describe(last)}",
            )

        trip_probe = api.get(f"/rides/{ctx.trip_id}", token=ctx.rider_token)
        if trip_probe.status == 200 and isinstance(trip_probe.json, dict):
            state = str(trip_probe.json.get("state") or "UNKNOWN")
            if state in ("MATCH_FAILED", "CANCELLED"):
                steps.fail(
                    "offer.wait",
                    trip_probe.status,
                    f"trip={ctx.trip_id} became {state} before an offer",
                )
        time.sleep(cfg.poll_seconds)
    status = last.status if last else "-"
    steps.fail(
        "offer.wait",
        status,
        f"no CURRENT offer for trip={ctx.trip_id} after {cfg.offer_timeout_seconds}s (last={last_outcome})",
    )
    raise AssertionError("unreachable")


def accept_offer(
    api: Api, steps: Steps, ctx: Context, offer: dict[str, Any]
) -> None:
    assert ctx.driver_token and ctx.trip_id
    response = api.post(
        f"/driver/trips/{ctx.trip_id}/accept",
        token=ctx.driver_token,
        body={
            "operationId": str(uuid.uuid4()),
            "reservationId": str(offer.get("reservationId") or ""),
            "matchingRound": int(offer.get("matchingRound") or 0),
            "expectedVersion": int(offer.get("driverVersion") or 0),
            "correlationId": str(offer.get("correlationId") or ""),
        },
    )
    outcome = ""
    if isinstance(response.json, dict):
        outcome = str(response.json.get("outcome") or "")
    ok = response.status == 200 and outcome in ("Applied", "Replay")
    finish_step(
        steps,
        "ride.accept",
        response,
        ok,
        f"outcome={outcome}",
        "expected 200 Applied/Replay",
    )


def wait_trip(
    api: Api,
    cfg: Config,
    steps: Steps,
    ctx: Context,
    label: str,
    predicate: Callable[[dict[str, Any]], bool],
    fail_description: str,
    timeout_seconds: Optional[int] = None,
) -> dict[str, Any]:
    assert ctx.rider_token and ctx.trip_id
    timeout = timeout_seconds or cfg.state_timeout_seconds
    deadline = time.monotonic() + timeout
    last: Optional[Response] = None
    last_state = "UNKNOWN"
    while time.monotonic() < deadline:
        last = api.get(f"/rides/{ctx.trip_id}", token=ctx.rider_token)
        if last.status == 200 and isinstance(last.json, dict):
            snapshot = last.json
            last_state = str(snapshot.get("state") or "UNKNOWN")
            if predicate(snapshot):
                steps.pass_(
                    label,
                    last.status,
                    f"trip={ctx.trip_id} state={last_state} version={snapshot.get('statusVersion')}",
                )
                return snapshot
            if last_state in TERMINAL_STATES:
                steps.fail(
                    label,
                    last.status,
                    f"trip={ctx.trip_id} reached {last_state}: {fail_description}",
                )
        elif last.status in (401, 403, 404):
            steps.fail(label, last.status, f"trip read failed; {describe(last)}")
        time.sleep(cfg.poll_seconds)
    status = last.status if last else "-"
    steps.fail(
        label,
        status,
        f"timeout waiting for {fail_description}; trip={ctx.trip_id} last={last_state}",
    )
    raise AssertionError("unreachable")


def wait_driver_status(
    api: Api,
    cfg: Config,
    steps: Steps,
    ctx: Context,
    label: str,
    expected: set[str],
    timeout_seconds: Optional[int] = None,
) -> dict[str, Any]:
    assert ctx.driver_token
    timeout = timeout_seconds or cfg.state_timeout_seconds
    deadline = time.monotonic() + timeout
    last: Optional[Response] = None
    last_state = "UNKNOWN"
    while time.monotonic() < deadline:
        last = get_driver_state(api, ctx.driver_token)
        if last.status == 200 and isinstance(last.json, dict):
            last_state = str(last.json.get("status") or "UNKNOWN")
            if last_state in expected:
                steps.pass_(label, last.status, f"driverStatus={last_state}")
                ctx.driver_id = str(last.json.get("driverId") or ctx.driver_id or "")
                return last.json
        elif last.status in (401, 403, 404):
            steps.fail(label, last.status, f"driver state read failed; {describe(last)}")
        time.sleep(cfg.poll_seconds)
    status = last.status if last else "-"
    steps.fail(
        label,
        status,
        f"timeout waiting for Driver status {sorted(expected)}; last={last_state}",
    )
    raise AssertionError("unreachable")


def driver_command(
    api: Api,
    cfg: Config,
    steps: Steps,
    ctx: Context,
    label: str,
    path_suffix: str,
    expected_states: set[str],
    fail_description: str,
) -> dict[str, Any]:
    assert ctx.rider_token and ctx.driver_token and ctx.trip_id
    last: Optional[Response] = None
    for attempt in range(3):
        snapshot_response = api.get(f"/rides/{ctx.trip_id}", token=ctx.rider_token)
        if snapshot_response.status != 200 or not isinstance(snapshot_response.json, dict):
            steps.fail(
                label,
                snapshot_response.status,
                f"trip read failed; {describe(snapshot_response)}",
            )
        snapshot = snapshot_response.json
        reservation_id = str(
            snapshot.get("reservationId")
            or (ctx.offer or {}).get("reservationId")
            or ""
        )
        matching_round = int(
            snapshot.get("matchingRound")
            if snapshot.get("matchingRound") is not None
            else (ctx.offer or {}).get("matchingRound")
            or 0
        )
        if not reservation_id:
            steps.fail(label, snapshot_response.status, "trip has no reservationId")
        last = api.post(
            f"/driver/rides/{ctx.trip_id}/{path_suffix}",
            token=ctx.driver_token,
            body=driver_command_body(snapshot, reservation_id, matching_round),
        )
        if last.status == 200 and isinstance(last.json, dict):
            state = str(last.json.get("state") or "UNKNOWN")
            if state not in expected_states:
                steps.fail(
                    label,
                    last.status,
                    f"expected state in {sorted(expected_states)}, got {state}",
                )
            steps.pass_(
                label,
                last.status,
                f"state={state} version={last.json.get('statusVersion')}",
            )
            return last.json
        if (
            last.status == 409
            and last.code in ("STALE_VERSION", "STALE_ASSIGNMENT")
            and attempt < 2
        ):
            time.sleep(cfg.poll_seconds)
            continue
        break
    assert last is not None
    steps.fail(
        label,
        last.status,
        f"{fail_description}; {describe(last)}",
    )
    raise AssertionError("unreachable")


def read_pickup_challenge(
    api: Api, cfg: Config, steps: Steps, ctx: Context
) -> dict[str, Any]:
    assert ctx.rider_token and ctx.trip_id
    deadline = time.monotonic() + cfg.state_timeout_seconds
    last: Optional[Response] = None
    while time.monotonic() < deadline:
        last = api.get(
            f"/rides/{ctx.trip_id}/pickup-challenge", token=ctx.rider_token
        )
        if last.status == 200 and isinstance(last.json, dict):
            challenge = last.json
            pin = str(challenge.get("pin") or "")
            add_secret(pin)
            ok = bool(challenge.get("challengeId")) and len(pin) == 6 and pin.isdigit()
            finish_step(
                steps,
                "pickup.challenge",
                last,
                ok,
                f"challenge={challenge.get('challengeId')} state={challenge.get('state')}",
                "expected 200 challengeId and six-digit PIN",
            )
            return challenge
        if last.status in (401, 403):
            steps.fail("pickup.challenge", last.status, f"PIN read failed; {describe(last)}")
        if last.status == 410:
            steps.fail("pickup.challenge", last.status, "PIN challenge expired/revoked")
        time.sleep(cfg.poll_seconds)
    status = last.status if last else "-"
    steps.fail(
        "pickup.challenge",
        status,
        f"no pickup challenge for trip={ctx.trip_id} after {cfg.state_timeout_seconds}s",
    )
    raise AssertionError("unreachable")


def verify_pickup_pin(
    api: Api, steps: Steps, ctx: Context, challenge: dict[str, Any]
) -> None:
    assert ctx.driver_token and ctx.trip_id
    pin = str(challenge.get("pin") or "")
    response = api.post(
        f"/driver/rides/{ctx.trip_id}/pickup/verify",
        token=ctx.driver_token,
        body={"challengeId": str(challenge.get("challengeId") or ""), "pin": pin},
    )
    ok = (
        response.status == 200
        and isinstance(response.json, dict)
        and response.json.get("verified") is True
    )
    finish_step(
        steps,
        "pickup.verify",
        response,
        ok,
        f"challenge={challenge.get('challengeId')} verified",
        "expected 200 verified=true",
    )


def chat_send(
    api: Api,
    steps: Steps,
    token: str,
    trip_id: str,
    label: str,
    body_text: str,
    client_message_id: str,
) -> dict[str, Any]:
    response = api.post(
        f"/rides/{trip_id}/messages",
        token=token,
        body={"body": body_text, "clientMessageId": client_message_id},
    )
    message = response.json if isinstance(response.json, dict) else {}
    ok = (
        response.status == 201
        and bool(message.get("id"))
        and str(message.get("tripId") or "") == trip_id
    )
    finish_step(
        steps,
        label,
        response,
        ok,
        f"message={message.get('id')}",
        "expected 201 chat message",
    )
    return message


def chat_replay(
    api: Api,
    steps: Steps,
    token: str,
    trip_id: str,
    message: dict[str, Any],
    body_text: str,
    client_message_id: str,
) -> None:
    response = api.post(
        f"/rides/{trip_id}/messages",
        token=token,
        body={"body": body_text, "clientMessageId": client_message_id},
    )
    replayed = response.json if isinstance(response.json, dict) else {}
    ok = (
        response.status == 200
        and str(replayed.get("id") or "") == str(message.get("id") or "")
    )
    finish_step(
        steps,
        "chat.replay",
        response,
        ok,
        f"message={replayed.get('id')}",
        "expected 200 same message id for idempotent replay",
    )


def chat_read(
    api: Api, steps: Steps, token: str, trip_id: str, expected_message_id: str
) -> None:
    response = api.get(
        f"/rides/{trip_id}/messages?limit=100", token=token
    )
    page = response.json if isinstance(response.json, dict) else {}
    items = page.get("items") if isinstance(page.get("items"), list) else []
    ids = {str(item.get("id") or "") for item in items if isinstance(item, dict)}
    unread = int(page.get("unreadCount") or 0)
    ok = (
        response.status == 200
        and expected_message_id in ids
        and unread >= 1
    )
    finish_step(
        steps,
        "chat.read",
        response,
        ok,
        f"messages={len(items)} unread={unread}",
        "expected 200 page containing the rider message and unread>=1",
    )


def chat_mark_read(
    api: Api,
    steps: Steps,
    token: str,
    trip_id: str,
    message_id: str,
    label: str,
) -> None:
    response = api.post(
        f"/rides/{trip_id}/messages/read",
        token=token,
        body={"lastMessageId": message_id},
    )
    receipt = response.json if isinstance(response.json, dict) else {}
    ok = (
        response.status == 200
        and str(receipt.get("lastReadMessageId") or "") == message_id
        and int(receipt.get("unreadCount") or 0) == 0
    )
    finish_step(
        steps,
        label,
        response,
        ok,
        f"message={message_id} unread=0",
        "expected 200 read receipt with unread=0",
    )


def chat_unread(
    api: Api,
    steps: Steps,
    token: str,
    trip_id: str,
    expected_last_message_id: str,
) -> None:
    response = api.get(f"/rides/{trip_id}/messages/unread", token=token)
    unread = response.json if isinstance(response.json, dict) else {}
    ok = (
        response.status == 200
        and int(unread.get("unreadCount") or 0) >= 1
        and str(unread.get("lastMessageId") or "") == expected_last_message_id
    )
    finish_step(
        steps,
        "chat.unread",
        response,
        ok,
        f"unread={unread.get('unreadCount')} last={unread.get('lastMessageId')}",
        "expected 200 unread>=1 with the newest message id",
    )


def check_receipt(
    api: Api,
    steps: Steps,
    ctx: Context,
    fare_minor: int,
    cash_status: Optional[str] = None,
    frozen_pricing: Optional[dict[str, Any]] = None,
) -> dict[str, Any]:
    assert ctx.rider_token and ctx.trip_id
    response = api.get(f"/rides/{ctx.trip_id}/receipt", token=ctx.rider_token)
    receipt = response.json if isinstance(response.json, dict) else {}
    fare = receipt.get("fare") if isinstance(receipt.get("fare"), dict) else {}
    payment = receipt.get("payment") if isinstance(receipt.get("payment"), dict) else {}
    total = int(fare.get("totalMinor") or 0)
    tip = int(fare.get("tipMinor") or 0)
    ok = (
        response.status == 200
        and str(receipt.get("state") or "") == "COMPLETED"
        and int(fare.get("fareMinor") or 0) == fare_minor
        and total == fare_minor + tip
        and bool(payment.get("status"))
    )
    if cash_status is not None:
        assert frozen_pricing is not None
        pricing = fare.get("pricing") or {}
        gross = sum(frozen_pricing[field] for field in (
            "subtotalMinor", "surgeMinor", "tollMinor", "parkingMinor", "waitingMinor"
        ))
        promo = frozen_pricing["promoDiscountMinor"]
        membership = frozen_pricing["membershipDiscountMinor"]
        adjustment = frozen_pricing["minFareAdjustmentMinor"]
        collected = cash_status == "CASH_COLLECTED"
        fact = receipt.get("cashCollection")
        ok = (
            ok and receipt.get("paymentMethod") == "CASH"
            and payment.get("status") == cash_status
            and pricing == frozen_pricing
            and fare.get("grossBeforeDiscountMinor") == gross
            and fare.get("discountMinor") == promo
            and fare.get("membershipDiscountMinor") == membership
            and gross - promo - membership + adjustment == fare_minor
            and fare.get("taxMinor") == frozen_pricing["taxMinor"]
            and fare.get("commissionMinor") == frozen_pricing["commissionMinor"]
            and fare.get("driverNetMinor") == frozen_pricing["driverNetMinor"]
            and fare.get("taxMinor") + fare.get("commissionMinor") + fare.get("driverNetMinor") == fare_minor
            and fare.get("tipStatus") == "OUT_OF_BAND"
            and tip == CASH_TEST_TIP
            and fare.get("chargedMinor") == (fare_minor if collected else 0)
            and (isinstance(fact, dict) if collected else fact is None)
        )
    finish_step(
        steps,
        "receipt.pending" if cash_status == "CASH_PENDING_COLLECTION" else "receipt",
        response,
        ok,
        f"trip={ctx.trip_id} total={total} payment={payment.get('status')}",
        "expected a completed receipt with the frozen fare and truthful payment status",
    )
    return receipt


def check_earnings(
    api: Api,
    steps: Steps,
    ctx: Context,
    fare_minor: int,
) -> None:
    assert ctx.driver_token
    summary = api.get(
        "/driver/earnings/summary?days=30", token=ctx.driver_token
    )
    body = summary.json if isinstance(summary.json, dict) else {}
    completed = int(body.get("completedTrips") or 0)
    gross = int(body.get("grossFareMinor") or 0)
    ok = summary.status == 200 and completed >= 1 and gross >= fare_minor
    finish_step(
        steps,
        "earnings.summary",
        summary,
        ok,
        f"completedTrips={completed} gross={gross}",
        "expected 200 summary containing the completed trip and fare",
    )

    daily = api.get("/driver/earnings/daily?days=30", token=ctx.driver_token)
    daily_body = daily.json if isinstance(daily.json, dict) else {}
    days = daily_body.get("days") if isinstance(daily_body.get("days"), list) else []
    day_gross = sum(int(day.get("grossFareMinor") or 0) for day in days if isinstance(day, dict))
    ok = daily.status == 200 and len(days) >= 1 and day_gross >= fare_minor
    finish_step(
        steps,
        "earnings.daily",
        daily,
        ok,
        f"days={len(days)} gross={day_gross}",
        "expected 200 daily earnings containing the completed fare",
    )


def check_membership(api: Api, steps: Steps, ctx: Context) -> None:
    assert ctx.rider_token
    response = api.get("/membership/me", token=ctx.rider_token)
    body = response.json if isinstance(response.json, dict) else {}
    stats = body.get("stats") if isinstance(body.get("stats"), dict) else {}
    ok = (
        response.status == 200
        and str(body.get("tier") or "") in {"BRONZE", "SILVER", "GOLD", "PLATINUM"}
        and int(stats.get("windowDays") or 0) > 0
        and int(stats.get("completedTrips") or 0) >= 1
    )
    finish_step(
        steps,
        "membership",
        response,
        ok,
        f"tier={body.get('tier')} completedTrips={stats.get('completedTrips')}",
        "expected 200 membership with the completed trip counted",
    )


def read_cash_projection(
    api: Api, steps: Steps, ctx: Context, phase: str,
) -> dict[str, int]:
    assert ctx.rider_token and ctx.driver_token
    result: dict[str, int] = {}
    for label, path, token in (
        ("summary", "/driver/earnings/summary?days=30", ctx.driver_token),
        ("daily", "/driver/earnings/daily?days=30", ctx.driver_token),
        ("membership", "/membership/me", ctx.rider_token),
    ):
        response = api.get(path, token=token)
        body = response.json if isinstance(response.json, dict) else {}
        if label == "membership":
            rows = [body.get("stats")]
            fields = ("completedTrips", "spendMinor")
        else:
            rows = [body] if label == "summary" else body.get("days")
            fields = CASH_EARNINGS_FIELDS + ("completedTrips" if label == "summary" else "trips",)
        finish_step(
            steps, f"cash.{phase}.{label}", response,
            response.status == 200 and isinstance(rows, list) and all(
                isinstance(row, dict) and all(type(row.get(field)) is int for field in fields)
                for row in rows
            ),
            "financial projection read", "expected integer financial projection fields",
        )
        for field in fields:
            result[f"{label}.{field}"] = sum(row[field] for row in rows)
    return result


def check_cash_projection_delta(
    steps: Steps, before: dict[str, int], after: dict[str, int],
    pricing: dict[str, Any], collected: bool,
) -> None:
    fare = pricing["totalMinor"]
    expected = {
        "paymentAuthorizedTrips": 1,
        "capturedTrips": int(collected),
        "grossFareMinor": fare,
        "tipsMinor": CASH_TEST_TIP,
        "totalMinor": fare + CASH_TEST_TIP,
        "taxMinor": pricing["taxMinor"],
        "commissionMinor": pricing["commissionMinor"],
        "driverNetMinor": pricing["driverNetMinor"],
        "netTotalMinor": pricing["driverNetMinor"] + CASH_TEST_TIP,
    }
    deltas = {key: value - before[key] for key, value in after.items()}
    expected_deltas = {
        f"{scope}.{key}": value
        for scope in ("summary", "daily")
        for key, value in expected.items()
    }
    expected_deltas.update({
        "summary.completedTrips": 1,
        "daily.trips": 1,
        "membership.completedTrips": int(collected),
        "membership.spendMinor": fare if collected else 0,
    })
    label = "cash.collected-delta" if collected else "cash.pending-delta"
    mismatches = [f"{key}={deltas[key]} expected={value}"
                  for key, value in expected_deltas.items() if deltas[key] != value]
    if mismatches:
        steps.fail(label, 200, ", ".join(mismatches))
    steps.pass_(label, 200, f"capturedTrips={int(collected)} paidTrips={int(collected)}")


def check_cash_history(
    api: Api, steps: Steps, ctx: Context, pricing: dict[str, Any],
    cash_status: str,
) -> None:
    assert ctx.driver_token and ctx.trip_id
    response = api.get("/driver/earnings/trips?limit=20", token=ctx.driver_token)
    body = response.json if isinstance(response.json, dict) else {}
    rows = body.get("items") if isinstance(body.get("items"), list) else []
    matches = [row for row in rows if isinstance(row, dict) and row.get("tripId") == ctx.trip_id]
    row = matches[0] if matches else {}
    collected = cash_status == "CASH_COLLECTED"
    expected = {
        "paymentMethod": "CASH", "paymentStatus": cash_status, "cashConfirmed": collected,
        "fareMinor": pricing["totalMinor"], "taxMinor": pricing["taxMinor"],
        "commissionMinor": pricing["commissionMinor"], "driverNetMinor": pricing["driverNetMinor"],
        "tipMinor": CASH_TEST_TIP, "tipStatus": "OUT_OF_BAND",
        "priceVersion": pricing["priceVersion"], "currency": pricing["currency"],
    }
    finish_step(
        steps, "cash.history.collected" if collected else "cash.history.pending", response,
        response.status == 200 and len(matches) == 1
        and all(row.get(key) == value for key, value in expected.items()),
        f"trip={ctx.trip_id} payment={cash_status}",
        "expected one earnings history row with the frozen amounts and cash state",
    )


def check_cash_snapshot(
    api: Api, steps: Steps, ctx: Context, fare: int,
    fact: Optional[dict[str, Any]] = None,
) -> dict[str, Any]:
    assert ctx.driver_token and ctx.trip_id
    response = api.get(f"/driver/rides/{ctx.trip_id}", token=ctx.driver_token)
    snapshot = response.json if isinstance(response.json, dict) else {}
    status = "CASH_COLLECTED" if fact is not None else "CASH_PENDING_COLLECTION"
    frozen_fare = snapshot.get("fare") if isinstance(snapshot.get("fare"), dict) else {}
    finish_step(
        steps, "cash.snapshot.collected" if fact is not None else "cash.snapshot.pending", response,
        response.status == 200 and snapshot.get("tripId") == ctx.trip_id
        and snapshot.get("state") == "COMPLETED" and snapshot.get("paymentMethod") == "CASH"
        and snapshot.get("paymentStatus") == status and snapshot.get("cashCollection") == fact
        and frozen_fare.get("amountMinor") == fare
        and bool(snapshot.get("reservationId")) and type(snapshot.get("matchingRound")) is int
        and type(snapshot.get("statusVersion")) is int and snapshot["statusVersion"] > 0,
        f"trip={ctx.trip_id} payment={status}",
        "expected a completed driver snapshot with the frozen fare and cash state",
    )
    return snapshot


def check_cash_confirmation(
    api: Api, steps: Steps, ctx: Context, pricing: dict[str, Any],
    baseline: dict[str, int],
) -> None:
    assert ctx.rider_token and ctx.driver_token and ctx.trip_id
    fare = pricing["totalMinor"]
    rating = api.post(f"/rides/{ctx.trip_id}/rating", token=ctx.rider_token,
                      body={"stars": 5, "tipMinor": CASH_TEST_TIP})
    finish_step(
        steps, "cash.rating", rating,
        rating.status == 201 and isinstance(rating.json, dict) and rating.json.get("tipMinor") == CASH_TEST_TIP,
        f"recorded out-of-band tip={CASH_TEST_TIP}", "expected the rider rating and its tip",
    )
    check_receipt(api, steps, ctx, fare, "CASH_PENDING_COLLECTION", pricing)
    snapshot = check_cash_snapshot(api, steps, ctx, fare)
    check_cash_history(api, steps, ctx, pricing, "CASH_PENDING_COLLECTION")
    pending = read_cash_projection(api, steps, ctx, "pending")
    check_cash_projection_delta(steps, baseline, pending, pricing, collected=False)

    path = f"/driver/rides/{ctx.trip_id}/cash-collection"
    command = driver_command_body(snapshot, snapshot["reservationId"], snapshot["matchingRound"])
    command["collectedAmountMinor"] = fare
    denied = api.post(path, token=ctx.rider_token, body=command)
    finish_step(steps, "cash.rider-forbidden", denied, denied.status == 403,
                "rider cannot confirm collection", "expected 403 for the rider role")

    applied = api.post(path, token=ctx.driver_token, body=command)
    body = applied.json if isinstance(applied.json, dict) else {}
    fact = body.get("cashCollection") if isinstance(body.get("cashCollection"), dict) else {}
    finish_step(
        steps, "cash.confirm", applied,
        applied.status == 200 and operation_outcome(applied) == "Applied"
        and body.get("tripId") == ctx.trip_id and body.get("paymentStatus") == "CASH_COLLECTED"
        and fact.get("confirmedByDriverId") == ctx.driver_id
        and fact.get("collectedAmountMinor") == fare and fact.get("currency") == pricing["currency"]
        and fact.get("operationId") == command["operationId"]
        and fact.get("reservationId") == command["reservationId"]
        and fact.get("matchingRound") == command["matchingRound"] and bool(fact.get("confirmedAt")),
        f"driver confirmed frozen fare {fare}", "expected a durable driver cash confirmation",
    )

    replay = api.post(path, token=ctx.driver_token, body=command)
    finish_step(steps, "cash.replay", replay, replay.status == 200
                and operation_outcome(replay) == "Replay" and replay.json == body,
                "same confirmation fact", "expected exact replay of the original confirmation")
    for label, changed in (
        ("different-operation", {**command, "operationId": str(uuid.uuid4())}),
        ("different-amount", {**command, "collectedAmountMinor": fare + CASH_TEST_TIP}),
    ):
        conflict = api.post(path, token=ctx.driver_token, body=changed)
        finish_step(steps, f"cash.{label}", conflict,
                    conflict.status == 409 and conflict.code == "CASH_CONFIRMATION_CONFLICT",
                    "conflicting confirmation rejected", "expected 409 CASH_CONFIRMATION_CONFLICT")

    receipt = check_receipt(api, steps, ctx, fare, "CASH_COLLECTED", pricing)
    receipt_fact = receipt["cashCollection"]
    if any(receipt_fact.get(key) != fact[key] for key in (
        "collectedAmountMinor", "confirmedAt", "confirmedByDriverId"
    )):
        steps.fail("cash.receipt-fact", 200, "receipt attestation differs from the applied fact")
    steps.pass_("cash.receipt-fact", 200, "receipt attestation matches the applied fact")
    check_cash_snapshot(api, steps, ctx, fare, fact)
    check_cash_history(api, steps, ctx, pricing, "CASH_COLLECTED")
    after = read_cash_projection(api, steps, ctx, "collected")
    check_cash_projection_delta(steps, baseline, after, pricing, collected=True)


def operation_outcome(response: Response) -> str:
    return next((value for name, value in response.headers.items()
                 if name.lower() == "x-operation-outcome"), "")


def check_wrong_rider(
    api: Api, steps: Steps, ctx: Context
) -> None:
    assert ctx.wrong_rider_token and ctx.trip_id
    response = api.get(f"/rides/{ctx.trip_id}", token=ctx.wrong_rider_token)
    ok = response.status == 404 and response.code == "ACTIVE_TRIP_NOT_FOUND"
    finish_step(
        steps,
        "wrong-rider.trip",
        response,
        ok,
        f"trip={ctx.trip_id} hidden from non-owner",
        "expected 404 ACTIVE_TRIP_NOT_FOUND",
    )


def check_terminal_chat(
    api: Api, steps: Steps, ctx: Context
) -> None:
    assert ctx.rider_token and ctx.trip_id
    read = api.get(
        f"/rides/{ctx.trip_id}/messages?limit=10", token=ctx.rider_token
    )
    ok = read.status == 409 and read.code == "CHAT_CLOSED"
    finish_step(
        steps,
        "chat.terminal-read",
        read,
        ok,
        f"trip={ctx.trip_id} CHAT_CLOSED",
        "expected 409 CHAT_CLOSED after completion",
    )

    send = api.post(
        f"/rides/{ctx.trip_id}/messages",
        token=ctx.rider_token,
        body={"body": "E2E terminal message", "clientMessageId": "e2e-terminal"},
    )
    ok = send.status == 409 and send.code == "CHAT_CLOSED"
    finish_step(
        steps,
        "chat.terminal-send",
        send,
        ok,
        f"trip={ctx.trip_id} CHAT_CLOSED",
        "expected 409 CHAT_CLOSED after completion",
    )


def cancel_path(
    api: Api,
    cfg: Config,
    steps: Steps,
    ctx: Context,
) -> None:
    assert ctx.rider_token
    quote = make_quote(api, cfg, steps, ctx.rider_token, None, "cancel.quote")
    snapshot = create_ride(
        api, cfg, steps, ctx, quote, None, "cancel.create"
    )
    trip_id = str(snapshot.get("tripId") or "")
    response = best_effort_cancel(api, ctx.rider_token, trip_id, snapshot)
    state = ""
    if isinstance(response.json, dict):
        state = str(response.json.get("state") or "")
    ok = response.status == 200 and state == "CANCELLED"
    finish_step(
        steps,
        "cancel.ride",
        response,
        ok,
        f"trip={trip_id} state=CANCELLED",
        "expected 200 CANCELLED",
    )

    gone = wait_no_active_trip(api, ctx.rider_token, cfg.cleanup_timeout_seconds)
    ok = gone.status == 404
    finish_step(
        steps,
        "cleanup.final-active",
        gone,
        ok,
        "no active Rider trip",
        "active trip remained after cancellation",
    )


def restore_driver_offline(
    api: Api, cfg: Config, steps: Steps, ctx: Context
) -> None:
    if not ctx.driver_token:
        steps.fail("driver.offline", "-", "Driver token is unavailable")
    state_response = get_driver_state(api, ctx.driver_token or "")
    if state_response.status != 200 or not isinstance(state_response.json, dict):
        steps.fail(
            "driver.offline",
            state_response.status,
            f"driver state read failed; {describe(state_response)}",
        )
    state = state_response.json
    status = str(state.get("status") or "UNKNOWN")
    if status == "OFFLINE":
        steps.pass_("driver.offline", state_response.status, "status=OFFLINE")
        ctx.driver_offline_done = True
        return
    if status != "AVAILABLE":
        steps.fail(
            "driver.offline",
            state_response.status,
            f"cannot restore OFFLINE from {status}; finish the active assignment",
        )

    body = {
        "deviceSessionId": ctx.driver_session_id,
        "sequenceNo": next_sequence(ctx, cfg),
        "messageId": str(uuid.uuid4()),
        "sessionEpoch": int(
            state.get("sessionEpoch") or ctx.driver_session_epoch or 0
        ),
    }
    response = api.post("/driver/go-offline", token=ctx.driver_token, body=body)
    if response.status == 409 and response.code in (
        "STALE_COMMAND",
        "STATE_CONFLICT",
    ):
        # One refetch/retry handles a late heartbeat or release transition.
        fresh = get_driver_state(api, ctx.driver_token or "")
        fresh_status = (
            str(fresh.json.get("status") or "")
            if fresh.status == 200 and isinstance(fresh.json, dict)
            else ""
        )
        if fresh_status == "OFFLINE":
            steps.pass_("driver.offline", fresh.status, "status=OFFLINE")
            ctx.driver_offline_done = True
            return
        if fresh_status == "AVAILABLE":
            body["sequenceNo"] = next_sequence(ctx, cfg)
            body["messageId"] = str(uuid.uuid4())
            response = api.post(
                "/driver/go-offline", token=ctx.driver_token, body=body
            )
    ok = (
        response.status == 200
        and isinstance(response.json, dict)
        and str(response.json.get("status") or "") == "OFFLINE"
    )
    finish_step(
        steps,
        "driver.offline",
        response,
        ok,
        "status=OFFLINE",
        "expected 200 OFFLINE",
    )
    ctx.driver_offline_done = True


def run_flow(api: Api, cfg: Config, steps: Steps, ctx: Context) -> None:
    health = api.get("/health/live")
    ok = (
        health.status == 200
        and isinstance(health.json, dict)
        and health.json.get("service") == "gateway"
    )
    finish_step(
        steps,
        "health",
        health,
        ok,
        "gateway live",
        "expected 200 live Gateway",
    )

    # Rider auth lifecycle: login -> session -> refresh -> session -> logout -> revoked.
    rider_login = login(
        api,
        steps,
        cfg.rider_identifier,
        cfg.rider_password,
        "rider.login",
        "Rider",
    )
    ctx.rider_login_token = rider_login["accessToken"]
    read_session(
        api, steps, rider_login["accessToken"], "rider.session", "Rider"
    )
    rider_refreshed = refresh_session(
        api,
        steps,
        str(rider_login.get("refreshToken") or ""),
        "rider.refresh",
    )
    rider_after_refresh = str(rider_refreshed["accessToken"])
    read_session(
        api,
        steps,
        rider_after_refresh,
        "rider.session-after-refresh",
        "Rider",
    )
    logout_session(
        api, steps, rider_after_refresh, "rider.logout"
    )
    revoked = api.get("/auth/session", token=rider_after_refresh)
    ok = revoked.status == 401
    finish_step(
        steps,
        "rider.logout-revoked",
        revoked,
        ok,
        "session revoked",
        "expected 401 after logout",
    )

    rider_final = login(
        api,
        steps,
        cfg.rider_identifier,
        cfg.rider_password,
        "rider.relogin",
        "Rider",
    )
    ctx.rider_token = cfg.rider_token or str(rider_final["accessToken"])
    if ctx.rider_token:
        add_secret(ctx.rider_token)

    # Driver approval/login, then require a Driver JWT with session claims.
    approve_driver(api, steps, cfg)
    driver_login = login(
        api,
        steps,
        cfg.driver_identifier,
        cfg.driver_password,
        "driver.login",
        "Driver",
    )
    ctx.driver_login_token = driver_login["accessToken"]
    read_session(
        api, steps, driver_login["accessToken"], "driver.session", "Driver"
    )
    ctx.driver_token = cfg.driver_token or str(driver_login["accessToken"])
    if ctx.driver_token:
        add_secret(ctx.driver_token)

    claims = jwt_claims(ctx.driver_token)
    token_epoch = claim_int(claims, "driver_session_epoch")
    token_session_id = claim_text(claims, "driver_session_id")
    ctx.driver_session_epoch = (
        cfg.driver_session_epoch if cfg.driver_session_epoch is not None else token_epoch
    )
    ctx.driver_session_id = cfg.driver_session_id or token_session_id
    if ctx.driver_session_id:
        add_secret(ctx.driver_session_id)

    initial_state = get_driver_state(api, ctx.driver_token or "")
    state_ok = initial_state.status == 200 and isinstance(initial_state.json, dict)
    if not state_ok:
        finish_step(
            steps,
            "driver.ride-token",
            initial_state,
            False,
            "",
            "expected 200 /driver/state before ride commands",
        )
    state_body = initial_state.json or {}
    ctx.driver_id = str(state_body.get("driverId") or "")
    state_epoch = int(state_body.get("sessionEpoch") or 0)
    claims_ok = (
        token_epoch is not None
        and bool(token_session_id)
        and token_epoch == state_epoch
    )
    finish_step(
        steps,
        "driver.ride-token",
        initial_state,
        claims_ok,
        f"sessionEpoch={state_epoch}",
        "Driver JWT lacks current driver_session_epoch/driver_session_id claims; "
        "set E2E_DRIVER_TOKEN to a re-minted Driver token (password login token cannot accept trips)",
    )

    cleanup_startup(api, cfg, steps, ctx)
    ensure_driver_free(api, cfg, steps, ctx, "driver.free")

    driver_state = send_driver_online(api, cfg, steps, ctx)
    ctx.driver_id = str(driver_state.get("driverId") or ctx.driver_id or "")
    send_driver_location(api, cfg, steps, ctx)
    if cfg.driver_settle_seconds > 0:
        time.sleep(cfg.driver_settle_seconds)

    cash_baseline = (read_cash_projection(api, steps, ctx, "baseline")
                     if cfg.payment_method == "CASH" else None)
    quote = make_quote(
        api, cfg, steps, ctx.rider_token, cfg.promo_code, "quote.valid-promo"
    )
    make_invalid_promo_quote(api, cfg, steps, ctx.rider_token)
    snapshot = create_ride(
        api, cfg, steps, ctx, quote, cfg.promo_code, "ride.create"
    )
    ctx.trip = snapshot
    ctx.trip_id = str(snapshot.get("tripId") or "")
    ctx.main_fare_minor = int(snapshot.get("_quoteTotal") or 0)
    if not ctx.trip_id:
        steps.fail("ride.create", 500, "ride response had no tripId")

    offer = poll_offer(api, cfg, steps, ctx)
    ctx.offer = offer
    accept_offer(api, steps, ctx, offer)

    assigned = wait_trip(
        api,
        cfg,
        steps,
        ctx,
        "ride.assigned",
        lambda trip: str(trip.get("state") or "")
        in ("DRIVER_ACCEPTED", "DRIVER_ARRIVED", "READY_TO_START", "IN_PROGRESS")
        and str(trip.get("assignedDriverId") or "") == ctx.driver_id,
        "the Driver assignment did not appear",
    )
    ctx.trip = assigned

    arrived = driver_command(
        api,
        cfg,
        steps,
        ctx,
        "ride.arrive",
        "arrived",
        {"DRIVER_ARRIVED", "READY_TO_START"},
        "arrival was rejected",
    )
    ctx.trip = arrived
    wait_trip(
        api,
        cfg,
        steps,
        ctx,
        "ride.arrived-status",
        lambda trip: str(trip.get("state") or "")
        in ("DRIVER_ARRIVED", "READY_TO_START"),
        "arrival state was not visible to the Rider",
    )

    challenge = read_pickup_challenge(api, cfg, steps, ctx)
    verify_pickup_pin(api, steps, ctx, challenge)

    ready = wait_trip(
        api,
        cfg,
        steps,
        ctx,
        "payment.ready",
        # Authoritative readiness signal: payment authorization on the Trip.
        # Either ordering is legal (docs/06 §7.3 #3): authorize-then-arrive
        # leaves the trip DRIVER_ARRIVED; arrive-then-authorize reaches
        # READY_TO_START. Both are start-eligible once authorized.
        lambda trip: str(trip.get("state") or "")
        in ("READY_TO_START", "DRIVER_ARRIVED")
        and bool(trip.get("isPaymentAuthorized")),
        "payment authorization did not make the trip start-eligible",
        timeout_seconds=cfg.payment_timeout_seconds,
    )
    ctx.trip = ready

    started = driver_command(
        api,
        cfg,
        steps,
        ctx,
        "ride.start",
        "start",
        {"IN_PROGRESS"},
        "start was rejected (payment or PIN verification not ready)",
    )
    ctx.trip = started
    wait_driver_status(
        api, cfg, steps, ctx, "driver.on-trip", {"ON_TRIP"}
    )

    client_message_id = "e2e-rider-" + uuid.uuid4().hex[:20]
    rider_message = chat_send(
        api,
        steps,
        ctx.rider_token or "",
        ctx.trip_id,
        "chat.send",
        "E2E rider pickup message",
        client_message_id,
    )
    chat_replay(
        api,
        steps,
        ctx.rider_token or "",
        ctx.trip_id,
        rider_message,
        "E2E rider pickup message",
        client_message_id,
    )
    chat_read(
        api,
        steps,
        ctx.driver_token or "",
        ctx.trip_id,
        str(rider_message.get("id") or ""),
    )
    chat_mark_read(
        api,
        steps,
        ctx.driver_token or "",
        ctx.trip_id,
        str(rider_message.get("id") or ""),
        "chat.driver-mark-read",
    )
    driver_message = chat_send(
        api,
        steps,
        ctx.driver_token or "",
        ctx.trip_id,
        "chat.driver-send",
        "E2E driver reply",
        "e2e-driver-" + uuid.uuid4().hex[:20],
    )
    chat_unread(
        api,
        steps,
        ctx.rider_token or "",
        ctx.trip_id,
        str(driver_message.get("id") or ""),
    )
    chat_mark_read(
        api,
        steps,
        ctx.rider_token or "",
        ctx.trip_id,
        str(driver_message.get("id") or ""),
        "chat.rider-mark-read",
    )

    completed = driver_command(
        api,
        cfg,
        steps,
        ctx,
        "ride.complete",
        "complete",
        {"COMPLETED"},
        "completion was rejected",
    )
    ctx.trip = completed
    ctx.trip_id = str(completed.get("tripId") or ctx.trip_id)
    wait_driver_status(
        api, cfg, steps, ctx, "driver.after-complete", {"AVAILABLE", "OFFLINE"}
    )

    if cash_baseline is not None:
        check_cash_confirmation(api, steps, ctx, quote["pricing"], cash_baseline)
    else:
        check_receipt(api, steps, ctx, ctx.main_fare_minor)
    check_earnings(api, steps, ctx, ctx.main_fare_minor)
    check_membership(api, steps, ctx)

    ensure_wrong_rider(api, steps, cfg, ctx)
    check_wrong_rider(api, steps, ctx)
    check_terminal_chat(api, steps, ctx)

    cancel_path(api, cfg, steps, ctx)
    ensure_driver_free(api, cfg, steps, ctx, "driver.free-after-cancel")
    restore_driver_offline(api, cfg, steps, ctx)

    if ctx.driver_login_token:
        final_driver_logout = api.post("/auth/logout", token=ctx.driver_login_token)
        if final_driver_logout.status in (204, 401):
            steps.pass_(
                "driver.logout-final",
                final_driver_logout.status,
                "session closed" if final_driver_logout.status == 204 else "already invalid",
            )
        else:
            steps.fail(
                "driver.logout-final",
                final_driver_logout.status,
                "expected 204",
            )
    if ctx.rider_token:
        final_rider_logout = api.post("/auth/logout", token=ctx.rider_token)
        if final_rider_logout.status in (204, 401):
            steps.pass_(
                "rider.logout-final",
                final_rider_logout.status,
                "session closed" if final_rider_logout.status == 204 else "already invalid",
            )
        else:
            steps.fail(
                "rider.logout-final",
                final_rider_logout.status,
                "expected 204",
            )


def cleanup_after_failure(
    api: Api, cfg: Config, steps: Steps, ctx: Context
) -> None:
    print("\nCleanup after failure (best effort)", flush=True)
    if not ctx.rider_token:
        return

    try:
        if ctx.trip_id:
            current = api.get(f"/rides/{ctx.trip_id}", token=ctx.rider_token)
            if current.status == 200 and isinstance(current.json, dict):
                snapshot = current.json
                state = str(snapshot.get("state") or "UNKNOWN")
                if state not in TERMINAL_STATES:
                    if state == "IN_PROGRESS":
                        if (
                            ctx.driver_token
                            and str(snapshot.get("assignedDriverId") or "")
                            == (ctx.driver_id or "")
                            and snapshot.get("reservationId")
                        ):
                            response = api.post(
                                f"/driver/rides/{ctx.trip_id}/complete",
                                token=ctx.driver_token,
                                body=driver_command_body(
                                    snapshot,
                                    str(snapshot.get("reservationId")),
                                    int(snapshot.get("matchingRound") or 0),
                                ),
                            )
                            steps.record(
                                "cleanup.failure-trip",
                                response.status == 200,
                                response.status,
                                f"complete trip={ctx.trip_id}; {describe(response)}",
                            )
                        else:
                            steps.record(
                                "cleanup.failure-trip",
                                False,
                                current.status,
                                f"trip={ctx.trip_id} is IN_PROGRESS and cannot be cancelled",
                            )
                    elif state in CANCELLABLE_STATES:
                        response = best_effort_cancel(
                            api, ctx.rider_token, ctx.trip_id, snapshot
                        )
                        steps.record(
                            "cleanup.failure-trip",
                            response.status == 200,
                            response.status,
                            f"cancel trip={ctx.trip_id}; {describe(response)}",
                        )
                    else:
                        steps.record(
                            "cleanup.failure-trip",
                            False,
                            current.status,
                            f"trip={ctx.trip_id} state={state}",
                        )
    except Exception as exc:  # noqa: BLE001 - cleanup must not hide the original failure
        steps.record("cleanup.failure-trip", False, "-", type(exc).__name__)

    try:
        active = api.get("/rides/active", token=ctx.rider_token)
        if active.status == 200 and isinstance(active.json, dict):
            snapshot = active.json
            trip_id = str(snapshot.get("tripId") or "")
            state = str(snapshot.get("state") or "UNKNOWN")
            if (
                state == "IN_PROGRESS"
                and ctx.driver_token
                and snapshot.get("reservationId")
                and str(snapshot.get("assignedDriverId") or "")
                == (ctx.driver_id or "")
            ):
                response = api.post(
                    f"/driver/rides/{trip_id}/complete",
                    token=ctx.driver_token,
                    body=driver_command_body(
                        snapshot,
                        str(snapshot.get("reservationId")),
                        int(snapshot.get("matchingRound") or 0),
                    ),
                )
                steps.record(
                    "cleanup.failure-active",
                    response.status == 200,
                    response.status,
                    f"complete active trip={trip_id}; {describe(response)}",
                )
            elif state in CANCELLABLE_STATES:
                response = best_effort_cancel(
                    api, ctx.rider_token, trip_id, snapshot
                )
                steps.record(
                    "cleanup.failure-active",
                    response.status == 200,
                    response.status,
                    f"cancel active trip={trip_id}",
                )
            else:
                steps.record(
                    "cleanup.failure-active",
                    False,
                    active.status,
                    f"active trip={trip_id} state={state}",
                )
        elif active.status == 404:
            steps.record("cleanup.failure-active", True, 404, "none")
        else:
            steps.record(
                "cleanup.failure-active",
                False,
                active.status,
                describe(active),
            )
    except Exception as exc:  # noqa: BLE001
        steps.record("cleanup.failure-active", False, "-", type(exc).__name__)

    try:
        if ctx.driver_token and not ctx.driver_offline_done:
            ensure_driver_free(api, cfg, steps, ctx, "driver.free-cleanup")
            restore_driver_offline(api, cfg, steps, ctx)
    except Exception:  # noqa: BLE001 - already recorded by the helpers
        pass


def main() -> int:
    steps = Steps()
    try:
        cfg = load_config()
    except ConfigFailure as exc:
        steps.record("config", False, "-", str(exc))
        steps.summary()
        return 1

    steps.pass_("config", "ENV", f"base={cfg.base_url}")
    api = Api(cfg.base_url, cfg.http_timeout_seconds)
    ctx = Context()
    failed = False
    try:
        run_flow(api, cfg, steps, ctx)
    except StepFailure:
        failed = True
    except TransportFailure as exc:
        steps.record("transport", False, "-", str(exc))
        failed = True
    except Exception as exc:  # noqa: BLE001 - no stack trace, may contain request data
        steps.record("unexpected", False, "-", f"{type(exc).__name__}: {exc}")
        failed = True

    if failed:
        cleanup_after_failure(api, cfg, steps, ctx)

    steps.summary()
    return 0 if steps.failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
