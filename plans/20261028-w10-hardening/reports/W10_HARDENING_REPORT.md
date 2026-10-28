# W10 G1 hardening — leader build session report

Date: 2026-10-28
Mode: BUILD (uncommitted artifact for fresh independent review)
Repository: `minhqng/ride-hailing-dispatch-platform`
Baseline main: `96f0d29f46c138f10321dbc445546ede8f8ba5b4`
Worktree: `/home/minhqng/w10-hardening-96f0d29`
Branch: `leader/harden-w10-g1-runtime` (based exactly on the baseline)
Primary checkout: unchanged at `45f0f5f`; not reset.

> **Historical note.** Sections A–V record the original W10 hardening build.
> The independent review returned
> `W10_HARDENING_TARGETED_REPAIR_REQUIRED`; the Leader-owned targeted repair
> ledger and final results are appended below as the **TARGETED REPAIR
> ADDENDUM**. Original evidence is preserved; only explicitly contradicted
> claims are corrected in place and marked.

## A. Verdict

```text
W10_HARDENING_READY_FOR_FRESH_INDEPENDENT_REVIEW
```

This means the implementation artifact is ready for independent review. It
does NOT mean original G1 is GREEN, two-device testing passed, remote CI
passed, W11 was implemented, or main changed.

## B. Worktree and source status

- `git fetch --all --prune` completed; local tracking and advertised
  `refs/heads/main` both equal the baseline SHA.
- A separate worktree/branch was created; the stale primary checkout was not
  reset.
- All changes are uncommitted in `/home/minhqng/w10-hardening-96f0d29`.
- No existing branch or worktree with important work was overwritten.

## C. Approved Decision Logs and document changes

New canonical register: `docs/DECISION-LOG.md` (indexed from `docs/README.md`),
recording:

- `DEC-W10-G1` — staged W10 durable-core acceptance; original G1 stays open.
- `DEC-W10-DRIVER-RELEASE` — guarded HTTP is the sole release execution path.
- `DEC-W10-PAYMENT-VOID` — RabbitMQ is the production Void transport.
- `DEC-W11-RESCUE-PAYMENT` — same Trip/charge; one Saga; W11 contract appendix.
- `DEC-W10-ANDROID-EVIDENCE` — accurate JVM naming; D-W10-11 stays NOT_RUN.
- `DEC-W10-CI-GOVERNANCE` — billing restoration and branch-protection proposal.

Cross-references were added to `docs/02` §28.3, `docs/03` M0,
`docs/04` G1/Week 11/Week 12 exits, and `docs/05D` D-W10-11. Original gate and
invariant wording was preserved; the staged exception is explicit.

## D. W10 staged acceptance policy

Preserved unchanged:

```text
ORIGINAL_G1: NOT_PROVEN
BASELINE_START_COMPLETE: NOT_PROVEN
REAL_TWO_DEVICE: NOT_RUN
```

Production Start remains fail-closed with `412 PICKUP_VERIFICATION_REQUIRED`.
No PIN, fixture, client boolean, public debug endpoint, identity bypass or
mobile-only verification shortcut was added. `DEC-W10-G1` does not declare G1
GREEN.

## E. Driver release transport root cause and correction

Root cause confirmed at source:

- `TripCleanupStore` created a durable `ReleaseDriver` Outbox command with
  routing key `driver.release`.
- `RabbitTopologyV1` has no queue binding for `driver.release`; mandatory
  publication returns `Unroutable` and the row retries forever.
- The real release path is the guarded Driver HTTP authority
  (`RuntimeDriverReleaseAuthority` for production identity, exact reservation
  fence in Driver `ReleaseDriverService`).

Correction:

- `ReleaseReservation` now commits only the durable
  `trip_cleanup_intents` obligation. No new unroutable command is generated or
  dispatched.
- `VoidAuthorization` still emits the routable `payment.VoidPayment` Outbox
  command.
- The cleanup executor remains the durable retry/reconciliation owner; HTTP
  runs outside the Trip transaction and never replaces the durable intent.

## F. Historical release Outbox rows

`TripLegacyReleaseOutbox` settles old `ReleaseDriver`/`driver.release` rows at
relay time without publishing or deleting them:

- `RETIRED` only when the exact `(TripId, ReleaseReservation, reservationId,
  driverId, matchingRound)` durable intent exists. The obligation remains
  untouched for HTTP execution.
- `QUARANTINED` when lineage is invalid or no matching intent exists; retained
  for operator reconciliation and not retried.
- Never `PUBLISHED`, never deleted, never treated as a successful release, and
  never able to free a newer reservation (no Driver call occurs).
