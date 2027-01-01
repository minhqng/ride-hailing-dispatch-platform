#!/usr/bin/env python3
"""Live, readable flow log for the TỚI demo (`scripts/demo/toi-demo.sh monitor`).

Polls the integration stack's PostgreSQL databases once a second and prints the
business flow as it happens: rides and their states, matching rounds and
offers, Driver status and location, pickup PIN checks, chat, payments, ratings
and the outbox messages each service publishes to RabbitMQ. Backend warnings
and errors from the service containers are interleaved.

Read-only: it runs SELECT statements through `docker exec psql` and follows
`docker logs`; it never writes. Python 3.9+ standard library only.
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import threading
import time
from datetime import datetime

FS, RS = "\x1f", "\x1e"
TERMINAL = ("COMPLETED", "CANCELLED", "MATCH_FAILED")
COLOR = sys.stdout.isatty()


def paint(code: str, text: str) -> str:
    return f"\x1b[{code}m{text}\x1b[0m" if COLOR else text


TAGS = {
    "TRIP": "1;36",
    "MATCH": "1;35",
    "DRIVER": "1;33",
    "PIN": "1;32",
    "CHAT": "1;34",
    "PAY": "1;32",
    "RATE": "1;33",
    "MQ": "2",
    "LOG": "1;31",
}
LOCK = threading.Lock()


def emit(tag: str, text: str, dim: bool = False) -> None:
    stamp = paint("2", datetime.now().strftime("%H:%M:%S"))
    label = paint(TAGS.get(tag, "1"), f"{tag:<6}")
    with LOCK:
        print(f"{stamp} {label} {paint('2', text) if dim else text}", flush=True)


def money(minor: str | None) -> str:
    if minor in (None, ""):
        return "?"
    return f"{int(float(minor)):,} VND"


def short(trip_id: str) -> str:
    return "#" + trip_id[:6]


def tier_name(tier: str) -> str:
    return {"MOTORBIKE": "a motorbike", "CAR": "a car", "LARGE_CAR": "a large car"}.get(tier, tier)


STATE_TEXT = {
    "MATCHING": "looking for a driver",
    "DRIVER_RESERVED": "driver reserved, offer sent (countdown on the driver's device)",
    "DRIVER_ACCEPTED": "driver accepted, on the way to the pickup point",
    "DRIVER_ARRIVED": "driver is at the pickup point, waiting for the rider's PIN",
    "READY_TO_START": "Payment authorized the fare, the trip can start once the rider is picked up",
    "IN_PROGRESS": "on the way to the drop-off point",
    "RECOVERING": "Ride Rescue: old PIN revoked, looking for a replacement driver",
    "COMPLETED": "trip completed",
    "CANCELLED": "cancelled",
    "MATCH_FAILED": "no driver found",
}

PAYMENT_TEXT = {"Authorize": "authorizes", "Capture": "captures", "Void": "voids the authorization of"}

DRIVER_TEXT = {
    "OFFLINE": "offline",
    "AVAILABLE": "online, ready for trips",
    "RESERVED": "reserved for an offer",
    "ON_TRIP": "on a trip",
}

SQL = r"""
\c {trip_db}
\echo @@trips
SELECT trip_id, rider_id, state, matching_round, coalesce(assigned_driver_id, ''),
       is_payment_authorized, service_tier, payment_method, coalesce(fare_amount_minor::text, ''),
       coalesce(promo_code, ''), coalesce(fare_promo_discount_minor::text, ''),
       coalesce(fare_distance_meters::text, ''), coalesce(fare_duration_seconds::text, ''),
       coalesce(stops::text, ''), cash_collected_at IS NOT NULL, online_paid_at IS NOT NULL,
       rescue_count, coalesce(cancellation_reason, ''), coalesce(fare_commission_minor::text, ''),
       coalesce(fare_tax_minor::text, ''), coalesce(fare_driver_net_minor::text, ''),
       coalesce(membership_tier, ''), coalesce(fare_membership_discount_minor::text, '')
  FROM trips WHERE created_at > now() - interval '12 hours' ORDER BY created_at;
\echo @@challenges
SELECT challenge_id, trip_id, state, failed_attempts FROM trip_pickup_challenges
 WHERE created_at > now() - interval '12 hours';
\echo @@chat
SELECT id, trip_id, sender_role, body FROM trip_chat_messages
 WHERE created_at > to_timestamp({since}) ORDER BY created_at;
