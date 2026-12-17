# Local integration stack

`compose.integration.yaml` is an opt-in overlay on `compose.yaml` that wires all
services together for local development, API E2E and the USB/tunnel demo. It is
never a production deployment. Commands, `.env` keys and troubleshooting are in
[docs/operations.md](../../docs/operations.md#3-local-integration-stack).

## What the overlay enables

- **Trip:** messaging worker + outbox, cancellation cleanup executor, Driver
  recovery, matching admission, scheduled rides, Ride Rescue
  (`ReplacementTransport`), sandbox online payment, startup migrations.
- **Driver:** fact relay (`DriverFactRelay`), Matching reservations, startup
  migrations.
- **Matching:** intake + execution workers, outbox, Ride Rescue replacement
  consumer, startup migrations.
- **Payment:** message worker (already on in the base file).
- **Gateway:** routes to Identity, Trip, Driver, Matching and Notification; waits
  for Identity and Notification to be healthy.
- Service-to-service calls use real JWT validation with the
  `INTEGRATION_AUTH_*` key and service tokens minted by
  `scripts/local-integration/mint-token.py`.

Trip, Driver, Gateway and Payment run as `Development` because the local broker
and service URLs are plaintext; Payment's `/dev/*` routes therefore exist here
(loopback only). Published ports stay on `127.0.0.1`.

## Project name and teardown

The overlay sets `name: ride-hailing-mobile-integration`. Always pass
`-p ride-hailing-mobile-integration` and never export `COMPOSE_PROJECT_NAME`.
`verify-runtime.sh` and `teardown.sh` refuse to act on any other project;
`teardown.sh --volumes` deletes only this project's volumes. If the normal stack
is running, port binding fails: stop it or change the `*_PORT` values.

## Startup order

```text
postgres / redis / rabbitmq healthy
→ Trip     migrations, broker topology, three event subscriptions
→ Driver   migrations, fact relay connected
→ Matching migrations, intake/execution, Trip and Driver authority clients
→ Payment  schema initializer + worker
→ Identity, Notification
→ Gateway
```

## Matching path

```text
POST /rides (Trip transaction + RideRequested outbox row)
→ matching.intake.v1 → Matching round
→ Trip candidate-start check → Driver reserve → DriverReserved fact
→ Trip DRIVER_RESERVED → Driver accept → DRIVER_ACCEPTED
```

A round with no driver writes `MatchingFailed`, which Trip turns into
`MATCH_FAILED`.

## `verify-runtime.sh`

Checks the project name, `/health/ready` of every service, exactly one consumer
on `payment.commands.v1`, each Trip queue and `matching.intake.v1`, positive and
negative service-authentication probes (wrong subject, role, audience, expired
token) without mutating Driver state, and pending outbox / cleanup work. With
`INTEGRATION_STRICT_ACCEPTANCE=1`, quarantined legacy outbox rows fail the run.

## Notes

- Never enable `IsolatedOutboxRelay:Enabled` together with `DriverFactRelay`.
- Service tokens are read at startup; after re-minting, recreate
  `trip driver matching`.
- An unhandled worker failure stops the .NET host, so the container turns
  unhealthy instead of silently serving. The Driver fact relay reconnects and
  reports `fact-relay-not-connected` until it has a broker connection.
- Startup migrations are a local convenience; the production bundle has its own
  settings (`deploy/prod/compose.yaml`).
