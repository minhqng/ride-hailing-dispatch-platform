#!/usr/bin/env python3
"""Reactive remote Driver bot for the TỚI demo.

The bot does not create a fake trip. It logs in as a real Driver, recovers a
server-issued Driver session, goes online at the configured pickup, polls the
current Driver offer, accepts the Rider-created trip, verifies the Rider PIN,
starts, streams location updates along a real route (or a straight-line
fallback), completes the trip, reads the receipt and restores OFFLINE.

Python 3.9+ standard library only. Run from the repository root:

    python scripts/demo/driver_bot.py --dry-run

Live demo (secrets are read from the environment, never printed):

    python scripts/demo/driver_bot.py

The Rider account must be the same account the tablet is using: the bot reads
the pickup PIN through the Rider API and the tablet must show the same trip.
Tokens, passwords, the Driver session id and the PIN are redacted from output.
"""

from __future__ import annotations

import argparse
import json
import math
import os
import sys
import time
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Any, Callable, Optional, Sequence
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
DRIVER_ONLINE_STATES = {"AVAILABLE", "OFFLINE"}
_SECRETS: set[str] = set()
OFFER_POLL_SECONDS = 2.0


# ---------------------------------------------------------------------------
# Output safety


def add_secret(value: Optional[str]) -> None:
    if value and len(value) >= 4:
        _SECRETS.add(value)


def redact(text: str) -> str:
    result = text
    for secret in sorted(_SECRETS, key=len, reverse=True):
        result = result.replace(secret, "***")
    return result


def say(message: str) -> None:
    print(redact(message), flush=True)


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def utc_iso(value: Optional[datetime] = None) -> str:
    moment = value or utc_now()
    return moment.isoformat(timespec="milliseconds").replace("+00:00", "Z")


def mask_pin(pin: Optional[str]) -> str:
    length = len(pin or "")
    return "*" * max(3, min(length, 8))


# ---------------------------------------------------------------------------
# Errors


class ConfigFailure(RuntimeError):
    pass


class StepFailure(RuntimeError):
    pass


class TransportFailure(RuntimeError):
    pass


class Blocker(RuntimeError):
    """A precondition needs operator attention; nothing was faked or forced."""


class NoOffer(RuntimeError):
    pass


# ---------------------------------------------------------------------------
# Minimal JSON API