- Repair: quarantine emits a bounded structured warning (`MessageId`,
  `TripId`, reason; no payload/credentials), and `verify-runtime.sh` counts
  both statuses and fails on quarantine under
  `INTEGRATION_STRICT_ACCEPTANCE=1`. Operator runbook:
  `infra/integration/README.md`.

## G. Exact release/fencing tests

- New tests in `TripOutboxTests`:
  - legacy row + exact intent → RETIRED, not published, intent still pending;
  - unmatched legacy row → QUARANTINED, not published;
  - conflicting newer lineage → QUARANTINED, reservation not freed;
  - unrelated Outbox publication continues after retirement.
- Updated `TripSagaIntegrationTests`: cancellation/compensation creates durable
  intents but no `ReleaseDriver` command; void remains one stable command.
- Existing Driver exact-release, stale-reservation, replay and concurrency
  suites remain green (342 Driver tests; DriverMatching 135).

## H. Production Void E2E and durable Payment/Trip evidence

New `TripPaymentVoidE2ETests` (real Trip PostgreSQL, real Payment PostgreSQL,
real RabbitMQ):

```text
Authorize -> durable Authorized
-> Rider cancel -> durable release intent
-> exact DriverReservationReleased fact
-> durable void intent + Trip Outbox
-> RabbitMQ payment.VoidPayment
-> Payment Voided effect + PaymentVoided Outbox
-> RabbitMQ payment.PaymentVoided
-> Trip Saga CANCELLED/COMPENSATED + confirmed cleanup
```

Asserted from raw SQL, not returned HTTP status:

- one stable authorize key and one stable `...authorize:v1.void` key;
- correct operation fingerprints;
- exactly one durable Void operation and one `PaymentVoided` event;
- confirmed publications and Trip receipt;
- confirmed release/void cleanup intents;
- no `ReleaseDriver`/Trip-fabricated `PaymentVoided` rows;
- repair: the Void command is replayed with a **new transport MessageId** and
  the same logical Payment operation identity; the test waits for the new
  `processed_messages` consumer receipt before asserting that no second effect
  exists. A duplicate `PaymentVoided` event with a new transport id yields an
  observable `StaleNoOp` receipt. Same-MessageId dedup remains covered by
  `PaymentInboxTests`;
- the Payment HTTP host is Production and `/dev/payment/*` is absent; Trip
  registers no Development Payment Void authority.

The Payment worker is the production class, manually hosted with a
Development broker environment because the local broker is plaintext; no
business handler is replaced.

## I. Runtime integration profile

Added `compose.integration.yaml` (opt-in overlay; normal compose defaults
unchanged):

- real PostgreSQL/Redis/RabbitMQ;
- Trip messaging/Outbox, cleanup and Driver recovery;
- Driver fact relay with readiness;
- existing Payment worker/result Outbox;
- Gateway routing and real JWT validation/service subjects;
- Trip and Driver explicit migrations before hosted workers;
- loopback-only ports, bounded stop intervals, no isolated relay;
- no `Cleanup:PaymentBaseUrl` and no development Payment Void transport in the
  production-path proof.

Supporting artifacts: `infra/integration/README.md`,
`scripts/local-integration/mint-token.py` (short-lived local-only HS256 minter,
key only in untracked `.env`, cap 60 minutes),
`scripts/local-integration/verify-runtime.sh` (health, exact consumer counts,
no `driver.release` binding, authenticated edge probe, durable outbox counts).

## J. Executed service boot and worker status

Bounded smoke with project name `w10harden` and ephemeral local values:

```text
COMPOSE_CONFIG_VALID: YES
SERVICES_STARTED: YES
MIGRATIONS_APPLIED: YES (Trip + Driver; Payment Development schema)
TRIP_MESSAGING_ACTIVE: YES (3 subscriptions)
PAYMENT_MESSAGING_ACTIVE: YES
DRIVER_FACT_RELAY_ACTIVE: YES (readiness includes relay)
AUTHENTICATED_HTTP: PASS (Rider read 404 with token, 401 without)
SERVICE_AUTH: PASS (TripService→Driver 404 with service token, 401 without)
REAL_CROSS_SERVICE_VOID: PASS (see H)
REAL_BASE_RIDE_START_COMPLETE: NOT_PROVEN_UNTIL_W12
```

One transient ordering defect was found during the first boot (Trip cleanup
executor observed pre-migration schema) and fixed with an explicit opt-in Trip
migration step before hosted services. A clean rebuild showed all migrations
before `Application started` and no cleanup poll error. All smoke containers
and volumes were removed after evidence capture.

