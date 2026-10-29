# Local integration runtime (W10 chain + ordinary matching)

`compose.integration.yaml` is an opt-in overlay over the normal local
`compose.yaml`. It activates the existing W10 chain once:

- Trip messaging worker + transactional Outbox relay;
- Trip cancellation cleanup executor using the guarded Driver HTTP authority;
- Trip Driver-operation recovery;
- Driver fact relay (`DriverFactRelay:Enabled=true`);
- the existing Payment message worker and result Outbox (already enabled in
  the base file);
- ordinary Matching intake/execution, Trip candidate-start permission,
  guarded Driver reservation and the Matching terminal-outbox relay;
- authenticated service identities and Gateway routing.

It is **not** a production deployment and it is **not** E2E evidence.

## Security boundary

- No production defaults change; the overlay must be requested explicitly.
- Published ports remain loopback-only (base file).
- Identity still does not issue tokens. The isolated profile uses
  `scripts/local-integration/mint-token.py`, a host-side, short-lived HS256
  minter. It reads `INTEGRATION_AUTH_SIGNING_KEY` from the untracked `.env`,
  never prints the key, rejects known example/placeholder values, and caps
  token lifetime at 60 minutes.
- The signing key is never committed and is not a production key. Do not reuse
  the profile values outside this local environment.
- Trip/Driver/Gateway run in `Development` because the local broker and
  authority transport are plaintext. Payment also stays `Development` so its
  auto schema initializer and plaintext broker connection work. The
  Development-only Payment `/dev/*` routes therefore exist in this local
  profile; they are loopback-only and are never the production-path proof.
  `TripPaymentVoidE2ETests` proves the broker path with a **Production** Payment
  HTTP host where `/dev/*` is absent.
- Do not enable `IsolatedOutboxRelay:Enabled=true` alongside `DriverFactRelay`.
  The profile explicitly keeps it false.
- No unauthenticated internal command is exposed. Service calls use real JWT
  validation (`Authentication__*`, `ServiceIdentity__*`).

## Project identity and teardown safety

The overlay sets `name: ride-hailing-mobile-integration`. Compose precedence is
`-p` > `COMPOSE_PROJECT_NAME` > top-level `name` > directory name, so a
top-level name alone cannot protect an inherited environment override.

- Every command below passes `-p ride-hailing-mobile-integration` explicitly.
- `verify-runtime.sh` and `teardown.sh` force that exact project name and fail
  closed when `COMPOSE_PROJECT_NAME` names any other project, including the
  normal `ride-hailing-mobile`.
- Never export `COMPOSE_PROJECT_NAME` for this profile. Scripts reject it
  rather than silently switching projects.
- `teardown.sh` inspects Compose project labels, refuses unexpected service
  containers or volume names, and preserves the normal project's containers
  and volumes. It removes integration volumes only with the explicit
  `--volumes` flag.
- The overlay reuses the normal loopback host ports. If the normal stack is
  running, `up` fails closed on port binding; stop it first or override the
  `*_PORT` values. Do not reuse the normal project identity as a workaround.

## Prerequisites

1. A local `.env` copied from `.env.example`, with local-only PostgreSQL and
   RabbitMQ values.
2. Integration auth values in `.env`:

```text
INTEGRATION_AUTH_ISSUER=ride-hailing-local
INTEGRATION_AUTH_AUDIENCE=ride-hailing-mobile
INTEGRATION_AUTH_SIGNING_KEY=<generated ephemeral key, local only>
INTEGRATION_TRIP_SERVICE_SUBJECT=trip-service
INTEGRATION_DRIVER_SERVICE_SUBJECT=driver-service
INTEGRATION_MATCHING_SERVICE_SUBJECT=matching-service
```

Generate the key by replacing the empty value in `.env` (keep exactly one
assignment); the command writes it without printing it:

```bash
sed -i "s|^INTEGRATION_AUTH_SIGNING_KEY=.*|INTEGRATION_AUTH_SIGNING_KEY=$(python3 -c 'import secrets; print(secrets.token_urlsafe(48))')|" .env
```

`mint-token.py` rejects the example placeholder even though it is long enough,
and rejects keys shorter than 32 bytes. Do not reuse a key from documentation,
another environment or a committed file.