\echo @@ratings
SELECT "TripId", "Stars", "TipMinor" FROM trip_ratings WHERE "CreatedAt" > to_timestamp({since});
\echo @@sandbox
SELECT session_id, trip_id, status, amount_minor FROM sandbox_payment_sessions
 WHERE created_at > now() - interval '12 hours';
\echo @@scheduled
SELECT id, status, to_char(scheduled_at AT TIME ZONE 'Asia/Ho_Chi_Minh', 'HH24:MI'), coalesce(trip_id::text, '')
  FROM scheduled_rides WHERE created_at > now() - interval '12 hours';
\echo @@trip_outbox
SELECT "MessageId", "MessageType", "AggregateId" FROM trip_outbox
 WHERE "OccurredAt" > to_timestamp({since}) ORDER BY "OccurredAt";
\c {driver_db}
\echo @@drivers
SELECT driver_id, status, coalesce(location_lat::text, ''), coalesce(location_lon::text, ''),
       coalesce(extract(epoch FROM location_captured_at)::bigint::text, ''),
       coalesce(display_name, ''), coalesce(vehicle_plate, '')
  FROM drivers;
\echo @@driver_outbox
SELECT "MessageId", "MessageType", coalesce("TripId"::text, '') FROM driver_outbox
 WHERE "OccurredAt" > to_timestamp({since}) ORDER BY "OccurredAt";
\c {matching_db}
\echo @@rounds
SELECT trip_id, matching_round, status, coalesce(radius_meters::text, ''), coalesce(current_stage::text, ''),
       coalesce(selected_driver_id, '')
  FROM matching_rounds WHERE created_at > now() - interval '12 hours';
\echo @@stages
SELECT "TripId", "MatchingRound", "StageNo", "Status", "CandidateCount", coalesce("PolicyJson"::text, '')
  FROM matching_stages WHERE "EvaluatedAt" > now() - interval '12 hours' OR "EvaluatedAt" IS NULL;
\echo @@attempts
SELECT trip_id, matching_round, ordinal, driver_id, status FROM matching_attempts
 WHERE created_at > now() - interval '12 hours';
\echo @@matching_outbox
SELECT "MessageId", "MessageType", "TripId" FROM matching_outbox
 WHERE "CreatedAt" > to_timestamp({since}) ORDER BY "CreatedAt";
\c {payment_db}
\echo @@payments
SELECT id, trip_id, operation_type, amount_minor, state FROM payment_operations
 WHERE created_at > now() - interval '12 hours';