## K. Authentication/service identity security

- Real HS256 JWT validation (issuer, audience, key length, lifetime, single
  subject, role) is exercised through Gateway → Trip.
- Trip→Driver uses the real TripService service policy; Driver→Trip uses the
  real DriverService policy. The smoke also proved the TripService token is
  accepted by Driver's internal assignment route and that the same route
  returns 401 without a token.
- Tokens are short-lived and minted only by a host-side local script; no
  committed signing key, no hardcoded production principal, no silent header
  identity, no token in logs.
- Production Identity issuance and production credentials remain a team
  dependency. Production Start remains fail-closed.

## L. Android evidence correction

`TwoDeviceRideLifecycleRegressionTest` was renamed to
`RiderDriverViewModelLifecycleConvergenceTest` with all assertions retained.
The KDoc now states it is a single-JVM in-memory ViewModel convergence test,
not two-device evidence. D-W10-11 remains:

```text
TWO_DEVICE_EXECUTED: NO
```

Active evidence summaries were updated; raw historical JSON suite logs were
left untouched.

## M. GitHub Actions billing and governance status

Verified with `gh` on 2026-10-28:

- PR #88 merged with 0 reviews.
- `backend/foundation`, `android/foundation`, `platform/validate` all FAILURE
  in about 2 s with zero steps executed (Actions billing/setup annotation).
- `main` is not branch-protected (HTTP 404); rulesets empty; 0 self-hosted
  runners.

This is not an application test failure. Billing remediation belongs to the
account owner. The exact restoration steps and a branch-protection proposal
are recorded in `DEC-W10-CI-GOVERNANCE`; no repository setting was changed.

## N. Backend test results per assembly

See the final ledger below. All runs used real PostgreSQL/RabbitMQ/Redis
Testcontainers where the test requires them. `RABBIT_TEST_HOST=127.0.0.1` and
`POSTGRES_TEST_HOST=127.0.0.1` were supplied because the harness ran in a
host-network container; the relay fixture deliberately rejects non-local
Testcontainers hostnames.

Historical host-network test failure:
Reported; exact initial failure artifact unavailable.

Fresh independent runs:
135/135 PASS with verified environment.

| Assembly | Tests | Failed | Skipped |
|---|---:|---:|---:|
| Security.Tests | 13 | 0 | 0 |
| Messaging.Tests | 51 | 0 | 0 |
| Driver.Tests | 342 | 0 | 0 |
| DriverMatching.Integration | 135 | 0 | 0 |
| Gateway.Tests | 2 | 0 | 0 |
| Identity.Tests | 2 | 0 | 0 |
| Matching.Tests | 290 | 0 | 0 |
| Notification.Tests | 21 | 0 | 0 |
| Payment.Tests | 112 | 0 | 0 |
| Trip.Tests | 314 | 0 | 0 |
| **Total** | **1,282** | **0** | **0** |

> Historical table (original build). The targeted repair addendum records the
> final 1,287/test ledger after five new legacy regression cases.

Final tree: all ten assemblies were rerun after the last source change (Trip
explicit startup migration). The documented solution commands were also run:
`dotnet restore RideHailing.Backend.slnx`,
`dotnet build RideHailing.Backend.slnx -c Release` (0 errors, existing 15
analyzer warnings), and `dotnet test RideHailing.Backend.slnx -c Release`
(all assemblies passed; per-assembly results above are the stable evidence
because the solution logger overwrites a single TRX file).

## O. Android tests/lint/assemble

- `:domain:test`: 61 passed.
- `:data:testDebugUnitTest`: 182 passed.
- `:presentation:testDebugUnitTest`: 369 passed.
- `:app:testDebugUnitTest`: 27 passed.
- Total: 639 passed, 0 failed, 0 skipped.
- `:app:lintDebug`: 0 errors, 25 warnings (unchanged baseline warnings).
- `:app:assembleDebug`: PASS; APK produced.
- `:presentation:compileDebugAndroidTestKotlin`: PASS.
- Renamed test discovered and executed: `tests=1 failures=0 skipped=0`.
- `ANDROID_INSTRUMENTATION_COMPILED: YES`
- `ANDROID_INSTRUMENTATION_EXECUTED: NO`
- `DEVICE_REASON: no device execution was attempted in this session.`

## P. Test-quality audit

- New tests use real PostgreSQL and RabbitMQ for persistence/broker claims.
- No sleep-based retry-until-green. The repair replay proof polls the durable
  `processed_messages` receipt for the new transport id; it does not rely on a
  fixed delay.
