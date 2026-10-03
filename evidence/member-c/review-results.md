# Member C review and execution evidence

## Review findings corrected

- Payment BeginAttempt was missing allowed FSM transitions.
- TIMEOUT_AFTER_EFFECT incorrectly returned HTTP 200; it now commits before 504.
- Documented underscore provider modes did not parse.
- Missing Npgsql/Dapper imports/references and misplaced schema output.
- PostgreSQL snake_case columns did not map correctly to operation fields.
- Separate check/write calls allowed concurrent capture/void effects; one locked
  transaction now commits the guarded simulator operation and result.
- Retry fingerprint now includes authorization identity; amount/currency must match.
- Notification isolation test previously used a superuser and empty tables; it now
  verifies non-superuser denial and unchanged Trip/Payment sentinel data.
- Compose duplicate key and missing healthcheck tools; worker now has a heartbeat.
- RabbitMQ test now waits with a deadline for asynchronous quorum routing.
- Frozen JSON envelope uses explicit wire names; non-W3C IDs are not propagated.
- SSH.NET test dependency pinned to patched 2026.0.0 after NuGet audit warnings.
- Canonical playbook restored; requirements were not weakened to match implementation.

## Local checks

2026-10-03: 21 XML files parsed; 6 YAML files checked including duplicate keys;
`git diff --check origin/main`, canonical-doc equality, and tracked secret scan passed.
This host has no usable Docker daemon or .NET SDK, so no local runtime pass is claimed.

## Hosted execution

First complete W4 backend execution at `1e69a3c`:
https://github.com/minhqng/ride-hailing-dispatch-platform/actions/runs/37126293062
56 passed, 0 failed, 0 skipped. Later review added regression cases and patched
the dependency; final-head results are recorded in PR #14, with TRX artifacts.
The backend workflow runs the entire solution twice after the last review change.
Platform independently tests Rabbit/PostgreSQL and clean Compose bootstrap,
HTTP readiness and exported outbound trace; logs are retained as artifacts.

PRs: #12 W2 -> #13 W3 -> #14 W4. Merge in that order, retargeting dependent PRs
as needed. A/B/D second review and live Identity/Saga/receipt handoffs remain pending.
Android was unchanged and its build/emulator flow was not tested in this C-only review.

## Boundaries

W4 simulator persists provider effects within the Payment transaction. This is
not a proof about an external provider or crash between two external systems.
The global advisory lock intentionally trades throughput for a simple serialized
foundation. Async Outbox/consumer recovery, FCM and live Trip completion integration
belong to later work. No full-product completion or HA claim is made.

## Second review (2026-10-03)

- P1: Capture timeout/transient state contradicted Docs 01 section 3.9. It now
  persists CAPTURE_PENDING and reconciles under the same key.
- P1: Bearer validation accepted a role token without a usable subject. Exactly
  one nonempty sub is now required; missing/blank/duplicate subjects return 401.
- P1: Local Compose published unauthenticated dev routes on all host interfaces.
  Published ports now bind loopback; CI checks every resolved port binding.
- P2: Terminal decline lost its result code on replay/restart. Provider error
  code now persists, with an idempotent upgrade for existing W4 databases.
- P2: Concurrent/out-of-order Notification attempts could move updated_at
  backwards. Both memory and PostgreSQL adapters now keep the later timestamp.
- P2: Raw password interpolation into connection strings broke passwords with
  semicolons/quotes. Compose supplies separate fields, escaped by Npgsql's builder.
  Smoke tests boot using such passwords. Database names match the init script.

Payment integration tests now run through a non-superuser owner role and verify
schema upgrade twice on existing data. Final-head CI results are kept in PR #14;
older run links above are historical evidence, not claims about later commits.