\echo @@payment_outbox
SELECT message_id, message_type, '' FROM payment_events WHERE created_at > to_timestamp({since});
"""


class Snapshot:
    """Rows per section of one polling script, split on the @@name markers."""

    MARK = re.compile(r"@@(\w+)\n")

    def __init__(self, raw: str) -> None:
        parts = self.MARK.split(raw)
        self.sections: dict[str, list[list[str]]] = {}
        for name, body in zip(parts[1::2], parts[2::2]):
            records = (record.strip("\n") for record in body.split(RS))
            self.sections[name] = [record.split(FS) for record in records if record]

    def rows(self, name: str) -> list[list[str]]:
        return self.sections.get(name, [])


class Monitor:
    def __init__(self, args: argparse.Namespace) -> None:
        self.args = args
        self.since = int(time.time())
        self.trips: dict[str, list[str]] = {}
        self.challenges: dict[str, list[str]] = {}
        self.sandbox: dict[str, list[str]] = {}
        self.scheduled: dict[str, list[str]] = {}
        self.drivers: dict[str, list[str]] = {}
        self.rounds: dict[tuple, list[str]] = {}
        self.stages: dict[tuple, list[str]] = {}
        self.attempts: dict[tuple, list[str]] = {}
        self.payments: dict[str, list[str]] = {}
        self.seen: set[str] = set()
        self.last_location: dict[str, tuple[float, float, float]] = {}
        self.stale: set[str] = set()
        self.container = ""
        self.tails: dict[str, threading.Thread] = {}

    # -- data -------------------------------------------------------------

    def postgres(self) -> str:
        out = subprocess.run(
            ["docker", "ps", "-q", "--filter", f"label=com.docker.compose.project={self.args.project}",
             "--filter", "label=com.docker.compose.service=postgres"],
            capture_output=True, text=True).stdout.split()
        return out[0] if out else ""

    def poll(self) -> Snapshot | None:
        if not self.container:
            self.container = self.postgres()
            if not self.container:
                return None
        script = SQL.format(trip_db=self.args.trip_db, driver_db=self.args.driver_db,
                            matching_db=self.args.matching_db, payment_db=self.args.payment_db,
                            since=self.since - 2)
        try:
            result = subprocess.run(
                ["docker", "exec", "-i", self.container, "psql", "-U", "postgres", "-d", self.args.trip_db,
                 "-qAt", "-F", FS, "-R", RS, "-v", "ON_ERROR_STOP=0"],
                input=script, capture_output=True, text=True, timeout=15)
        except subprocess.TimeoutExpired:
            return None
        if result.returncode != 0 and not result.stdout:
            self.container = ""
            return None
        return Snapshot(result.stdout)

    # -- events -----------------------------------------------------------

    def baseline(self, snap: Snapshot) -> None:
        self.diff(snap, quiet=True)
        active = [t for t in self.trips.values() if t[2] not in TERMINAL]
        demo = self.drivers.get(self.args.driver)
        emit("TRIP", f"Watching trips from the last 12 hours: {len(self.trips)} in total, {len(active)} active.")
        if demo:
            emit("DRIVER", f"{demo[5] or self.args.driver} ({demo[6] or 'no plate'}): "
                           f"{DRIVER_TEXT.get(demo[1], demo[1])}.")

    def diff(self, snap: Snapshot, quiet: bool = False) -> None:
        say = (lambda *a, **k: None) if quiet else emit

        for row in snap.rows("drivers"):
            self.driver_event(row, say, quiet)

        for row in snap.rows("trips"):
            self.trip_event(row, say)

        for row in snap.rows("rounds"):
            key = (row[0], row[1])
            old = self.rounds.get(key)
            if old is None:
                radius = f"{float(row[3]) / 1000:g} km" if row[3] else "?"
                say("MATCH", f"{short(row[0])} opened matching round {int(row[1]) + 1} (maximum radius {radius}).")
            elif old[2] != row[2]:
                chosen = f", selected {row[5]}" if row[5] else ""
                say("MATCH", f"{short(row[0])} round {int(row[1]) + 1}: {old[2]} → {row[2]}{chosen}.")
            self.rounds[key] = row

        for row in snap.rows("stages"):
            key = (row[0], row[1], row[2])
            old = self.stages.get(key)
            if old is None:
                radius = ""
                try:
                    policy = json.loads(row[5]) if row[5] else {}
                    meters = policy.get("radiusMeters") or policy.get("RadiusMeters")
                    radius = f" within {float(meters) / 1000:g} km" if meters else ""
                except (ValueError, AttributeError):
                    pass
                say("MATCH", f"{short(row[0])} round {int(row[1]) + 1} · stage {int(row[2]) + 1}{radius}: "
                             f"eligible drivers: {row[4]}.")
            self.stages[key] = row

        for row in snap.rows("attempts"):
            key = (row[0], row[1], row[2])
            old = self.attempts.get(key)
            if old is None:
                say("MATCH", f"{short(row[0])} offer sent to {row[3]} ({row[4]}).")
            elif old[4] != row[4]:
                say("MATCH", f"{short(row[0])} offer to {row[3]}: {old[4]} → {row[4]}.")
            self.attempts[key] = row

        for row in snap.rows("challenges"):
            old = self.challenges.get(row[0])
            if old is None:
                say("PIN", f"{short(row[1])} new pickup PIN issued (only the rider sees it; valid for this assignment).")
            elif old[2] != row[2] or old[3] != row[3]:
                if row[2] == "VERIFIED":
                    say("PIN", f"{short(row[1])} driver entered the right PIN → rider confirmed.")
                elif row[3] != old[3]:
                    say("PIN", f"{short(row[1])} wrong PIN, attempt {row[3]} (locks after 5).")
                elif row[2] == "REVOKED":
                    say("PIN", f"{short(row[1])} PIN no longer valid (trip ended or driver changed).", dim=True)
                else:
                    say("PIN", f"{short(row[1])} PIN: {old[2]} → {row[2]}.")
            self.challenges[row[0]] = row

        for row in snap.rows("sandbox"):
            old = self.sandbox.get(row[0])
            if old is None:
                say("PAY", f"{short(row[1])} rider opened the online sandbox checkout ({money(row[3])}).")
            elif old[2] != row[2] and row[2] != "PAID":
                say("PAY", f"{short(row[1])} sandbox payment session: {old[2]} → {row[2]}.")
            self.sandbox[row[0]] = row

        for row in snap.rows("scheduled"):
            old = self.scheduled.get(row[0])
            if old is None:
                say("TRIP", f"Rider scheduled a trip for {row[2]}; the server worker will dispatch it.")
            elif old[1] != row[1]:
                linked = f" → trip {short(row[3])}" if row[3] else ""
                say("TRIP", f"Trip scheduled for {row[2]}: {old[1]} → {row[1]}{linked}.")
            self.scheduled[row[0]] = row

        for row in snap.rows("payments"):
            old = self.payments.get(row[0])
            if old is None or old[4] != row[4]:
                verb = PAYMENT_TEXT.get(row[2], row[2])
                say("PAY", f"{short(row[1])} Payment service {verb} {money(row[3])}: {row[4]}.")
            self.payments[row[0]] = row

        for row in snap.rows("chat"):
            if row[0] in self.seen:
                continue
            self.seen.add(row[0])
            who = "Rider" if row[2].lower().startswith("rider") else "Driver"
            body = row[3].replace("\n", " ")
            say("CHAT", f"{short(row[1])} {who}: “{body[:80]}”")

        for row in snap.rows("ratings"):
            key = "rating:" + row[0]
            if key in self.seen:
                continue
            self.seen.add(key)
            tip = f", tip {money(row[2])}" if row[2] not in ("", "0") else ""
            say("RATE", f"{short(row[0])} rider rated {'★' * int(row[1] or 0)} ({row[1]}/5){tip}.")

        for section, service in (("trip_outbox", "trip"), ("driver_outbox", "driver"),
                                 ("matching_outbox", "matching"), ("payment_outbox", "payment")):
            for row in snap.rows(section):
                if row[0] in self.seen:
                    continue
                self.seen.add(row[0])
                trip = f" {short(row[2])}" if len(row) > 2 and row[2] else ""
                say("MQ", f"outbox {service} → RabbitMQ: {row[1]}{trip}", dim=True)

    def driver_event(self, row: list[str], say, quiet: bool) -> None:
        driver_id, status = row[0], row[1]
        old = self.drivers.get(driver_id)
        name = row[5] or driver_id
        if old is not None and old[1] != status:
            say("DRIVER", f"{name}: {DRIVER_TEXT.get(old[1], old[1])} → {DRIVER_TEXT.get(status, status)}.")
        captured = float(row[4]) if row[2] and row[4] else None
        if captured is not None:
            lat, lon = float(row[2]), float(row[3])
            last = self.last_location.get(driver_id)
            # The reference point moves only once a move is reported, so a slow
            # drive in small steps still adds up to a reported move.
            moved = last is not None and abs(lat - last[0]) + abs(lon - last[1]) > 0.0003
            if moved:
                say("DRIVER", f"{name} moved to {lat:.5f}, {lon:.5f}.", dim=True)
            if last is None or moved:
                self.last_location[driver_id] = (lat, lon, captured)
        # Matching ignores a missing location or one older than 60 s, so an
        # AVAILABLE driver in that state silently receives no offers.
        stale = status == "AVAILABLE" and (captured is None or time.time() - captured > 60)
        if stale and driver_id not in self.stale and not quiet:
            age = "has no location" if captured is None else f"the location is {int(time.time() - captured)}s old"
            say("DRIVER", paint("1;31", f"{name} is online but {age}; Matching skips this driver until "
                                        "the app sends a new location (open the driver app and go online)."))
            self.stale.add(driver_id)
        elif not stale and driver_id in self.stale:
            say("DRIVER", f"{name} sent a new location and can receive trips.")
            self.stale.discard(driver_id)
        self.drivers[driver_id] = row

    def trip_event(self, row: list[str], say) -> None:
        trip_id, state = row[0], row[2]
        old = self.trips.get(trip_id)
        if old is None:
            extras = []
            if row[9]:
                extras.append(f"promo {row[9]} −{money(row[10])}")
            if row[22] and row[22] not in ("", "0"):
                extras.append(f"{row[21]} tier −{money(row[22])}")
            try:
                stops = len(json.loads(row[13])) if row[13] else 0
            except ValueError:
                stops = 0
            if stops:
                extras.append(f"{stops} stop" if stops == 1 else f"{stops} stops")
            route = ""
            if row[11]:
                route = f", {float(row[11]) / 1000:.1f} km"
            pay = "cash" if row[7] == "CASH" else "online"
            more = f" ({'; '.join(extras)})" if extras else ""
            say("TRIP", paint("1", f"{short(trip_id)} rider {row[1]} booked {tier_name(row[6])}, {pay}, "
                                   f"locked fare {money(row[8])}{route}{more}."))
            if state != "MATCHING":
                say("TRIP", f"{short(trip_id)} {STATE_TEXT.get(state, state)}.")
        else:
            if old[2] != state:
                detail = STATE_TEXT.get(state, state)
                if state in ("DRIVER_RESERVED", "DRIVER_ACCEPTED") and row[4]:
                    detail += f" [{row[4]}]"
                if state == "CANCELLED" and row[17]:
                    detail += f" (reason: {row[17]})"
                say("TRIP", paint("1", f"{short(trip_id)} {old[2]} → {state}: {detail}."))
                if state == "COMPLETED":
                    say("PAY", f"{short(trip_id)} fare {money(row[8])} = driver net {money(row[20])}"
                               f" + commission {money(row[18])} + tax {money(row[19])}.")
            if old[14] != row[14] and row[14] == "t":
                say("PAY", f"{short(trip_id)} driver confirmed collecting {money(row[8])} in cash.")
            if old[15] != row[15] and row[15] == "t":
                say("PAY", f"{short(trip_id)} rider paid {money(row[8])} online (sandbox).")
            if old[16] != row[16]:
                say("TRIP", f"{short(trip_id)} Ride Rescue #{row[16]}: same trip ID and locked fare.")
        self.trips[trip_id] = row

    # -- logs -------------------------------------------------------------

    def follow_logs(self) -> None:
        ids = subprocess.run(
            ["docker", "ps", "--filter", f"label=com.docker.compose.project={self.args.project}",
             "--format", '{{.ID}} {{.Label "com.docker.compose.service"}}'],
            capture_output=True, text=True).stdout.split("\n")
        for line in ids:
            if not line.strip():
                continue
            cid, service = line.split(" ", 1)
            if service in ("postgres", "redis", "rabbitmq"):
                continue
            # `docker logs -f` ends when its container stops; re-attach only
            # containers without a live tail, so restarts are picked up again.
            if cid in self.tails and self.tails[cid].is_alive():
                continue
            self.tails[cid] = threading.Thread(target=self.tail, args=(cid, service), daemon=True)
            self.tails[cid].start()

    NOISE = re.compile(r"DataProtection|Hosting\.Diagnostics|Migrations|HttpsRedirection")

    def tail(self, cid: str, service: str) -> None:
        proc = subprocess.Popen(["docker", "logs", "-f", "--since", "1s", cid], stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, errors="replace")
        pending = None
        for line in proc.stdout:  # type: ignore[union-attr]
            match = re.match(r"^(fail|crit|warn): (\S+)", line)
            if match:
                pending = None if self.NOISE.search(match.group(2)) else match.group(1)
                continue
            if pending and line.startswith("      "):
                level = {"warn": "warning", "fail": "error", "crit": "critical"}[pending]
                emit("LOG", f"{service} {level}: {line.strip()[:160]}", dim=pending == "warn")
            pending = None

    # -- loop -------------------------------------------------------------

    def run(self) -> None:
        emit("TRIP", "Following the live business flow (Ctrl+C to leave; the demo keeps running).")
        snap = None
        while snap is None:
            snap = self.poll()
            if snap is None:
                emit("LOG", "Cannot reach the demo stack's PostgreSQL yet; retrying in 3 seconds.", dim=True)
                time.sleep(3)
        self.baseline(snap)
        self.follow_logs()
        failures = 0
        ticks = 0
        while True:
            time.sleep(1)
            ticks += 1
            snap = self.poll()
            if snap is None:
                failures += 1
                if failures == 3:
                    emit("LOG", "Lost the PostgreSQL connection; is the backend running? (toi-demo.sh status)")
                continue
            if failures >= 3:
                emit("LOG", "Reconnected to PostgreSQL.", dim=True)
            if failures >= 3 or ticks % 30 == 0:
                self.follow_logs()
            failures = 0
            self.diff(snap)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--project", default="ride-hailing-mobile-integration")
    parser.add_argument("--driver", default="driver-demo@toi.local")
    parser.add_argument("--trip-db", default="trip_db")
    parser.add_argument("--driver-db", default="driver_db")
    parser.add_argument("--matching-db", default="matching_db")
    parser.add_argument("--payment-db", default="payment_db")
    args = parser.parse_args()
    try:
        Monitor(args).run()
    except KeyboardInterrupt:
        print()
        return 0
    return 0


if __name__ == "__main__":
    sys.exit(main())