- No assertions were weakened; release-command assertions were replaced by the
  stronger contract (durable intent retained, no obsolete command).
- No test-only production wiring, public debug endpoint or fake Payment result
  was introduced.
- One harness dependency is documented above (explicit local host overrides).
- Existing baseline suite counts remain: 1,276 before this session; 1,282 after
  the six added tests.

## Q. Changed-file ledger

Renamed with retained assertions (1):

- `android/presentation/src/test/.../TwoDeviceRideLifecycleRegressionTest.kt`
  → `RiderDriverViewModelLifecycleConvergenceTest.kt`

Modified (16):

- `.env.example`
- `backend/src/Services/Driver/Messaging/DriverFactWorker.cs`
- `backend/src/Services/Driver/Program.cs`
- `backend/src/Services/Trip/Infrastructure/Persistence/TripCleanupStore.cs`
- `backend/src/Services/Trip/Messaging/TripOutbox.cs`
- `backend/src/Services/Trip/Program.cs`
- `backend/tests/Trip.Tests/Integration/TripOutboxTests.cs`
- `backend/tests/Trip.Tests/Integration/TripSagaIntegrationTests.cs`
- `docs/02-architecture-engineering.md`
- `docs/03-verification-demo.md`
- `docs/04-team-execution-plan.md`
- `docs/05D-member-d-driver-location-android.md`
- `docs/README.md`
- `plans/20261026-w10-quality-restack/reports/acceptance-matrix.md`
- `plans/20261026-w10-quality-restack/reports/test-quality-and-scenarios.md`
- `android/.../RiderDriverViewModelLifecycleConvergenceTest.kt` (rename target)

Added (9):

- `backend/src/Services/Driver/Messaging/DriverFactRelayHealth.cs`
- `backend/src/Services/Trip/Infrastructure/Persistence/TripLegacyReleaseOutbox.cs`
- `backend/tests/Trip.Tests/Integration/TripPaymentVoidE2ETests.cs`
- `compose.integration.yaml`
- `docs/DECISION-LOG.md`
- `infra/integration/README.md`
- `scripts/local-integration/mint-token.py`
- `scripts/local-integration/verify-runtime.sh`
- `plans/20261028-w10-hardening/reports/W10_HARDENING_REPORT.md`

No generated binaries, build outputs, secrets or schema migrations were added.
`git diff --check` and added-line whitespace checks are clean.

## R. W11 Saga/Payment identity decision and future contract

`DEC-W11-RESCUE-PAYMENT` specifies: same Trip/Fare, one Trip Saga, assignment
lineage child record keyed by `(TripId, MatchingRound, ReservationId)`,
Trip-scoped authorization reuse/reconciliation, no automatic re-authorization,
no second Saga engine, recovery including `RECOVERING`, old-event fencing and
real-PG/cross-service test requirements. No W11 application code was written.

## S. Remaining risks and evidence gaps

- Original G1 lifecycle closure, positive Start, Complete and two-device
  evidence remain NOT_PROVEN/NOT_RUN until W12.
- Production Identity/JWT issuance and service credentials remain a dependency.
- Remote CI cannot execute until the account billing issue is resolved; local
  green is not remote CI.
- The integration profile uses Development transport for Trip/Driver/Gateway
  because the local broker/authority is plaintext; this is explicitly not a
  production deployment. Payment's local `/dev` surface exists only inside the
  isolated profile.
- W11 branch rebase/restack remains team work.
- The Trip legacy retirement path handles rows present when the relay first
  runs; any future producer of `driver.release` would be a policy violation.

## T. Final gate

```text
MAIN_UNCHANGED: YES
LEADER_DECISIONS_RECORDED: YES
ORIGINAL_G1: NOT_PROVEN
W10_DURABLE_CORE_EVIDENCE: PASS
RELEASE_TRANSPORT: PASS
LEGACY_OUTBOX_SAFETY: PASS
PAYMENT_VOID_BROKER_E2E: PASS
RUNTIME_PROFILE: PASS
RUNTIME_BOOT: PASS
PRODUCTION_AUTH_SECURITY: DEPENDENCY
ANDROID_JVM: PASS
TWO_DEVICE: NOT_RUN
LOCAL_BACKEND: PASS
REMOTE_CI: BILLING_BLOCKED
W11_SAGA_CONTRACT: DOCUMENTED
READY_FOR_FRESH_INDEPENDENT_REVIEW: YES
```

`W10_DURABLE_CORE_EVIDENCE: PASS` applies only to the staged checkpoint in
`DEC-W10-G1`; it is not G1 GREEN. Original G1 lifecycle closure remains
`NOT_PROVEN` and the real two-device run remains `NOT_RUN`. Production auth
issuance/credentials remain a dependency (fail-closed behavior is verified).