@dataclass
class Response:
    status: int
    json: Optional[Any]
    text: str
    headers: dict[str, str]

    @property
    def code(self) -> str:
        if isinstance(self.json, dict):
            for key in ("code", "errorCode", "outcome"):
                value = self.json.get(key)
                if isinstance(value, str) and value:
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
        request_headers = {
            "Accept": "application/json",
            "User-Agent": "toi-driver-bot/1.0",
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
            self.base_url + path,
            data=data,
            headers=request_headers,
            method=method.upper(),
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


# ---------------------------------------------------------------------------
# Configuration


@dataclass(frozen=True)
class Config:
    base_url: str
    driver_identifier: str
    driver_password: str
    rider_identifier: str
    rider_password: str
    pickup_lat: float
    pickup_lon: float
    pace_seconds: float
    offer_timeout_seconds: float
    state_timeout_seconds: float
    payment_timeout_seconds: float
    offline_timeout_seconds: float
    http_timeout_seconds: int
    max_steps: int
    route_costing: str
    replacement_driver_identifier: Optional[str] = None
    replacement_driver_password: Optional[str] = None


def env_value(name: str) -> Optional[str]:
    value = os.environ.get(name)
    return value if value not in (None, "") else None


def required_env(name: str) -> str:
    value = env_value(name)
    if value is None or not value.strip():
        raise ConfigFailure(f"{name} is required")
    return value.strip()


def float_env(
    name: str, default: float, minimum: float, maximum: float
) -> float:
    raw = env_value(name)
    if raw is None:
        return default
    try:
        value = float(raw)
    except ValueError as exc:
        raise ConfigFailure(f"{name} must be a number") from exc
    if not math.isfinite(value) or value < minimum or value > maximum:
        raise ConfigFailure(f"{name} must be between {minimum} and {maximum}")
    return value


def int_env(name: str, default: int, minimum: int, maximum: int) -> int:
    raw = env_value(name)
    if raw is None:
        return default
    try:
        value = int(raw)
    except ValueError as exc:
        raise ConfigFailure(f"{name} must be an integer") from exc
    if value < minimum or value > maximum:
        raise ConfigFailure(f"{name} must be between {minimum} and {maximum}")
    return value


def coordinate_env(name: str, default: float, latitude: bool) -> float:
    raw = env_value(name)
    try:
        value = float(raw) if raw is not None else default
    except ValueError as exc:
        raise ConfigFailure(f"{name} must be a number") from exc
    limit = 90.0 if latitude else 180.0
    if not math.isfinite(value) or value < -limit or value > limit:
        raise ConfigFailure(f"{name} is outside WGS-84 bounds")
    return value


def base_url_env() -> str:
    raw = required_env("DEMO_BASE_URL")
    parsed = parse.urlparse(raw)
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        raise ConfigFailure("DEMO_BASE_URL must be an absolute http(s) URL")
    if parsed.path not in ("", "/") or parsed.query or parsed.fragment:
        raise ConfigFailure("DEMO_BASE_URL must be a bare origin without path/query")
    return f"{parsed.scheme}://{parsed.netloc}".rstrip("/")


def load_config(rescue: bool = False) -> Config:
    driver_identifier = required_env("DEMO_DRIVER_IDENTIFIER")
    driver_password = required_env("DEMO_DRIVER_PASSWORD")
    rider_identifier = required_env("DEMO_RIDER_IDENTIFIER")
    rider_password = required_env("DEMO_RIDER_PASSWORD")
    for secret in (driver_password, rider_password):
        add_secret(secret)

    replacement_identifier: Optional[str] = None
    replacement_password: Optional[str] = None
    if rescue:
        replacement_identifier = required_env("DEMO_REPLACEMENT_DRIVER_IDENTIFIER")
        replacement_password = required_env("DEMO_REPLACEMENT_DRIVER_PASSWORD")
        add_secret(replacement_password)
        if replacement_identifier.lower() == driver_identifier.lower():
            raise ConfigFailure(
                "DEMO_REPLACEMENT_DRIVER_IDENTIFIER must differ from "
                "DEMO_DRIVER_IDENTIFIER in rescue mode"
            )

    costing = (env_value("DEMO_ROUTE_COSTING") or "auto").strip().lower()
    if costing not in ("auto", "bicycle", "pedestrian"):
        raise ConfigFailure("DEMO_ROUTE_COSTING must be auto, bicycle or pedestrian")

    return Config(
        base_url=base_url_env(),
        driver_identifier=driver_identifier,
        driver_password=driver_password,
        rider_identifier=rider_identifier,
        rider_password=rider_password,
        pickup_lat=coordinate_env("DEMO_PICKUP_LAT", 21.0287, True),
        pickup_lon=coordinate_env("DEMO_PICKUP_LON", 105.8524, False),
        pace_seconds=float_env("DEMO_PACE_SECONDS", 3.0, 0.2, 60.0),
        offer_timeout_seconds=float_env("DEMO_OFFER_TIMEOUT_SECONDS", 300.0, 10.0, 3600.0),
        state_timeout_seconds=float_env("DEMO_STATE_TIMEOUT_SECONDS", 90.0, 5.0, 600.0),
        payment_timeout_seconds=float_env("DEMO_PAYMENT_TIMEOUT_SECONDS", 90.0, 5.0, 600.0),
        offline_timeout_seconds=float_env("DEMO_OFFLINE_TIMEOUT_SECONDS", 30.0, 5.0, 300.0),
        http_timeout_seconds=int_env("DEMO_HTTP_TIMEOUT_SECONDS", 20, 3, 120),
        max_steps=int_env("DEMO_MAX_STEPS", 40, 2, 500),
        route_costing=costing,
        replacement_driver_identifier=replacement_identifier,
        replacement_driver_password=replacement_password,
    )


# ---------------------------------------------------------------------------
# Bot state


class Sequence:
    """Strictly increasing int64-safe command sequence based on wall time."""

    def __init__(self) -> None:
        self.value = time.time_ns()

    def next(self) -> int:
        candidate = time.time_ns()
        if candidate <= self.value:
            candidate = self.value + 1
        self.value = candidate
        return candidate


@dataclass
class DriverGrant:
    driver_id: str
    epoch: int
    session_id: str
    status: str
    version: int
    current_trip_id: Optional[str] = None
    current_reservation_id: Optional[str] = None

    def headers(self) -> dict[str, str]:
        return {
            "X-Driver-Session-Epoch": str(self.epoch),
            "X-Driver-Session-Id": self.session_id,
        }


@dataclass
class BotContext:
    label: str = "driver"
    driver_token: Optional[str] = None
    rider_token: Optional[str] = None
    driver_login_token: Optional[str] = None
    rider_login_token: Optional[str] = None
    grant: Optional[DriverGrant] = None
    sequence: Sequence = field(default_factory=Sequence)
    last_captured: Optional[datetime] = None
    trip_id: Optional[str] = None
    accepted: bool = False
    completed: bool = False
    trip_terminal: bool = False
    offline_done: bool = False
    offer: Optional[dict[str, Any]] = None
    last_snapshot: Optional[dict[str, Any]] = None
    replacement: Optional["BotContext"] = None
    rescued: bool = False
    rescue_rejected: bool = False

    def session_headers(self) -> dict[str, str]:
        return self.grant.headers() if self.grant else {}

    def captured_at(self, extra_seconds: float = 0.0) -> str:
        candidate = utc_now() + timedelta(seconds=extra_seconds)
        if self.last_captured and candidate <= self.last_captured:
            candidate = self.last_captured + timedelta(milliseconds=1)
        self.last_captured = candidate
        return utc_iso(candidate)


# ---------------------------------------------------------------------------
# Auth and Driver session


def login(
    api: Api, identifier: str, password: str, role: str, label: str
) -> dict[str, Any]:
    response = api.post(
        "/auth/login",
        body={"accountIdentifier": identifier, "password": password},
    )
    if response.status != 200 or not isinstance(response.json, dict):
        raise Blocker(f"{label} login rejected HTTP {response.status}; {describe(response)}")
    body = response.json
    if body.get("mfaRequired"):
        raise Blocker(f"{label} login requires MFA; this bot does not support MFA")
    if body.get("role") != role:
        raise Blocker(
            f"{label} login returned role={body.get('role')!r}; expected {role!r}"
        )
    token = body.get("accessToken")
    if not isinstance(token, str) or not token:
        raise Blocker(f"{label} login returned no access token")
    add_secret(token)
    add_secret(body.get("refreshToken"))
    say(f"[login] {label} ok role={role}")
    return body


def read_driver_state(api: Api, ctx: BotContext) -> dict[str, Any]:
    if not ctx.driver_token:
        raise Blocker("Driver token is unavailable")
    last: Optional[Response] = None
    for attempt in range(3):
        try:
            last = api.get(
                "/driver/state",
                token=ctx.driver_token,
                headers=ctx.session_headers(),
            )
        except TransportFailure:
            if attempt < 2:
                time.sleep(1.0)
                continue
            raise
        if last.status == 200 and isinstance(last.json, dict):
            return last.json
        if last.status == 503 and attempt < 2:
            time.sleep(1.0)
            continue
        break
    assert last is not None
    if last.status == 404 and last.code == "DRIVER_UNKNOWN":
        raise Blocker(
            "Driver identity authenticated, but the Driver authority has no row for "
            "this subject; seed the Driver row or check DEMO_DRIVER_IDENTIFIER"
        )
    if last.status in (401, 403):
        raise Blocker(
            f"Driver state rejected HTTP {last.status}; {describe(last)}"
        )
    raise StepFailure(
        f"Driver state read failed HTTP {last.status}; {describe(last)}"
    )


def recover_driver_session(api: Api, ctx: BotContext, state: dict[str, Any]) -> None:
    """Always obtain a fresh server-issued epoch/session for this bot run."""
    if not ctx.driver_token:
        raise Blocker("Driver token is unavailable")
    expected_epoch = int(state.get("sessionEpoch") or 0)
    expected_version = int(state.get("version") or 0)
    request_id = str(uuid.uuid4())
    last: Optional[Response] = None

    for attempt in range(3):
        last = api.post(
            "/driver/session-recoveries",
            token=ctx.driver_token,
            body={
                "requestId": request_id,
                "expectedEpoch": expected_epoch,
                "expectedVersion": expected_version,
            },
        )
        if last.status == 200 and isinstance(last.json, dict):
            session_id = str(last.json.get("sessionId") or "")
            epoch = int(last.json.get("epoch") or 0)
            if not session_id or epoch <= 0:
                raise StepFailure(
                    "session recovery returned an incomplete grant "
                    f"(epoch={epoch}, sessionPresent={bool(session_id)})"
                )
            add_secret(session_id)
            driver_id = str(state.get("driverId") or "")
            if not driver_id:
                raise Blocker("Driver state has no driverId")
            ctx.grant = DriverGrant(
                driver_id=driver_id,
                epoch=epoch,
                session_id=session_id,
                status=str(state.get("status") or "UNKNOWN"),
                version=int(state.get("version") or 0),
                current_trip_id=str(state.get("currentTripId") or "") or None,
                current_reservation_id=str(state.get("currentReservationId") or "")
                or None,
            )
            say(f"[driver] session recovered epoch={epoch}")
            return
        if last.status == 409:
            fresh = read_driver_state(api, ctx)
            expected_epoch = int(fresh.get("sessionEpoch") or 0)
            expected_version = int(fresh.get("version") or 0)
            request_id = str(uuid.uuid4())
            if attempt < 2:
                time.sleep(0.3)
                continue
        if last.status == 503 and last.code == "UNKNOWN_COMMIT":
            # Look up the durable grant for this request before inventing a retry.
            lookup = api.get(
                f"/driver/session-recoveries/{request_id}", token=ctx.driver_token
            )
            if lookup.status == 200 and isinstance(lookup.json, dict):
                last = lookup
                session_id = str(lookup.json.get("sessionId") or "")
                epoch = int(lookup.json.get("epoch") or 0)
                if session_id and epoch > 0:
                    add_secret(session_id)
                    ctx.grant = DriverGrant(
                        driver_id=str(state.get("driverId") or ""),
                        epoch=epoch,
                        session_id=session_id,
                        status=str(state.get("status") or "UNKNOWN"),
                        version=int(state.get("version") or 0),
                        current_trip_id=str(state.get("currentTripId") or "") or None,
                        current_reservation_id=str(
                            state.get("currentReservationId") or ""
                        )
                        or None,
                    )
                    say(f"[driver] session recovered epoch={epoch} (commit reconciled)")
                    return
        break

    assert last is not None
    raise Blocker(
        "Driver session recovery was rejected "
        f"HTTP {last.status}; {describe(last)}. "
        "Another Driver process may be changing this row; retry after it settles."
    )


def go_online(api: Api, cfg: Config, ctx: BotContext) -> None:
    if not ctx.driver_token or not ctx.grant:
        raise Blocker("Driver token or session grant is missing")
    status = ctx.grant.status
    if status == "RESERVED":
        say("[driver] already RESERVED; using the existing offer instead of go-online")
        return
    if status == "ON_TRIP":
        trip = ctx.grant.current_trip_id or "unknown"
        raise Blocker(
            f"Driver is ON_TRIP for trip={trip}; finish that ride or reset the Driver "
            "before starting the bot"
        )
    if status == "AVAILABLE":
        say("[driver] already AVAILABLE; refreshing the live location")
        return
    if status != "OFFLINE":
        raise Blocker(f"Driver status={status} cannot go online")

    last: Optional[Response] = None
    for attempt in range(4):
        body = {
            "deviceSessionId": ctx.grant.session_id,
            "sequenceNo": ctx.sequence.next(),
            "messageId": str(uuid.uuid4()),
            "lat": cfg.pickup_lat,
            "lon": cfg.pickup_lon,
            "capturedAt": ctx.captured_at(),
            "accuracyMeters": 15.0,
            "sessionEpoch": ctx.grant.epoch,
        }
        last = api.post("/driver/go-online", token=ctx.driver_token, body=body,
                        headers=ctx.session_headers())
        if last.status == 200 and isinstance(last.json, dict):
            ctx.grant.status = str(last.json.get("status") or "AVAILABLE")
            say(f"[driver] online status={ctx.grant.status} at pickup")
            return
        if last.status == 409 and last.code in ("STALE_COMMAND", "STALE_FIX"):
            if last.code == "STALE_FIX":
                ctx.captured_at(0.5)
            time.sleep(0.2)
            continue
        if last.status == 409 and last.code == "STATE_CONFLICT":
            fresh = read_driver_state(api, ctx)
            fresh_status = str(fresh.get("status") or "UNKNOWN")
            if fresh_status == "AVAILABLE":
                ctx.grant.status = "AVAILABLE"
                say("[driver] already AVAILABLE (concurrent transition)")
                return
            raise Blocker(
                f"go-online conflict: Driver is {fresh_status}; "
                "an active assignment blocks going online"
            )
        if last.status in (401, 403):
            raise Blocker(
                f"go-online rejected HTTP {last.status}; {describe(last)}"
            )
        break

    assert last is not None
    raise StepFailure(f"go-online failed HTTP {last.status}; {describe(last)}")


def ensure_available(api: Api, cfg: Config, ctx: BotContext) -> None:
    """Read the authoritative state after recovery and make the Driver AVAILABLE."""
    if not ctx.grant:
        raise Blocker("Driver session grant is missing")
    state = read_driver_state(api, ctx)
    ctx.grant.status = str(state.get("status") or "UNKNOWN")
    ctx.grant.version = int(state.get("version") or 0)
    ctx.grant.current_trip_id = str(state.get("currentTripId") or "") or None
    ctx.grant.current_reservation_id = (
        str(state.get("currentReservationId") or "") or None
    )
    say(
        f"[driver] state status={ctx.grant.status} version={ctx.grant.version} "
        f"epoch={ctx.grant.epoch}"
    )
    go_online(api, cfg, ctx)

    if ctx.grant.status == "AVAILABLE":
        strict_location(api, cfg, ctx)
    elif ctx.grant.status == "RESERVED":
        say("[driver] reserved assignment detected; location will follow on trip start")
    else:
        raise Blocker(f"Driver status={ctx.grant.status} is not ready for offers")


def strict_location(api: Api, cfg: Config, ctx: BotContext) -> None:
    if not post_location(
        api, cfg, ctx, cfg.pickup_lat, cfg.pickup_lon, strict=True, label="pickup"
    ):
        raise StepFailure("initial Driver location was not accepted")
    say("[driver] live location posted at pickup")


# ---------------------------------------------------------------------------
# Trip snapshots


def read_trip(
    api: Api,
    ctx: BotContext,
    trip_id: str,
    prefer_rider: bool = False,
    required: bool = True,
) -> Optional[dict[str, Any]]:
    if prefer_rider and ctx.rider_token:
        response = api.get(f"/rides/{trip_id}", token=ctx.rider_token)
        if response.status == 200 and isinstance(response.json, dict):
            return response.json
        if response.status == 404 and not required:
            return None
        if response.status in (401, 403):
            raise Blocker(f"Rider trip read rejected; {describe(response)}")
        if not required and response.status >= 500:
            return None
        if response.status != 200:
            raise StepFailure(
                f"Rider trip read failed HTTP {response.status}; {describe(response)}"
            )
    if ctx.driver_token:
        response = api.get(
            f"/driver/rides/{trip_id}",
            token=ctx.driver_token,
            headers=ctx.session_headers(),
        )
        if response.status == 200 and isinstance(response.json, dict):
            return response.json
        if response.status == 404 and not required:
            return None
        if response.status in (401, 403):
            raise Blocker(f"Driver trip read rejected; {describe(response)}")
        if not required and response.status >= 500:
            return None
        if response.status != 200:
            raise StepFailure(
                f"Driver trip read failed HTTP {response.status}; {describe(response)}"
            )
    if required:
        raise Blocker("No authenticated Ride snapshot reader is available")
    return None


def wait_trip_state(
    api: Api,
    cfg: Config,
    ctx: BotContext,
    trip_id: str,
    label: str,
    predicate: Callable[[dict[str, Any]], bool],
    timeout_seconds: Optional[float] = None,
    prefer_rider: bool = False,
) -> dict[str, Any]:
    timeout = timeout_seconds or cfg.state_timeout_seconds
    deadline = time.monotonic() + timeout
    last_state = "UNKNOWN"
    last: Optional[dict[str, Any]] = None
    next_heartbeat = time.monotonic() + 10.0
    while time.monotonic() < deadline:
        snapshot = read_trip(
            api, ctx, trip_id, prefer_rider=prefer_rider, required=False
        )
        if snapshot is None:
            time.sleep(0.5)
            continue
        last = snapshot
        last_state = str(snapshot.get("state") or "UNKNOWN")
        if predicate(snapshot):
            ctx.last_snapshot = snapshot
            return snapshot
        if last_state in TERMINAL_STATES:
            raise StepFailure(
                f"{label}: trip={trip_id} reached terminal state {last_state}"
            )
        if time.monotonic() >= next_heartbeat:
            say(f"[wait] {label}: state={last_state} elapsed<{int(timeout)}s")
            next_heartbeat = time.monotonic() + 10.0
        time.sleep(0.5)
    raise StepFailure(
        f"{label}: timed out after {int(timeout)}s waiting for trip={trip_id}; "
        f"last={last_state}"
    )


def driver_command_body(
    snapshot: dict[str, Any],
    ctx: BotContext,
    operation_id: Optional[str] = None,
) -> dict[str, Any]:
    reservation = str(
        snapshot.get("reservationId")
        or (ctx.offer or {}).get("reservationId")
        or (ctx.grant.current_reservation_id if ctx.grant else "")
        or ""
    )
    if not reservation:
        raise StepFailure("Trip snapshot has no reservationId")
    matching_round = snapshot.get("matchingRound")
    if matching_round is None:
        matching_round = (ctx.offer or {}).get("matchingRound") or 0
    return {
        "operationId": operation_id or str(uuid.uuid4()),
        "reservationId": reservation,
        "matchingRound": int(matching_round or 0),
        "expectedVersion": int(snapshot.get("statusVersion") or 0),
    }


# ---------------------------------------------------------------------------
# Offer, accept, arrive


def poll_offer(api: Api, cfg: Config, ctx: BotContext) -> dict[str, Any]:
    if not ctx.driver_token:
        raise Blocker("Driver token is unavailable")
    deadline = time.monotonic() + cfg.offer_timeout_seconds
    started = time.monotonic()
    last_outcome: Optional[str] = None
    last_printed: Optional[str] = None
    next_heartbeat = started + 20.0
    next_poll = time.monotonic()
    say(f"[offer] polling /driver-offers/current every {OFFER_POLL_SECONDS:g}s")

    while time.monotonic() < deadline:
        response = api.get(
            "/driver-offers/current",
            token=ctx.driver_token,
            headers=ctx.session_headers(),
        )
        if response.status == 200 and isinstance(response.json, dict):
            outcome = str(response.json.get("outcome") or "UNKNOWN").upper()
            offer = response.json.get("offer")
            last_outcome = outcome
            if outcome == "CURRENT" and isinstance(offer, dict):
                trip_id = str(offer.get("tripId") or "")
                reservation = str(offer.get("reservationId") or "")
                if trip_id and reservation:
                    if last_printed != outcome + reservation:
                        say(
                            f"[offer] CURRENT trip={trip_id} round={offer.get('matchingRound')} "
                            f"driverVersion={offer.get('driverVersion')} "
                            f"expiresAt={offer.get('expiresAt')}"
                        )
                        last_printed = outcome + reservation
                    ctx.offer = offer
                    return offer
            elif outcome == "EXPIRED" and last_printed != "EXPIRED":
                say("[offer] current offer EXPIRED; waiting for a fresh matching round")
                last_printed = "EXPIRED"
            elif outcome == "NONE" and last_printed != "NONE":
                say("[offer] no current offer yet")
                last_printed = "NONE"
            if time.monotonic() >= next_heartbeat:
                say(
                    f"[offer] waiting {int(time.monotonic() - started)}s "
                    f"outcome={last_outcome}"
                )
                next_heartbeat = time.monotonic() + 20.0
        elif response.status == 403:
            raise Blocker(
                "offer read rejected (DRIVER_SESSION_INVALID). If this stack predates "
                "the X-Driver-Session-Epoch/X-Driver-Session-Id contract, rebuild "
                "Gateway and Trip from this tree; otherwise the Driver session was "
                f"superseded; {describe(response)}"
            )
        elif response.status in (401, 404):
            raise Blocker(
                f"offer read rejected HTTP {response.status}; {describe(response)}"
            )
        elif response.status == 503:
            if time.monotonic() >= next_heartbeat:
                say(f"[offer] dependency unavailable; retrying ({describe(response)})")
                next_heartbeat = time.monotonic() + 20.0
        # Keep the promised 2-second cadence even when a read is slow.
        next_poll += OFFER_POLL_SECONDS
        remaining = next_poll - time.monotonic()
        if remaining > 0:
            time.sleep(remaining)
        else:
            next_poll = time.monotonic()

    raise NoOffer(
        f"no CURRENT offer within {int(cfg.offer_timeout_seconds)}s "
        f"(last outcome={last_outcome or 'UNKNOWN'})"
    )


def accept_offer(api: Api, ctx: BotContext, offer: dict[str, Any]) -> None:
    if not ctx.driver_token:
        raise Blocker("Driver token is unavailable")
    trip_id = str(offer.get("tripId") or "")
    reservation = str(offer.get("reservationId") or "")
    matching_round = int(offer.get("matchingRound") or 0)
    expected_version = int(offer.get("driverVersion") or 0)
    correlation = str(offer.get("correlationId") or "")
    if not trip_id or not reservation or not correlation:
        raise StepFailure("CURRENT offer is missing trip, reservation or correlation id")

    body = {
        "operationId": str(uuid.uuid4()),
        "reservationId": reservation,
        "matchingRound": matching_round,
        "expectedVersion": expected_version,
        "correlationId": correlation,
    }
    response = api.post(
        f"/driver/trips/{trip_id}/accept",
        token=ctx.driver_token,
        body=body,
        headers=ctx.session_headers(),
    )
    outcome = (
        str(response.json.get("outcome") or "")
        if isinstance(response.json, dict)
        else ""
    )
    if response.status == 200 and outcome in ("Applied", "Replay"):
        ctx.trip_id = trip_id
        ctx.accepted = True
        say(f"[ride] accept trip={trip_id} outcome={outcome}")
        return
    if response.status == 403:
        raise Blocker(f"accept rejected (session invalid); {describe(response)}")
    if response.status == 409:
        raise StepFailure(
            f"accept lost the offer race; refresh the offer; {describe(response)}"
        )
    raise StepFailure(
        f"accept failed HTTP {response.status}; {describe(response)}"
    )


def arrive(api: Api, cfg: Config, ctx: BotContext) -> dict[str, Any]:
    if not ctx.trip_id or not ctx.driver_token:
        raise Blocker("Trip id or Driver token is missing")
    snapshot = wait_trip_state(
        api,
        cfg,
        ctx,
        ctx.trip_id,
        "ride.assigned",
        lambda s: str(s.get("state") or "")
        in ("DRIVER_ACCEPTED", "DRIVER_ARRIVED", "READY_TO_START", "IN_PROGRESS")
        and str(s.get("assignedDriverId") or "") == (
            ctx.grant.driver_id if ctx.grant else ""
        ),
        prefer_rider=False,
    )
    state = str(snapshot.get("state") or "")
    if state in ("DRIVER_ARRIVED", "IN_PROGRESS"):
        say(f"[ride] arrival already reflected state={state}")
        return snapshot
    if state == "READY_TO_START":
        # Payment can authorize before the arrival command. Arriving from
        # READY_TO_START legally regresses the trip to DRIVER_ARRIVED and
        # leaves no event to move it back, so preserve the startable state.
        say(
            "[ride] payment authorized before arrival; preserving READY_TO_START "
            "(arrival skipped to avoid a stuck DRIVER_ARRIVED state)"
        )
        return snapshot

    for attempt in range(3):
        snapshot = read_trip(api, ctx, ctx.trip_id, prefer_rider=False) or snapshot
        body = driver_command_body(snapshot, ctx)
        response = api.post(
            f"/driver/rides/{ctx.trip_id}/arrived",
            token=ctx.driver_token,
            body=body,
            headers=ctx.session_headers(),
        )
        if response.status == 200 and isinstance(response.json, dict):
            arrived = response.json
            say(
                f"[ride] arrived state={arrived.get('state')} "
                f"version={arrived.get('statusVersion')}"
            )
            ctx.last_snapshot = arrived
            return arrived
        if response.status == 409 and response.code in (
            "STALE_VERSION",
            "STALE_ASSIGNMENT",
        ) and attempt < 2:
            time.sleep(0.5)
            continue
        raise StepFailure(f"arrival rejected; {describe(response)}")
    raise StepFailure("arrival could not be confirmed")


# ---------------------------------------------------------------------------
# Rider PIN and start


def ensure_rider(api: Api, cfg: Config, ctx: BotContext) -> None:
    if ctx.rider_token:
        return
    pair = login(
        api, cfg.rider_identifier, cfg.rider_password, "Rider", "rider"
    )
    ctx.rider_token = str(pair.get("accessToken") or "")
    ctx.rider_login_token = ctx.rider_token


def read_pickup_pin(api: Api, cfg: Config, ctx: BotContext) -> dict[str, Any]:
    if not ctx.trip_id or not ctx.rider_token:
        raise Blocker("Trip id or Rider token is missing")
    deadline = time.monotonic() + cfg.state_timeout_seconds
    last: Optional[Response] = None
    next_heartbeat = time.monotonic() + 10.0
    while time.monotonic() < deadline:
        last = api.get(
            f"/rides/{ctx.trip_id}/pickup-challenge", token=ctx.rider_token
        )
        if last.status == 200 and isinstance(last.json, dict):
            pin = str(last.json.get("pin") or "")
            challenge_id = str(last.json.get("challengeId") or "")
            add_secret(pin)
            if not challenge_id or not pin or not pin.isdigit():
                raise StepFailure("pickup challenge response lacked a numeric PIN")
            say(
                f"[pin] challenge={challenge_id} pin={mask_pin(pin)} "
                f"state={last.json.get('state')}"
            )
            return last.json
        if last.status in (401, 403):
            raise Blocker(f"PIN read rejected; {describe(last)}")
        if last.status == 410:
            raise StepFailure(f"PIN challenge expired or revoked; {describe(last)}")
        if last.status == 400:
            raise StepFailure(f"PIN challenge rejected; {describe(last)}")
        if last.status in (404, 409):
            if time.monotonic() >= next_heartbeat:
                say(f"[pin] waiting for an active pickup challenge ({last.code})")
                next_heartbeat = time.monotonic() + 10.0
        elif last.status >= 500:
            if time.monotonic() >= next_heartbeat:
                say(f"[pin] dependency unavailable; retrying ({describe(last)})")
                next_heartbeat = time.monotonic() + 10.0
        time.sleep(0.5)
    status = last.status if last else "-"
    raise StepFailure(
        f"no pickup challenge for trip={ctx.trip_id} after "
        f"{int(cfg.state_timeout_seconds)}s (HTTP {status})"
    )


def verify_pickup_pin(
    api: Api, ctx: BotContext, challenge: dict[str, Any]
) -> None:
    if not ctx.trip_id or not ctx.driver_token:
        raise Blocker("Trip id or Driver token is missing")
    pin = str(challenge.get("pin") or "")
    response = api.post(
        f"/driver/rides/{ctx.trip_id}/pickup/verify",
        token=ctx.driver_token,
        body={
            "challengeId": str(challenge.get("challengeId") or ""),
            "pin": pin,
        },
        headers=ctx.session_headers(),
    )
    if (
        response.status == 200
        and isinstance(response.json, dict)
        and response.json.get("verified") is True
    ):
        say("[pin] verified by Driver")
        return
    if response.status == 400 and response.code == "PICKUP_PIN_INVALID":
        raise StepFailure(f"pickup PIN rejected; {describe(response)}")
    if response.status == 423:
        raise Blocker(f"pickup PIN locked; {describe(response)}")
    raise StepFailure(f"pickup verification failed; {describe(response)}")


def wait_ready_and_start(api: Api, cfg: Config, ctx: BotContext) -> dict[str, Any]:
    if not ctx.trip_id or not ctx.driver_token:
        raise Blocker("Trip id or Driver token is missing")
    deadline = time.monotonic() + cfg.payment_timeout_seconds
    next_heartbeat = time.monotonic() + 10.0
    last_state = "UNKNOWN"
    while time.monotonic() < deadline:
        snapshot = read_trip(
            api, ctx, ctx.trip_id, prefer_rider=bool(ctx.rider_token)
        )
        if snapshot:
            last_state = str(snapshot.get("state") or "UNKNOWN")
            if last_state == "IN_PROGRESS":
                say("[ride] already IN_PROGRESS; skipping start")
                ctx.last_snapshot = snapshot
                return snapshot
            if last_state in TERMINAL_STATES:
                raise StepFailure(f"trip reached {last_state} before start")
            if (
                last_state in ("READY_TO_START", "DRIVER_ARRIVED")
                and snapshot.get("isPaymentAuthorized") is True
            ):
                ctx.last_snapshot = snapshot
                break
        if time.monotonic() >= next_heartbeat:
            say(f"[ride] waiting for payment/start state={last_state}")
            next_heartbeat = time.monotonic() + 10.0
        time.sleep(0.5)
    else:
        raise StepFailure(
            f"payment did not authorize start within "
            f"{int(cfg.payment_timeout_seconds)}s; last={last_state}"
        )

    snapshot = ctx.last_snapshot or {}
    for attempt in range(3):
        body = driver_command_body(snapshot, ctx)
        response = api.post(
            f"/driver/rides/{ctx.trip_id}/start",
            token=ctx.driver_token,
            body=body,
            headers=ctx.session_headers(),
        )
        if response.status == 200 and isinstance(response.json, dict):
            started = response.json
            if str(started.get("state") or "") != "IN_PROGRESS":
                raise StepFailure(
                    f"start returned state={started.get('state')} (expected IN_PROGRESS)"
                )
            say(
                f"[ride] started state={started.get('state')} "
                f"version={started.get('statusVersion')}"
            )
            ctx.last_snapshot = started
            return started
        if response.status == 412 and response.code == "PICKUP_VERIFICATION_REQUIRED":
            raise Blocker(f"start blocked by pickup verification; {describe(response)}")
        if response.status == 409 and attempt < 2:
            fresh = read_trip(
                api, ctx, ctx.trip_id, prefer_rider=bool(ctx.rider_token)
            )
            if fresh:
                snapshot = fresh
            time.sleep(0.5)
            continue
        raise StepFailure(f"start rejected; {describe(response)}")
    raise StepFailure("start could not be confirmed")


# ---------------------------------------------------------------------------
# Route and movement


def haversine_meters(a: tuple[float, float], b: tuple[float, float]) -> float:
    lat1, lon1 = math.radians(a[0]), math.radians(a[1])
    lat2, lon2 = math.radians(b[0]), math.radians(b[1])
    dlat = lat2 - lat1
    dlon = lon2 - lon1
    h = math.sin(dlat / 2) ** 2 + math.cos(lat1) * math.cos(lat2) * math.sin(dlon / 2) ** 2
    return 2 * 6_371_000.0 * math.asin(min(1.0, math.sqrt(h)))


def decode_polyline6(encoded: str) -> list[tuple[float, float]]:
    if not encoded:
        return []
    points: list[tuple[float, float]] = []
    index = 0
    latitude = 0
    longitude = 0

    def read_value(start: int) -> tuple[int, int]:
        result = 0
        shift = 0
        cursor = start
        while True:
            if cursor >= len(encoded):
                raise ValueError("truncated polyline")
            byte = ord(encoded[cursor]) - 63
            cursor += 1
            if byte < 0 or byte > 63:
                raise ValueError("invalid polyline character")
            result |= (byte & 0x1F) << shift
            shift += 5
            if byte < 0x20:
                break
            if shift > 60:
                raise ValueError("polyline delta too large")
        delta = ~(result >> 1) if result & 1 else result >> 1
        return delta, cursor

    while index < len(encoded):
        lat_delta, index = read_value(index)
        lon_delta, index = read_value(index)
        latitude += lat_delta
        longitude += lon_delta
        lat = latitude / 1_000_000.0
        lon = longitude / 1_000_000.0
        if not (-90 <= lat <= 90 and -180 <= lon <= 180):
            raise ValueError("polyline coordinate out of range")
        points.append((lat, lon))
    return points


def dedupe_points(points: Sequence[tuple[float, float]]) -> list[tuple[float, float]]:
    result: list[tuple[float, float]] = []
    for point in points:
        if not result or haversine_meters(result[-1], point) > 0.5:
            result.append(point)
    return result


def resample_points(
    points: Sequence[tuple[float, float]], max_steps: int
) -> list[tuple[float, float]]:
    clean = dedupe_points(points)
    if len(clean) <= max_steps:
        return clean
    distances = [0.0]
    total = 0.0
    for first, second in zip(clean, clean[1:]):
        total += haversine_meters(first, second)
        distances.append(total)
    if total <= 0:
        return [clean[0]]
    result: list[tuple[float, float]] = []
    segment = 0
    for step in range(max_steps):
        target = total * step / (max_steps - 1)
        while segment < len(distances) - 2 and distances[segment + 1] < target:
            segment += 1
        span = distances[segment + 1] - distances[segment]
        ratio = 0.0 if span <= 0 else max(0.0, min(1.0, (target - distances[segment]) / span))
        first, second = clean[segment], clean[segment + 1]
        result.append(
            (
                first[0] + (second[0] - first[0]) * ratio,
                first[1] + (second[1] - first[1]) * ratio,
            )
        )
    result[0] = clean[0]
    result[-1] = clean[-1]
    return result


def fallback_route(
    pickup: tuple[float, float],
    dropoff: tuple[float, float],
    max_steps: int,
) -> list[tuple[float, float]]:
    if haversine_meters(pickup, dropoff) <= 0.5:
        return [pickup]
    return [
        (
            pickup[0] + (dropoff[0] - pickup[0]) * i / (max_steps - 1),
            pickup[1] + (dropoff[1] - pickup[1]) * i / (max_steps - 1),
        )
        for i in range(max_steps)
    ]


def get_route(
    api: Api, cfg: Config, ctx: BotContext, pickup: tuple[float, float],
    dropoff: tuple[float, float]
) -> tuple[list[tuple[float, float]], str]:
    body = {
        "locations": [
            {"lat": pickup[0], "lon": pickup[1]},
            {"lat": dropoff[0], "lon": dropoff[1]},
        ],
        "costing": cfg.route_costing,
        "units": "kilometers",
        "language": "vi-VN",
    }
    try:
        response = api.post("/routing/route", token=ctx.driver_token, body=body)
        if response.status == 200 and isinstance(response.json, dict):
            trip = response.json.get("trip")
            if isinstance(trip, dict):
                legs = trip.get("legs")
                shape = ""
                if isinstance(legs, list) and legs and isinstance(legs[0], dict):
                    shape = str(legs[0].get("shape") or "")
                summary = trip.get("summary") if isinstance(trip.get("summary"), dict) else {}
                points = resample_points(decode_polyline6(shape), cfg.max_steps)
                if len(points) >= 2:
                    length = summary.get("length")
                    duration = summary.get("time")
                    detail = ""
                    if isinstance(length, (int, float)) and isinstance(duration, (int, float)):
                        detail = f" ({length:.2f} km / {int(duration)}s)"
                    say(f"[route] gateway route{detail} points={len(points)}")
                    return points, "route"
        say(
            f"[route] gateway routing unavailable HTTP {response.status} "
            f"code={response.code}; using straight-line fallback"
        )
    except (TransportFailure, ValueError, TypeError) as exc:
        say(f"[route] routing failed ({type(exc).__name__}); using straight-line fallback")
    return fallback_route(pickup, dropoff, cfg.max_steps), "fallback"


def next_capture(ctx: BotContext, extra_seconds: float = 0.0) -> str:
    return ctx.captured_at(extra_seconds)


def post_location(
    api: Api,
    cfg: Config,
    ctx: BotContext,
    lat: float,
    lon: float,
    strict: bool,
    label: str = "",
) -> bool:
    if not ctx.driver_token or not ctx.grant:
        raise Blocker("Driver token or session grant is missing")
    last: Optional[Response] = None
    for attempt in range(3):
        body = {
            "deviceSessionId": ctx.grant.session_id,
            "sequenceNo": ctx.sequence.next(),
            "messageId": str(uuid.uuid4()),
            "lat": lat,
            "lon": lon,
            "capturedAt": next_capture(ctx, 0.5 if last and last.code == "STALE_FIX" else 0.0),
            "accuracyMeters": 12.0,
            "sessionEpoch": ctx.grant.epoch,
        }
        last = api.post(
            "/driver/location", token=ctx.driver_token, body=body,
            headers=ctx.session_headers()
        )
        if last.status == 200:
            code = last.code
            if code == "IGNORED_AS_STALE" and strict:
                say("[driver] location projection reported stale; durable fix accepted")
            return True
        if last.status == 409 and last.code in ("STALE_COMMAND", "STALE_FIX"):
            time.sleep(0.15)
            continue
        if last.status == 503 and attempt < 2:
            time.sleep(0.5)
            continue
        if last.status in (401, 403):
            raise Blocker(f"location rejected (session invalid); {describe(last)}")
        break
    assert last is not None
    if strict:
        raise StepFailure(
            f"location {label} rejected HTTP {last.status}; {describe(last)}"
        )
    say(f"[move] WARNING location rejected HTTP {last.status} {describe(last)}")
    return False


def drive_route(api: Api, cfg: Config, ctx: BotContext, snapshot: dict[str, Any]) -> None:
    pickup_data = snapshot.get("pickup") if isinstance(snapshot.get("pickup"), dict) else {}
    dropoff_data = snapshot.get("dropoff") if isinstance(snapshot.get("dropoff"), dict) else {}
    try:
        pickup = (float(pickup_data["latitude"]), float(pickup_data["longitude"]))
        dropoff = (float(dropoff_data["latitude"]), float(dropoff_data["longitude"]))
    except (KeyError, TypeError, ValueError) as exc:
        raise StepFailure("trip snapshot is missing usable pickup/dropoff coordinates") from exc

    points, source = get_route(api, cfg, ctx, pickup, dropoff)
    if len(points) < 2:
        say("[move] pickup and dropoff are the same point; no movement needed")
        return
    say(
        f"[move] streaming {len(points)} {source} points every "
        f"{cfg.pace_seconds:g}s"
    )
    started = time.monotonic()
    failures = 0
    for index, (lat, lon) in enumerate(points):
        ok = post_location(api, cfg, ctx, lat, lon, strict=False)
        failures = 0 if ok else failures + 1
        percent = 100.0 * index / (len(points) - 1)
        say(
            f"[move] {index + 1}/{len(points)} {percent:5.1f}% "
            f"{lat:.5f},{lon:.5f}"
        )
        if failures >= 3:
            raise StepFailure("three consecutive Driver location updates were rejected")
        if index < len(points) - 1:
            next_at = started + (index + 1) * cfg.pace_seconds
            remaining = next_at - time.monotonic()
            if remaining > 0:
                time.sleep(remaining)
    say(f"[move] arrived at dropoff after {int(time.monotonic() - started)}s")


# ---------------------------------------------------------------------------
# Completion, receipt, offline


def complete_ride(api: Api, cfg: Config, ctx: BotContext) -> dict[str, Any]:
    if not ctx.trip_id or not ctx.driver_token:
        raise Blocker("Trip id or Driver token is missing")
    deadline = time.monotonic() + cfg.state_timeout_seconds
    snapshot: Optional[dict[str, Any]] = None
    while time.monotonic() < deadline:
        snapshot = read_trip(
            api, ctx, ctx.trip_id, prefer_rider=bool(ctx.rider_token)
        )
        if snapshot and str(snapshot.get("state") or "") == "COMPLETED":
            say("[ride] already COMPLETED")
            ctx.completed = True
            return snapshot
        if snapshot and str(snapshot.get("state") or "") == "IN_PROGRESS":
            break
        time.sleep(0.5)
    if not snapshot or str(snapshot.get("state") or "") != "IN_PROGRESS":
        raise StepFailure("trip is not IN_PROGRESS; cannot complete")

    for attempt in range(3):
        body = driver_command_body(snapshot, ctx)
        response = api.post(
            f"/driver/rides/{ctx.trip_id}/complete",
            token=ctx.driver_token,
            body=body,
            headers=ctx.session_headers(),
        )
        if response.status == 200 and isinstance(response.json, dict):
            completed = response.json
            if str(completed.get("state") or "") != "COMPLETED":
                raise StepFailure(
                    f"complete returned state={completed.get('state')}"
                )
            ctx.completed = True
            ctx.last_snapshot = completed
            say(
                f"[ride] completed trip={ctx.trip_id} "
                f"version={completed.get('statusVersion')}"
            )
            return completed
        if response.status == 409 and attempt < 2:
            fresh = read_trip(
                api, ctx, ctx.trip_id, prefer_rider=bool(ctx.rider_token)
            )
            if fresh and str(fresh.get("state") or "") == "COMPLETED":
                ctx.completed = True
                say("[ride] completion confirmed by snapshot")
                return fresh
            if fresh:
                snapshot = fresh
            time.sleep(0.5)
            continue
        raise StepFailure(f"completion rejected; {describe(response)}")
    raise StepFailure("completion could not be confirmed")


def print_receipt(api: Api, cfg: Config, ctx: BotContext) -> None:
    if not ctx.trip_id or not ctx.rider_token:
        say("[receipt] Rider token unavailable; receipt not read")
        return
    deadline = time.monotonic() + min(cfg.state_timeout_seconds, 30.0)
    last: Optional[Response] = None
    while time.monotonic() < deadline:
        last = api.get(f"/rides/{ctx.trip_id}/receipt", token=ctx.rider_token)
        if last.status == 200 and isinstance(last.json, dict):
            receipt = last.json
            fare = receipt.get("fare") if isinstance(receipt.get("fare"), dict) else {}
            payment = (
                receipt.get("payment")
                if isinstance(receipt.get("payment"), dict)
                else {}
            )
            total = fare.get("totalMinor")
            currency = fare.get("currency") or ""
            say(
                f"[receipt] state={receipt.get('state')} totalMinor={total} "
                f"currency={currency} payment={payment.get('status')}"
            )
            return
        if last.status == 409:
            time.sleep(0.5)
            continue
        break
    status = last.status if last else "-"
    code = last.code if last else "NO_CODE"
    say(f"[receipt] WARNING receipt unavailable HTTP {status} code={code}")


def wait_driver_status(
    api: Api, ctx: BotContext, expected: set[str], timeout_seconds: float
) -> Optional[dict[str, Any]]:
    deadline = time.monotonic() + timeout_seconds
    last: Optional[dict[str, Any]] = None
    while time.monotonic() < deadline:
        try:
            state = read_driver_state(api, ctx)
        except Blocker:
            raise
        except StepFailure:
            time.sleep(0.5)
            continue
        last = state
        status = str(state.get("status") or "")
        if status in expected:
            return state
        time.sleep(0.5)
    return last


def restore_offline(api: Api, cfg: Config, ctx: BotContext) -> bool:
    if not ctx.driver_token or not ctx.grant:
        return False
    if ctx.offline_done:
        return True
    deadline = time.monotonic() + cfg.offline_timeout_seconds
    last_status = "UNKNOWN"
    while time.monotonic() < deadline:
        state = read_driver_state(api, ctx)
        last_status = str(state.get("status") or "UNKNOWN")
        ctx.grant.status = last_status
        if last_status == "OFFLINE":
            say("[driver] offline status=OFFLINE")
            ctx.offline_done = True
            return True
        if last_status in ("RESERVED", "ON_TRIP") and not (
            ctx.completed or ctx.trip_terminal
        ):
            say(
                f"[driver] WARNING cannot go offline from {last_status}; "
                "finish or release the active assignment first"
            )
            return False
        if last_status == "AVAILABLE":
            body = {
                "deviceSessionId": ctx.grant.session_id,
                "sequenceNo": ctx.sequence.next(),
                "messageId": str(uuid.uuid4()),
                "sessionEpoch": ctx.grant.epoch,
            }
            response = api.post(
                "/driver/go-offline", token=ctx.driver_token, body=body,
                headers=ctx.session_headers()
            )
            if response.status == 200 and isinstance(response.json, dict):
                if str(response.json.get("status") or "") == "OFFLINE":
                    say("[driver] offline status=OFFLINE")
                    ctx.offline_done = True
                    return True
            if response.status == 409:
                time.sleep(0.5)
                continue
            if response.status in (401, 403):
                say(f"[driver] WARNING offline rejected; {describe(response)}")
                return False
            say(
                f"[driver] WARNING offline not accepted HTTP {response.status}; "
                f"{describe(response)}"
            )
            return False
        time.sleep(0.5)
    say(
        f"[driver] WARNING offline not confirmed; last status={last_status}. "
        "Finish the active assignment and retry go-offline."
    )
    return False


# ---------------------------------------------------------------------------
# Cleanup


def best_effort_cancel(
    api: Api, ctx: BotContext, trip_id: str, snapshot: dict[str, Any]
) -> None:
    if not ctx.rider_token:
        return
    expected = int(snapshot.get("statusVersion") or 0)
    response = api.post(
        f"/rides/{trip_id}/cancel",
        token=ctx.rider_token,
        body={"expectedVersion": expected},
    )
    if response.status == 409 and response.code == "CANCEL_CONFLICT":
        fresh = read_trip(api, ctx, trip_id, prefer_rider=True, required=False)
        if fresh:
            response = api.post(
                f"/rides/{trip_id}/cancel",
                token=ctx.rider_token,
                body={"expectedVersion": int(fresh.get("statusVersion") or 0)},
            )
    if response.status == 200 and isinstance(response.json, dict):
        say(f"[cleanup] trip={trip_id} cancelled as Rider")
    else:
        say(f"[cleanup] WARNING cancel failed HTTP {response.status}; {describe(response)}")


def cleanup_standard(api: Api, cfg: Config, ctx: BotContext) -> None:
    if not ctx.driver_token:
        return
    if ctx.accepted and ctx.trip_id:
        try:
            if not ctx.rider_token:
                try:
                    ensure_rider(api, cfg, ctx)
                except (Blocker, StepFailure, TransportFailure) as exc:
                    say(f"[cleanup] Rider login unavailable: {type(exc).__name__}")
            snapshot = read_trip(
                api, ctx, ctx.trip_id, prefer_rider=bool(ctx.rider_token), required=False
            )
            if snapshot is None:
                say(f"[cleanup] trip={ctx.trip_id} is not readable (terminal or unknown)")
            else:
                state = str(snapshot.get("state") or "UNKNOWN")
                assigned = str(snapshot.get("assignedDriverId") or "")
                driver_id = ctx.grant.driver_id if ctx.grant else ""
                if state in TERMINAL_STATES:
                    say(f"[cleanup] trip={ctx.trip_id} terminal state={state}")
                    ctx.trip_terminal = True
                elif assigned and assigned != driver_id:
                    say("[cleanup] active trip belongs to another Driver; leaving it")
                elif state == "IN_PROGRESS":
                    if ctx.grant:
                        try:
                            complete_ride(api, cfg, ctx)
                            ctx.trip_terminal = True
                            say("[cleanup] active trip completed")
                        except (StepFailure, Blocker, TransportFailure) as exc:
                            say(
                                f"[cleanup] WARNING could not complete active trip: "
                                f"{type(exc).__name__}: {exc}"
                            )
                elif state in CANCELLABLE_STATES:
                    best_effort_cancel(api, ctx, ctx.trip_id, snapshot)
                    ctx.trip_terminal = True
                else:
                    say(f"[cleanup] trip={ctx.trip_id} state={state}; no safe cleanup")
        except (StepFailure, Blocker, TransportFailure) as exc:
            say(f"[cleanup] WARNING {type(exc).__name__}: {exc}")

    try:
        restore_offline(api, cfg, ctx)
    except (Blocker, StepFailure, TransportFailure) as exc:
        say(f"[cleanup] WARNING offline restore failed: {type(exc).__name__}")


def restore_contexts(
    api: Api, cfg: Config, contexts: Sequence[tuple[Optional[BotContext], str]]
) -> None:
    for context, label in contexts:
        if context is None or not context.driver_token:
            continue
        try:
            if not restore_offline(api, cfg, context):
                say(f"[cleanup] WARNING {label} OFFLINE was not confirmed")
        except (Blocker, StepFailure, TransportFailure) as exc:
            say(f"[cleanup] WARNING {label} offline failed: {type(exc).__name__}: {exc}")


def cleanup_rescue(api: Api, cfg: Config, primary: BotContext) -> None:
    replacement = primary.replacement
    if primary.rescue_rejected:
        say("[cleanup] rescue was rejected; not mutating the trip or faking a replacement")
        restore_contexts(
            api, cfg, ((replacement, "replacement"), (primary, "primary"))
        )
        return
    if not primary.rescued:
        cleanup_standard(api, cfg, primary)
        if replacement is not None:
            restore_contexts(api, cfg, ((replacement, "replacement"),))
        return

    trip_id = primary.trip_id or (replacement.trip_id if replacement else None)
    if trip_id and not primary.rider_token:
        try:
            ensure_rider(api, cfg, primary)
        except (Blocker, StepFailure, TransportFailure) as exc:
            say(f"[cleanup] Rider login unavailable: {type(exc).__name__}")

    if trip_id:
        try:
            snapshot = read_trip(
                api,
                primary,
                trip_id,
                prefer_rider=bool(primary.rider_token),
                required=False,
            )
            if snapshot is None:
                say(f"[cleanup] rescued trip={trip_id} is not readable")
            else:
                state = str(snapshot.get("state") or "UNKNOWN")
                assigned = str(snapshot.get("assignedDriverId") or "")
                replacement_id = (
                    replacement.grant.driver_id
                    if replacement is not None and replacement.grant
                    else ""
                )
                primary_id = primary.grant.driver_id if primary.grant else ""
                if state in TERMINAL_STATES:
                    say(f"[cleanup] rescued trip={trip_id} terminal state={state}")
                    primary.trip_terminal = True
                    if replacement is not None:
                        replacement.trip_terminal = True
                elif assigned and assigned == replacement_id and replacement is not None:
                    replacement.trip_id = trip_id
                    replacement.rider_token = primary.rider_token
                    if state == "IN_PROGRESS":
                        try:
                            complete_ride(api, cfg, replacement)
                            replacement.trip_terminal = True
                            primary.trip_terminal = True
                            say("[cleanup] replacement completed the active trip")
                        except (StepFailure, Blocker, TransportFailure) as exc:
                            say(
                                f"[cleanup] WARNING could not complete replacement trip: "
                                f"{type(exc).__name__}: {exc}"
                            )
                    elif state in CANCELLABLE_STATES:
                        best_effort_cancel(api, primary, trip_id, snapshot)
                        primary.trip_terminal = True
                elif assigned and assigned == primary_id:
                    if state == "IN_PROGRESS":
                        try:
                            complete_ride(api, cfg, primary)
                            primary.trip_terminal = True
                            say("[cleanup] primary completed the active trip")
                        except (StepFailure, Blocker, TransportFailure) as exc:
                            say(
                                f"[cleanup] WARNING could not complete primary trip: "
                                f"{type(exc).__name__}: {exc}"
                            )
                    elif state in CANCELLABLE_STATES:
                        best_effort_cancel(api, primary, trip_id, snapshot)
                        primary.trip_terminal = True
                elif state in CANCELLABLE_STATES:
                    best_effort_cancel(api, primary, trip_id, snapshot)
                    primary.trip_terminal = True
                else:
                    say(f"[cleanup] rescued trip={trip_id} state={state}; no safe cleanup")
        except (StepFailure, Blocker, TransportFailure) as exc:
            say(f"[cleanup] WARNING {type(exc).__name__}: {exc}")

    restore_contexts(
        api, cfg, ((replacement, "replacement"), (primary, "primary"))
    )


def cleanup(api: Api, cfg: Config, ctx: BotContext) -> None:
    if ctx.replacement is not None:
        cleanup_rescue(api, cfg, ctx)
        return
    cleanup_standard(api, cfg, ctx)


# ---------------------------------------------------------------------------
# Main flow


def print_runtime_config(cfg: Config, rescue: bool) -> None:
    say(
        f"[config] mode={'rescue' if rescue else 'normal'} base={cfg.base_url} "
        f"pace={cfg.pace_seconds:g}s"
    )
    say(
        f"[config] pickup={cfg.pickup_lat:.5f},{cfg.pickup_lon:.5f} "
        f"maxSteps={cfg.max_steps} offerTimeout={int(cfg.offer_timeout_seconds)}s"
    )
    if rescue:
        say(
            f"[config] primary={cfg.driver_identifier} "
            f"replacement={cfg.replacement_driver_identifier}"
        )


def prepare_primary_online(api: Api, cfg: Config, ctx: BotContext) -> None:
    driver_login = login(
        api, cfg.driver_identifier, cfg.driver_password, "Driver", "driver"
    )
    ctx.driver_token = str(driver_login.get("accessToken") or "")
    ctx.driver_login_token = ctx.driver_token

    state = read_driver_state(api, ctx)
    say(
        f"[driver] state status={state.get('status')} version={state.get('version')} "
        f"epoch={state.get('sessionEpoch')}"
    )
    if str(state.get("status") or "") == "ON_TRIP":
        raise Blocker(
            "Driver is ON_TRIP for trip="
            f"{state.get('currentTripId')}; finish that ride or reset the Driver "
            "before starting the bot"
        )
    recover_driver_session(api, ctx, state)
    ensure_available(api, cfg, ctx)


def prepare_replacement_offline(api: Api, cfg: Config, ctx: BotContext) -> None:
    if not cfg.replacement_driver_identifier or not cfg.replacement_driver_password:
        raise Blocker(
            "rescue mode requires DEMO_REPLACEMENT_DRIVER_IDENTIFIER and "
            "DEMO_REPLACEMENT_DRIVER_PASSWORD"
        )
    pair = login(
        api,
        cfg.replacement_driver_identifier,
        cfg.replacement_driver_password,
        "Driver",
        "replacement",
    )
    ctx.driver_token = str(pair.get("accessToken") or "")
    ctx.driver_login_token = ctx.driver_token
    state = read_driver_state(api, ctx)
    say(
        f"[replacement] state status={state.get('status')} "
        f"version={state.get('version')} epoch={state.get('sessionEpoch')}"
    )
    status = str(state.get("status") or "")
    if status in ("RESERVED", "ON_TRIP"):
        raise Blocker(
            f"replacement Driver is {status}; it must be OFFLINE before rescue mode"
        )
    recover_driver_session(api, ctx, state)
    state = read_driver_state(api, ctx)
    status = str(state.get("status") or "UNKNOWN")
    if status == "AVAILABLE":
        say("[replacement] currently AVAILABLE; restoring OFFLINE before the demo")
        if not restore_offline(api, cfg, ctx):
            raise Blocker("replacement Driver could not be restored OFFLINE")
    elif status != "OFFLINE":
        raise Blocker(f"replacement Driver status={status}; expected OFFLINE")
    ctx.offline_done = False
    if ctx.grant:
        ctx.grant.status = "OFFLINE"
    say("[replacement] OFFLINE and ready (one rescue cycle available)")


def read_primary_rescue_identity(
    api: Api, ctx: BotContext
) -> dict[str, Any]:
    """Read the exact primary assignment; never guess rescue fields."""
    if not ctx.trip_id:
        raise Blocker("Primary has no accepted trip id")
    snapshot = read_trip(api, ctx, ctx.trip_id, prefer_rider=False, required=False)
    if snapshot is None:
        raise Blocker(
            f"cannot read trip={ctx.trip_id} as the primary Driver; rescue fields unavailable"
        )
    driver_id = ctx.grant.driver_id if ctx.grant else ""
    if str(snapshot.get("assignedDriverId") or "") != driver_id:
        raise Blocker(
            "trip snapshot is not assigned to the primary Driver; refusing rescue"
        )
    try:
        version = int(snapshot.get("statusVersion") or 0)
        matching_round = int(snapshot.get("matchingRound") or 0)
    except (TypeError, ValueError) as exc:
        raise Blocker("trip snapshot has no numeric statusVersion/matchingRound") from exc
    reservation = str(snapshot.get("reservationId") or "")
    if version < 1 or not reservation:
        raise Blocker(
            "trip snapshot lacks exact statusVersion/reservationId; refusing rescue"
        )
    ctx.last_snapshot = snapshot
    return {
        "expectedVersion": version,
        "reservationId": reservation,
        "matchingRound": matching_round,
    }


def report_unable_to_pickup(
    api: Api, ctx: BotContext, rescue: dict[str, Any]
) -> dict[str, Any]:
    if not ctx.trip_id or not ctx.driver_token:
        raise Blocker("Primary trip id or Driver token is missing")
    response = api.post(
        f"/rides/{ctx.trip_id}/unable-to-pickup",
        token=ctx.driver_token,
        body=rescue,
        headers=ctx.session_headers(),
    )
    if response.status == 200 and isinstance(response.json, dict):
        snapshot = response.json
        say(
            f"[rescue] applied trip={ctx.trip_id} state={snapshot.get('state')} "
            "rescue=1/1"
        )
        ctx.last_snapshot = snapshot
        return snapshot
    if response.status == 409:
        ctx.rescue_rejected = True
        raise Blocker(
            f"rescue rejected code={response.code}; {describe(response)}. "
            "No replacement was started and the trip was not faked."
        )
    if response.status == 503:
        fresh = read_trip(api, ctx, ctx.trip_id, prefer_rider=False, required=False)
        if fresh and str(fresh.get("state") or "") == "RECOVERING":
            say(
                f"[rescue] lost-response reconciled trip={ctx.trip_id} "
                "state=RECOVERING rescue=1/1"
            )
            ctx.last_snapshot = fresh
            return fresh
        ctx.rescue_rejected = True
        raise Blocker(
            f"rescue outcome unknown HTTP {response.status}; {describe(response)}. "
            "Refetch the trip; no replacement was started."
        )
    ctx.rescue_rejected = True
    raise StepFailure(
        f"unable-to-pickup failed HTTP {response.status}; {describe(response)}"
    )


def run(api: Api, cfg: Config, ctx: BotContext) -> None:
    prepare_primary_online(api, cfg, ctx)
    offer = poll_offer(api, cfg, ctx)
    accept_offer(api, ctx, offer)
    arrive(api, cfg, ctx)

    ensure_rider(api, cfg, ctx)
    challenge = read_pickup_pin(api, cfg, ctx)
    verify_pickup_pin(api, ctx, challenge)
    started = wait_ready_and_start(api, cfg, ctx)
    drive_route(api, cfg, ctx, started)
    complete_ride(api, cfg, ctx)
    print_receipt(api, cfg, ctx)
    try:
        if not restore_offline(api, cfg, ctx):
            say("[driver] WARNING ride completed but OFFLINE was not confirmed")
    except (Blocker, StepFailure, TransportFailure) as exc:
        say(f"[driver] WARNING offline restore failed: {type(exc).__name__}: {exc}")
    say("RESULT: PASS")


def run_rescue(api: Api, cfg: Config, primary: BotContext) -> None:
    replacement = BotContext(label="replacement")
    primary.replacement = replacement
    say("[rescue] mode enabled; replacement stays OFFLINE until the primary reports")

    prepare_replacement_offline(api, cfg, replacement)
    prepare_primary_online(api, cfg, primary)

    offer = poll_offer(api, cfg, primary)
    accept_offer(api, primary, offer)
    arrive(api, cfg, primary)

    rescue = read_primary_rescue_identity(api, primary)
    say(
        f"[rescue] exact identity trip={primary.trip_id} "
        f"statusVersion={rescue['expectedVersion']} "
        f"reservation={rescue['reservationId']} round={rescue['matchingRound']}"
    )
    try:
        report_unable_to_pickup(api, primary, rescue)
    except Blocker as exc:
        primary.rescue_rejected = True
        raise Blocker(str(exc))
    primary.rescued = True
    replacement.trip_id = primary.trip_id
    replacement.rider_token = primary.rider_token

    say("[rescue] replacement going ONLINE at the same pickup")
    ensure_available(api, cfg, replacement)

    replacement_offer = poll_offer(api, cfg, replacement)
    accept_offer(api, replacement, replacement_offer)
    arrive(api, cfg, replacement)

    ensure_rider(api, cfg, primary)
    replacement.rider_token = primary.rider_token
    challenge = read_pickup_pin(api, cfg, primary)
    verify_pickup_pin(api, replacement, challenge)
    started = wait_ready_and_start(api, cfg, replacement)
    drive_route(api, cfg, replacement, started)
    complete_ride(api, cfg, replacement)
    primary.completed = True
    replacement.completed = True
    print_receipt(api, cfg, primary)

    restore_contexts(
        api,
        cfg,
        ((replacement, "replacement"), (primary, "primary")),
    )
    say("RESULT: PASS")


def dry_run(cfg: Config, rescue: bool) -> None:
    replacement = (
        f" replacement={cfg.replacement_driver_identifier}" if rescue else ""
    )
    say(
        "[dry-run] OK mode="
        f"{'rescue' if rescue else 'normal'} base={cfg.base_url} "
        f"driver={cfg.driver_identifier} "
        f"rider={cfg.rider_identifier}{replacement} "
        f"pickup={cfg.pickup_lat:.5f},{cfg.pickup_lon:.5f} "
        f"pace={cfg.pace_seconds:g}s maxSteps={cfg.max_steps} "
        f"offerTimeout={int(cfg.offer_timeout_seconds)}s"
    )
    say("[dry-run] environment valid; no network calls were made")


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Reactive remote Driver bot for a Rider-created TỚI demo trip."
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="validate environment and syntax only; make no network calls",
    )
    parser.add_argument(
        "--rescue",
        action="store_true",
        help="primary Driver reports unable-to-pickup and a replacement Driver completes",
    )
    args = parser.parse_args()

    try:
        cfg = load_config(rescue=args.rescue)
    except ConfigFailure as exc:
        say(f"[config] FAIL {exc}")
        return 1

    if args.dry_run:
        dry_run(cfg, args.rescue)
        return 0

    api = Api(cfg.base_url, cfg.http_timeout_seconds)
    ctx = BotContext(label="primary")
    print_runtime_config(cfg, args.rescue)
    exit_code = 0
    try:
        if args.rescue:
            run_rescue(api, cfg, ctx)
        else:
            run(api, cfg, ctx)
    except KeyboardInterrupt:
        say("[bot] interrupted")
        exit_code = 130
    except NoOffer as exc:
        say(f"[offer] {exc}")
        exit_code = 3
    except Blocker as exc:
        say(f"[blocked] {exc}")
        exit_code = 2
    except (StepFailure, TransportFailure) as exc:
        say(f"[error] {exc}")
        exit_code = 1
    except Exception as exc:  # noqa: BLE001 - never dump request bodies or stack data
        say(f"[error] unexpected {type(exc).__name__}: {exc}")
        exit_code = 1

    if exit_code != 0:
        try:
            cleanup(api, cfg, ctx)
        except Exception as exc:  # noqa: BLE001 - cleanup must not hide the cause
            say(f"[cleanup] WARNING unexpected {type(exc).__name__}")
        say(f"RESULT: FAIL (exit {exit_code})")
    return exit_code


if __name__ == "__main__":
    sys.exit(main())