3. Mint three short-lived service tokens (15 minutes by default):

```bash
set -a; . ./.env; set +a
export INTEGRATION_TRIP_SERVICE_TOKEN="$(python3 scripts/local-integration/mint-token.py \
  --role TripService --subject "${INTEGRATION_TRIP_SERVICE_SUBJECT:-trip-service}")"
export INTEGRATION_DRIVER_SERVICE_TOKEN="$(python3 scripts/local-integration/mint-token.py \
  --role DriverService --subject "${INTEGRATION_DRIVER_SERVICE_SUBJECT:-driver-service}")"
export INTEGRATION_MATCHING_SERVICE_TOKEN="$(python3 scripts/local-integration/mint-token.py \
  --role MatchingService --subject "${INTEGRATION_MATCHING_SERVICE_SUBJECT:-matching-service}")"
```

For a Rider or Driver smoke call, mint a user token separately:

```bash
python3 scripts/local-integration/mint-token.py --role Rider --subject rider-1
python3 scripts/local-integration/mint-token.py --role Driver --subject driver-1 \
  --driver-session-epoch 1 --driver-session-id local-session-1
```

Tokens are credentials: keep them in the process environment or the untracked
`.env`, never in a committed file or log. Matching reads its authority token at
startup; after re-minting, restart `matching` so both outbound clients use the
fresh token.

## Start, verify, stop

```bash
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml config
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml \
  up -d --build postgres redis rabbitmq trip payment driver matching gateway
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml ps
docker compose -p ride-hailing-mobile-integration \
  -f compose.yaml -f compose.integration.yaml logs --tail=200 trip driver payment gateway
INTEGRATION_STRICT_ACCEPTANCE=1 bash scripts/local-integration/verify-runtime.sh
```

Startup order:

```text
postgres/redis/rabbitmq healthy
→ Trip: EF migrations, v1 topology declaration, 3 broker subscriptions
→ Driver: explicit EF migration (DatabaseMigrate:OnStartup),
          fact relay connects, readiness includes the relay
→ Matching: explicit EF migration, ordinary intake + round executor,
            terminal-outbox relay and authenticated Trip/Driver transports;
            readiness requires both broker subscriptions
→ Payment: Development schema initializer + worker
→ Gateway: requires Trip and Driver readiness
```

Bounded, label-verified shutdown:

```bash
bash scripts/local-integration/teardown.sh
# --volumes destroys only ride-hailing-mobile-integration volumes; it never
# runs a global prune, wildcard deletion or normal-project teardown.
bash scripts/local-integration/teardown.sh --volumes
```

Do not run `docker compose ... down -v` directly unless you have first checked
`docker ps -a`/`docker volume ls` project labels yourself.

## Ordinary matching transport

`matching` is default-deny. The overlay enables it only with the Matching
database, broker credentials, a MatchingService token and the Trip/Driver
authority URLs; a missing dependency fails startup. Trip
(`MatchingAdmission:Enabled`) and Driver (`MatchingReservation:Enabled`)
explicitly require the MatchingService subject; Matching marks readiness
degraded after an authority `401`/`403`/transport failure. The durable path is:

```text
Rider CreateRide (Trip transaction)
→ deterministic RideRequested Outbox row
→ RabbitMQ matching.intake.v1 (ride.requested)
→ Matching durable intake receipt/round
→ restart-safe round executor
→ authenticated Trip candidate-start precheck
→ authenticated Driver reserve (Driver remains the only reservation writer)
→ DriverReserved Outbox fact
→ Trip DRIVER_RESERVED
→ Driver accept → Trip DRIVER_ACCEPTED
```

A NO_DRIVER round writes `MatchingFailed` durably; the production Matching
outbox relay publishes it to `ride.events.v1` (`matching.failed`) and Trip
reaches `MATCH_FAILED`. The replacement command keeps its authoritative copy
in `matching.commands.v1`; each consumer acknowledges only the shape it owns.
This profile does **not** prove a two-device UI run, Start/Pickup PIN, capture
or production credentials.

## What readiness does and does not prove

`verify-runtime.sh` checks:

- the effective Compose project is exactly `ride-hailing-mobile-integration`;
- `/health/ready` for Gateway, Trip, Driver, Matching and Payment;
- exactly one consumer on `payment.commands.v1`, each Trip queue and
  `matching.intake.v1`;
- no `driver.release` binding;
- positive and negative service-authentication probes (wrong subject, wrong
  role, wrong audience, expired token) against the real Driver release route,
  with a before/after Driver-state fingerprint proving no mutation;
- pending Trip/Driver Outbox work, unconfirmed cleanup obligations, retired
  legacy rows and quarantined legacy rows. Quarantine is a warning by default
  and a failure under `INTEGRATION_STRICT_ACCEPTANCE=1`.

Payment HTTP readiness is database-scoped plus, when `Messaging:Enabled` is
true, the real worker's queue subscription. The broker consumer count remains a
separate gate: a database-only 200 must never be read as proof that the Payment
worker is consuming. The integration script checks both.

The script does not prove a ride lifecycle, a two-device run, production
credentials, remote CI or a full broker E2E. The Payment Void broker proof is
`TripPaymentVoidE2ETests`; the base G1 lifecycle remains `NOT_PROVEN` and
`REAL_TWO_DEVICE: NOT_RUN`.

## Legacy release Outbox: quarantine runbook

Legacy `ReleaseDriver`/`driver.release` rows are never published. At relay time
they settle as:

- `RETIRED` — the exact durable `(TripId, ReleaseReservation, reservationId,
  driverId, matchingRound)` intent exists; the obligation remains in
  `trip_cleanup_intents` for the guarded HTTP path.
- `QUARANTINED` — malformed lineage or no matching intent; the row is retained,
  not retried, not deleted and never treated as a successful release.

The relay emits one structured warning per quarantined row with the outbox
`MessageId`, `TripId` and reason — never the payload, a credential or a token.
`verify-runtime.sh` prints both counts and fails on quarantine only in strict
acceptance mode.

Operator reconciliation:

1. Inspect the exact row:
   `SELECT "MessageId","AggregateId","Payload","Status","LastError" FROM trip_outbox WHERE "Status"='QUARANTINED';`
2. Compare its payload (`tripId`, `driverId`, `reservationId`,
   `matchingRound`) with `trip_cleanup_intents`.
3. Verify the current Driver reservation identity for that driver/trip in the
   Driver database.
4. Decide whether the release obligation is actually outstanding (intent
   unconfirmed and the driver still holds the reservation for the cancelled
   trip).
5. Reconcile only through the authoritative guarded path: retry the cleanup
   intent (Trip cleanup executor / Driver internal release authority) with the
   exact identity. Never edit the row to `PUBLISHED` and never republish
   `driver.release`.
6. Retain audit evidence: row id, intent state, release HTTP result and final
   Driver state.
7. If lineage is foreign or irreconcilable, keep the row quarantined for the
   data owner; do not delete it.

## Migration deployment policy

- The integration overlay's `DatabaseMigrate__OnStartup=true` is an explicit
  local-profile step, not a production default. It applies Trip and Driver
  migrations before those services' hosted workers start.
- Production deployment policy: apply schema as an explicit step or migration
  bundle before dependent workers become ready; use a dedicated least-privilege
  migration identity; run the application/worker identity without DDL
  privileges; make rollback and operational ownership explicit.
- The pre-existing Trip message worker still calls `MigrateAsync` when messaging
  is enabled, and Payment keeps its Development schema initializer. Production
  must gate worker start on an already-compatible schema and grant DDL only to
  the migration step; least-privilege migration identity remains unproven in
  this repository. Do not claim it as production-verified.
- Avoid uncontrolled multi-instance startup migration: the integration profile
  is single-stack and local. A production rollout needs a migration gate or
  leader election outside these workers; no such production mechanism is added
  here.

Worker fault behavior is host-level: an unhandled `BackgroundService` failure
stops the .NET host (default `StopHost`), so the container becomes unhealthy
instead of silently serving GREEN. The Driver fact relay instead reconnects
and reports `fact-relay-not-connected` until it holds a broker connection.
Trip cleanup failures retain durable obligations and bounded diagnostics in
`trip_cleanup_intents`.