## U. Next action

```text
START_FRESH_W10_HARDENING_REVIEW
```

## V. Final state

```text
No commits.
No push.
No PR created or modified.
No main update.
No W11 implementation.
No W12 implementation.
No old branch rewritten.
All modifications left in the isolated Leader worktree.
```

---

# TARGETED REPAIR ADDENDUM (Leader-owned, 2026-10-28)

This addendum supersedes only the claims it explicitly corrects. The original
build evidence above remains historical.

## W. Repair verdict

```text
W10_HARDENING_REPAIR_READY_FOR_FRESH_RE_REVIEW
```

This is readiness for re-review, not G1 GREEN, remote CI, two-device evidence
or W11 implementation.

## X. Artifact and baseline identity

- Worktree HEAD: `96f0d29f46c138f10321dbc445546ede8f8ba5b4` (the expected
  W10 main baseline and advertised `origin/main`).
- Branch: `leader/harden-w10-g1-runtime`; primary checkout untouched at
  `45f0f5f3fa452624d37d93eba476ee2e0f417a8b` (101 commits behind origin/main,
  0 ahead).
- `git status --porcelain=v1 -uall`: 33 uncommitted entries = the original 25
  reviewed entries plus 8 additional repair entries (`.gitignore`, `README.md`,
  Payment worker/Program, Trip message worker, Payment worker test, `teardown.sh`,
  `test_mint_token.py`). Several original entries were also edited in place.
  No commit, push, PR, remote branch, branch deletion or main update.
- `git diff --check`: clean. No generated build artifacts, `.env`, Python
  cache, schema migration or W11/W12 application code in the diff.

## Y. Correction ledger F-01 through F-11

| Finding | Status | Repair |
|---|---|---|
| F-01 | `FIXED` | Distinct Compose project default, explicit `-p` everywhere, fail-closed override guard, label-verified scoped teardown, runtime proof with a normal-project sentinel. |
| F-02 | `FIXED` | Five smallest distinct legacy cases added: concurrent retirement, repeated scan (retired + quarantined), failed transaction before commit, malformed lineage. Generic locking/crash tests reused, not duplicated. |
| F-03 | `FIXED` | Post-commit bounded structured quarantine warning, strict acceptance check, count visibility, operator reconciliation runbook. |
| F-04 | `FIXED (documented)` | Intended production migration policy, rollback/ownership, schema-before-worker rule and the remaining unproven least-privilege identity are documented. No production migration code changed. |
| F-05 | `FIXED` | Void replay uses a new transport MessageId with the same logical operation key; a durable `processed_messages` receipt is the oracle. Same-MessageId dedup remains in `PaymentInboxTests`. |
| F-06 | `NOT_IN_LEADER_SCOPE` | The Leader repair direction did not include an F-06 finding or approved change; none invented. |
| F-07 | `FIXED` | Real JWT middleware and Driver internal release route reject wrong subject (403), wrong role (403), wrong audience (401) and expired token (401); Driver-state fingerprint unchanged. |
| F-08 | `FIXED` | Residual method/comments renamed; all 21 assertions preserved; renamed test discovered and executed as one JVM test. |
| F-09 | `FIXED` | Six new test-only diagnostics corrected without null-forgiving; fresh clean build is 15 warnings, matching the original baseline. Historical 34-failure claim corrected to the required wording. |
| F-10 | `FIXED` | `.env.example` has no usable placeholder; minter rejects known placeholder keys and short keys; runtime uses a generated ephemeral key; four executable negative/positive checks pass. |
| F-11 | `FIXED (minimal)` | Payment readiness is database-scoped plus, when messaging is enabled, the real worker subscription (missing worker also fails closed). Broker consumer count remains a separate gate. |

## Z. Compose project isolation root cause and correction

Root cause confirmed: base `compose.yaml` has `name: ride-hailing-mobile`;
`compose.integration.yaml` and the documented commands supplied no distinct
project identity; `verify-runtime.sh` used `COMPOSE_PROJECT_NAME` only when
set. The documented flow could therefore resolve to the normal project.

Correction:

- `compose.integration.yaml` declares `name: ride-hailing-mobile-integration`.
- All documented commands pass `-p ride-hailing-mobile-integration`.
- `verify-runtime.sh` and `teardown.sh` force `-p`, read the effective
  `docker compose config` name, require the exact integration project, and fail
  before touching Docker when `COMPOSE_PROJECT_NAME` names any other project.
- `teardown.sh` verifies Compose project labels, expected service containers
  and expected volume names before `down`; volume deletion requires
  `--volumes`; the normal project's container/volume IDs are compared before
  and after.
- The base files contain no `container_name`; named volumes are
  project-prefixed. Effective integration volumes are
  `ride-hailing-mobile-integration_pgdata`,
  `ride-hailing-mobile-integration_redisdata` and
  `ride-hailing-mobile-integration_rabbitdata`.

Proof:

```text
base compose name:                    ride-hailing-mobile
overlay without -p:                   ride-hailing-mobile-integration
overlay with -p:                      ride-hailing-mobile-integration
COMPOSE_PROJECT_NAME=ride-hailing-mobile (with -p): integration (-p wins)
verify-runtime with conflicting env:  FAIL before Docker access
teardown with conflicting env:        FAIL before Docker access
```

Normal-stack preservation sentinel:

```text
project:  ride-hailing-mobile
sentinel container before/after teardown:
  3e6a335eaaf02de0b59c0c18f3ebc369f8d94521ae4535d945b4e0fd8d88b1b6 running
sentinel volume before/after: ride-hailing-mobile_sentineltdata
teardown result: NORMAL_PROJECT_PRESERVED; integration containers 0, volumes 0
sentinel then removed explicitly (its own disposable resources)
```

The prior sentinel run also recorded container `4e73771ed22f...` surviving
teardown with the same result. No developer normal service was disturbed.

## AA. Legacy Outbox safety and quarantine observability

`RETIRED`/`QUARANTINED` semantics are preserved: never published, never
deleted, never a release success, and never free a reservation. The relay now
emits one structured warning **after** the settlement transaction commits, with
`MessageId`, `TripId` and reason only — no payload or credential. Logging after
commit prevents a warning storm when the transaction fails.

`verify-runtime.sh` prints pending/retired/quarantined counts and fails on
quarantine only under `INTEGRATION_STRICT_ACCEPTANCE=1`; the operator runbook is
in `infra/integration/README.md`. This does not change global readiness for a
historical quarantined row.

F-02 tests use real PostgreSQL and durable assertions, with no sleeps:

- `Concurrent_relays_retire_legacy_row_once_without_publishing`;
- `Repeated_scan_after_legacy_settlement_is_a_noop` (retired and quarantined);
- `Failed_transaction_before_commit_keeps_legacy_row_pending` (real trigger
  failure inside the relay transaction);
- `Malformed_legacy_lineage_is_quarantined_and_warned_once`.

Reuse: `Concurrent_relays_skip_locked_row`,
`Crash_after_commit_before_publish_restarts_from_durable_row` and
`Trip_and_intent_rollback_together_and_noop_does_not_enqueue` already cover the
generic lock/rollback/window invariants; the new cases cover the legacy
settlement branch specifically. Five cases were added, not six.

## AB. Payment Void deterministic replay

The broker E2E still uses real Trip/PostgreSQL, Payment/PostgreSQL, RabbitMQ,
the production Payment worker and handler, and a Production Payment HTTP host
without `/dev/*`. The fixed 3-second absence window was replaced:

1. Replay the `VoidPayment` command with a **new transport MessageId** and the
   same payload/operation key.
2. Poll `processed_messages` for the new MessageId until the durable consumer
   receipt exists (bounded 90 s, fail-closed).
3. Assert the operation count, Void state, `PaymentVoided` event count, Saga
   step version and confirmed cleanup intents are unchanged.

Same-MessageId dedup is not re-proven here; it remains covered separately by
`PaymentInboxTests`. The new receipt appeared in the passing E2E run, so the
assertion is non-vacuous. The deliberately-stopped-consumer variant was not
executed because it would require disrupting the shared worker fixture; the
poll is fail-closed by construction (absence of the receipt times out).

## AC. Service-auth negative controls

Runtime probes against the real Driver JWT middleware and
`POST /internal/driver/reservations/release`:

```text
wrong TripService subject   -> 403 (authenticated, TripService policy denied)
wrong service role          -> 403
wrong audience              -> 401 (JWT validation failed)
expired token               -> 401 (JWT validation failed)
missing token               -> 401 (assignment read, existing probe)
```

A before/after Driver-state fingerprint (drivers count/version sum, Outbox,
runtime operations, reservation history) was unchanged. Classification remains:

```text
JWT_VALIDATION: PROVEN
SERVICE_POLICY: PROVEN
PRODUCTION_IDENTITY_ISSUANCE: TEAM_DEPENDENCY
```

## AD. Placeholder signing key protection

- `.env.example` carries an empty key and a replace-in-place generator command;
  it no longer contains a usable long placeholder.
- `mint-token.py` rejects known example/placeholder markers and keys shorter
  than 32 bytes, without echoing the key.
- `test_mint_token.py` proves placeholder rejection, short-key rejection,
  bounded lifetime and explicit expired-token generation (4/4 pass).
- The runtime smoke used a generated ephemeral key stored only in the ignored
  `.env`; no key is committed, printed or in the diff.

## AE. Migration deployment policy

Documented in `infra/integration/README.md`: explicit schema step/migration
bundle before dependent workers; dedicated least-privilege migration identity;
application/worker identities should not need DDL; rollback and ownership
explicit; avoid uncontrolled multi-instance startup migration. The
pre-existing Trip worker `MigrateAsync` and Payment Development initializer are
recorded as residual production gaps. No production migration code was changed
because no currently reachable correctness/security defect was proven.

## AF. Android naming and test preservation

`TwoDeviceRideLifecycleRegressionTest` →
`RiderDriverViewModelLifecycleConvergenceTest` remains renamed; the residual
method/comments now say Rider/Driver ViewModel, not Device 1/2. The KDoc
disclaimer remains. All **21** assertions are unchanged. The renamed test was
discovered and executed (`tests=1 failures=0 skipped=0`); full JVM suite is
639/639. Instrumentation remains `NOT_RUN`; no device evidence is claimed.

## AG. Warning and report accuracy

Fresh clean build (`dotnet build -t:Rebuild -c Release`):

```text
0 errors
15 warnings
```

The 15 are the pre-existing baseline: 11 EF1002 (test SQL interpolation) and 4
xUnit2013 (collection-size style). The six new test-only diagnostics observed
by the independent review (4 CS8602, 2 xUnit2031) were corrected without broad
null-forgiving, and the repair's own new EF1002 was removed. The original
report's first-run DriverMatching claim was replaced with:

```text
Historical host-network test failure:
Reported; exact initial failure artifact unavailable.

Fresh independent runs:
135/135 PASS with verified environment.
```

No missing historical evidence was recreated.

## AH. Payment readiness semantics

Payment `/health/ready` remains database-scoped and now, when
`Messaging:Enabled=true`, is not-ready until the real `PaymentMessageWorker`
holds its `payment.commands.v1` subscription; a missing/not-ready worker is
fail-closed. The broker consumer count remains a separate integration gate.
Runtime output: `READY payment (DB + messaging subscription)`, consumer count 1.
No general health framework was added.

## AI. Focused validation

```text
TripOutboxTests (real PG):                 16/16 pass
TripPaymentVoidE2E (real PG/RabbitMQ):     included in Trip 319/319 pass
Payment.Tests (incl. worker readiness):    112/112 pass
Security.Tests:                            13/13 pass
Renamed Android JVM test:                  1/1 pass, 0 skipped
Minter executable checks:                  4/4 pass
Compose config identity/guards:            pass
Runtime strict verification:               pass
```

## AJ. Full backend regression totals

`dotnet restore RideHailing.Backend.slnx`; clean `dotnet build ... -c Release`;
`dotnet test ... -c Release` with real Testcontainers. Actual per-assembly:

| Assembly | Passed | Failed | Skipped |
|---|---:|---:|---:|
| Identity.Tests | 2 | 0 | 0 |
| Gateway.Tests | 2 | 0 | 0 |
| Security.Tests | 13 | 0 | 0 |
| Notification.Tests | 21 | 0 | 0 |
| Matching.Tests | 290 | 0 | 0 |
| DriverMatching.Integration | 135 | 0 | 0 |
| Trip.Tests | 319 | 0 | 0 |
| Payment.Tests | 112 | 0 | 0 |
| Driver.Tests | 342 | 0 | 0 |
| Messaging.Tests | 51 | 0 | 0 |
| **Total** | **1,287** | **0** | **0** |

The +5 over 1,282 is exactly the five new legacy regression cases.

## AK. Android test/lint/assemble

```text
:domain:test                  61 pass
:data:testDebugUnitTest      182 pass
:presentation:testDebugUnitTest 369 pass
:app:testDebugUnitTest        27 pass
Total                        639 pass, 0 failed, 0 skipped
:app:lintDebug               0 errors, 25 warnings (baseline)
:app:assembleDebug           PASS; app-debug.apk present
```

No instrumentation or device execution is claimed.

## AL. Real isolated runtime smoke

Final run on the repaired source:

```text
project:        ride-hailing-mobile-integration (explicit -p; guard active)
services:       7/7 healthy (postgres, redis, rabbitmq, trip, payment, driver, gateway)
ports:          all published ports loopback-only (127.0.0.1)
health:         gateway/trip/driver/payment ready; payment includes worker subscription
consumers:      payment.commands.v1=1; each Trip queue=1
bindings:       no driver.release
auth:           Rider read accepted; missing 401; TripService accepted; missing 401
negatives:      wrong subject 403; wrong role 403; wrong audience 401; expired 401; no Driver mutation
outbox:         trip pending=0 retired=0 quarantined=0
cleanup:        unconfirmed=0; driver pending=0; payment unsent=0
teardown:       integration containers/volumes only; normal sentinel preserved
```

The sentinel resource IDs before/after teardown are recorded in §Z. The smoke
is not a ride-lifecycle, production or two-device proof.

## AM. Test-quality audit and scope control

- All durable/messaging claims use real PostgreSQL/RabbitMQ, not mocks.
- No fixed sleeps were added; the prior 3-second replay window was removed.
- No assertion was weakened; the replayed delivery now has an independent
  durable oracle. No rerun-until-green.
- No test count target, new suite, new framework, production debug surface or
  W11/W12 code was added.
- F-02 and F-05 reuse existing generic/same-id coverage where it already owns
  the invariant.

## AN. Repair-owned changed files

Modified by this repair (on top of the original 25-entry artifact):

- `.gitignore`, `.env.example`, `README.md`;
- `backend/src/Services/Trip/Messaging/TripOutbox.cs`,
  `backend/src/Services/Trip/Messaging/TripMessageWorker.cs`,
  `backend/src/Services/Payment/PaymentMessageWorker.cs`,
  `backend/src/Services/Payment/Program.cs`;
- `backend/tests/Trip.Tests/Integration/TripOutboxTests.cs`,
  `backend/tests/Trip.Tests/Integration/TripPaymentVoidE2ETests.cs`,
  `backend/tests/Payment.Tests/PaymentMessageWorkerTests.cs`;
- `android/presentation/src/test/.../RiderDriverViewModelLifecycleConvergenceTest.kt`;
- `compose.integration.yaml`, `infra/integration/README.md`,
  `scripts/local-integration/verify-runtime.sh`, this report.

Added by this repair:

- `scripts/local-integration/teardown.sh`;
- `scripts/local-integration/test_mint_token.py`.

The other original hardening files remain unchanged in intent.

## AO. Remaining accepted LOWs/dependencies

- Original G1 lifecycle closure and positive Start/Complete remain
  `NOT_PROVEN`; real two-device execution remains `NOT_RUN`.
- Production Identity/JWT issuance and service credentials remain a team
  dependency; no production issuer was implemented.
- Remote CI remains `BILLING_BLOCKED` from the original verified evidence; no
  new CI run was fabricated.
- Production least-privilege migration identity remains unproven; the
  pre-existing Trip worker migration call is documented, not claimed safe for
  production.
- The integration profile reuses normal host ports; a running normal stack
  causes a fail-closed bind failure. Operators must stop it or override ports.
- The deliberately-stopped-consumer replay negative was not separately run;
  the oracle is fail-closed by timeout.
- F-06 was not in the approved Leader repair scope.

No new BLOCKER/HIGH/MEDIUM defect was observed in the repaired scope.

## AP. Final gates

```text
MAIN_UNCHANGED: YES

COMPOSE_ISOLATION:
PASS

NORMAL_STACK_PROTECTED:
YES

LEGACY_OUTBOX_SAFETY:
PASS

QUARANTINE_OBSERVABILITY:
PASS

PAYMENT_VOID_REPLAY:
PASS

SERVICE_AUTH_NEGATIVES:
PASS

PLACEHOLDER_KEY_REJECTED:
YES

MIGRATION_POLICY_DOCUMENTED:
YES

BACKEND_TESTS:
PASS

ANDROID_TESTS:
PASS

RUNTIME_SMOKE:
PASS

REMOTE_CI:
BILLING_BLOCKED

ORIGINAL_G1:
NOT_PROVEN

W10_DURABLE_CORE:
PASS

W11_CONTRACT:
READY

READY_FOR_FRESH_INDEPENDENT_RE_REVIEW:
YES
```

## AQ. Next action

```text
START_FRESH_W10_HARDENING_RE_REVIEW
```

## AR. Final state

```text
No commits.
No push.
No PR.
No main update.
No branch deletion.
No W11 implementation.
No W12 implementation.
All changes remain uncommitted in the isolated Leader worktree.
```

STOP.
