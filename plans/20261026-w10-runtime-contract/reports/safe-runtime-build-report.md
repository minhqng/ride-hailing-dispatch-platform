# W10 safe runtime build report

## A. Verdict

`W10_SAFE_RUNTIME_IMPLEMENTED_READY_FOR_FRESH_REVIEW`

This report records the local build candidate. A fresh independent review remains
mandatory before W10 delivery. It does not authorize a PR, merge, push or deployment.

## B. Exact baselines and candidate

- Delivered W09 `origin/main`: `7042c6d04e2da56bcc7b7c39654eefc917a0a6bf`.
- Inherited quality checkpoint: `d48ac749c082396ec37d5ef775c1af77e8772def`,
  tree `a5286557da272d43ba00e57db11e543ebaf0ebff`.
- Discovered documentation-only runtime checkpoint:
  `32bac4ceebdda5d09b314dec20ba9ac276f7d942`,
  tree `8828f84fa6a011b9e9bc590d7fcff1526556d89a`.
- Final runtime implementation: `9e67dc3d4f8e72066c11f5afc81b50d41370038a`, tree `b148fbd66249b85853d9e1d1f034683c71151182`.
- The final documentation checkpoint is the commit containing this report; its full
  SHA is returned in the session's final response. Source/test tree identities are
  recorded in [validation-source-trees.json](validation-source-trees.json).

Local `main` remains its pre-existing `c4cd1275f010a267891947d10bdca5190a95e491`;
it was not reset or fast-forwarded. Fresh fetch verified remote main did not advance.

## C. Architecture and approved scope

The [ADR](architecture-decision.md) preserves the original pending rationale and
appends the leader's explicit approval of Option C: synchronous authenticated,
idempotent authority HTTP plus existing committed facts and Saga inbox/outbox.
HTTP-only A would duplicate durable fact delivery; messaging-only B would replace
existing synchronous authority seams and add command topology. Neither was rejected
as inherently unsafe. The selected hybrid retains service database ownership and
existing retries rather than introducing a distributed coordinator.

Production Start remains fail-closed under RHI-022/029/030. Full assignment-bound
PickupChallenge issuance, verification and final Start integration remain W12.
Canonical documents and the domain Start guard were not weakened or rewritten.

## D. Workspace identity

`D:/ride-hailing-w10-runtime-repair`, branch `leader/repair-w10-runtime-contract`.
The original quality worktree/checkpoint and primary checkout were preserved.
All new commits use configured human author/committer
`Khahn_nh <nghoangkhanh67@gmail.com>`; no fabricated coauthors or historical rewrites.

## E. Cross-member ownership

| Owner | Retained authority | New narrow integration |
|---|---|---|
| A | Trip FSM, assignment, persisted Saga, inbox/outbox and cleanup | Driver-scoped reads/commands, immutable pending operations, exact release adapter, safe receipt projection |
| B | Driver/reservation/history/version and derived Redis projection | Authoritative acceptance receipt/outbox, guarded lifecycle HTTP, exact release receipt, optional fact relay |
| C | Payment effects/results, existing JWT validator and platform edge | Shared fail-closed validator configuration, exact service-subject policy, safe transport configuration, authenticated Gateway routing |
| D | Driver intent, screen/ViewModel, real repository, session/navigation/tracking | Actual driver routes, stable request UUID, canonical read-back, safe receipt mapping and invalidation fences |

No service writes another service's database. C's existing Payment provider simulator
and result outbox remain authoritative within local tests; no real provider is invented.

## F. Authenticated Trip/Driver transport

Shared contracts bind actor/service principal, Trip, Driver, exact reservation,
round, expected Driver version, operation UUID, correlation and schema version.
Mobile requests derive Driver from verified claims; service commands require both
the configured role and exact configured subject. Mobile session epoch/id must
match B's persisted grant. Existing JWT signature/issuer/audience/lifetime validation
is reused. Missing configuration creates no identity.

Outgoing authority clients require HTTPS outside Development, reject URI credentials,
query/fragment, disable redirects and bound requests to five seconds. Gateway uses
its own ten-second transport deadline and forwards only approved identity/correlation
headers. Internal service routes are not exposed by its mobile proxy.

Immutable downstream commands are persisted before dispatch; network I/O happens
outside Trip transactions. Complete recovery owns Complete retries; the existing
leased cleanup executor alone owns Release retries. Unknown stays pending and reuses
the exact request. Explicit business conflicts remain visible for review.

## G. DriverAccepted producer and consumer

B acceptance validates current session, reservation history/round/version under
the Driver lock, increments the source version and atomically commits one business
receipt and one outbox fact. MessageId is independent of business OperationId and
stable during republication. Correlation is validated against the broker UTF-8 limit.
Business-kind receipt keys prevent acceptance UUIDs from shadowing release UUIDs.

The optional relay uses existing durable leasing, confirmed publication and fenced
settlement. A validates envelope/schema/identity, exact current assignment, positive
source revision and business OperationId through its existing transactional inbox.
Acceptance stages PAYMENT_AUTH_PENDING and AuthorizePayment atomically. C's durable
result advances A to READY_TO_START or exact compensation. Duplicate/reordered input
does not manufacture another logical operation.

## H. Start, Complete and Release

Driver-scoped Start checks actor/session, current assignment/reservation/round,
expected Trip version, READY_TO_START, required Payment authorization and B state.
It then returns `412 PICKUP_VERIFICATION_REQUIRED`. B's production authority adapter
also denies Start. Rejected requests do not create pending effects.

Complete requires current canonical IN_PROGRESS and B ON_TRIP. It commits physical
COMPLETED, Saga/capture intent and the exact B command together. B verifies A's
durable terminal assignment/operation before clearing its own exact reservation.
Same-operation replay retains the original effect/version; completion is monotonic.

Release records the exact cleanup operation and version, then calls B's guarded
authority. It cannot release ON_TRIP or a newer reservation. The only tolerated
version drift is the known acceptance-only revision of that same original reservation,
under B's row lock/CAS. A prepared compensation therefore survives concurrent acceptance.
Old successful-operation replay cannot clear new ownership.

## I. Pickup boundary

Real negative HTTP tests prove unverified production Start is blocked, including
client-submitted pickup fields and a trusted service caller. Android Start remains
disabled with a visible verification requirement. No PIN input, hardcoded challenge,
mutable HTTP verification flag, release fixture or production permission fallback was added.
Positive existing Driver Start tests are controlled-authority, persisted component
proofs. Complete uses a canonical running fixture. Neither establishes physical pickup.

## J. Saga and Payment correctness

Existing atomic Trip/Saga/outbox, durable receipts, stable Payment keys and exact
compensation are retained. Connected tests exercise authorization success and final
decline through real C persistence/outbox and RabbitMQ. Authorization failure reaches
exact Driver release and compensated cancellation. Existing capture tests prove
pending/review/late settlement cannot roll physical COMPLETED back.

## K. Driver-scoped reads and authorization

`GET /driver/rides/active` and `/driver/rides/{tripId}` require the verified current
Driver session and A-owned assigned Driver. Start/Complete use the same resource
ownership boundary. Foreign valid Driver reads/mutations return 404; spoofing DriverId
in a body confers no access. Wrong role, revoked session, stale tuple/version and wrong
service subject are rejected. Rider routes and nullable response compatibility remain.
The [Trip guide](../../../backend/src/Services/Trip/README.md#guarded-runtime-integration)
records outcome/status/retry mappings; no generic error framework was introduced.

## L. Safe receipt projection

Driver snapshots expose only Saga/C-evidenced PENDING, AUTHORIZED, CAPTURE_PENDING,
CAPTURED, REQUIRES_REVIEW or UNAVAILABLE, plus Driver synchronization status. Cancellation
cannot retain a positive AUTHORIZED projection. Missing evidence is UNAVAILABLE;
COMPLETED is not settlement. No provider credential or internal operation secret is
returned. Android maps those server-owned fields without inventing capture.

## M. Android wiring

MainActivity/NavHost/DriverGraph retain the existing DriverTrip destination and its
single destination ViewModel. AppContainer/DataModule supply the actual Retrofit
repository and existing session provider. Driver reads and Start/Complete use approved
Gateway routes. Deterministic operation UUIDs bind kind/Trip/reservation/version across
retry/recreation; commands never submit DriverId or pickup verification as authority.

In-flight guards prevent duplicate taps; only confirmed responses or canonical read-back
advance UI. Unknown outcomes refetch the same Trip; errors retain last-known truthful
state. Session invalidation cancels work and fences late Trip, identity and offline
callbacks. W09 recovery, DataStore, role/navigation, tracking/FGS and lifecycle collection
remain in place. Real credentials are not supplied by source wiring.

## N. Infrastructure and proof classification

See the [18-scenario proof map](behavioral-proof-map.md) for precise layers and limits.
New tests use real Kestrel A/B/Gateway HTTP, the production JWT validator with ephemeral
test-only credentials, PostgreSQL and RabbitMQ. Existing Driver/Matching suites exercise
real Redis authority/projection fences. Deterministic faults drop an actual committed
response, restart B on the same address, reconstruct the relay after commit and close
a real consumer channel after commit before ACK.

Broker relays/consumers and cleanup pumps are exercised deterministically as production
components, not a fully deployed fleet. The Production Start negative test has a
read-only assignment fixture; other runtime paths use B's real host. Android wire tests
use MockWebServer. Production credentials, real payment provider, live PIN verification
and real two-device E2E were not executed.

## O. Backend validation

Release build: PASS, 0 warnings, 0 errors. Full solution: **1269 passed / 0 failed / 0 skipped**.

| Suite | Passed | Failed | Skipped |
|---|---:|---:|---:|
| Security.Tests.dll | 13 | 0 | 0 |
| Messaging.Tests.dll | 45 | 0 | 0 |
| Driver.Tests.dll | 342 | 0 | 0 |
| DriverMatching.Integration.dll | 135 | 0 | 0 |
| Gateway.Tests.dll | 2 | 0 | 0 |
| Identity.Tests.dll | 2 | 0 | 0 |
| Matching.Tests.dll | 290 | 0 | 0 |
| Notification.Tests.dll | 21 | 0 | 0 |
| Payment.Tests.dll | 112 | 0 | 0 |
| Trip.Tests.dll | 307 | 0 | 0 |

Counts are parsed from the ten final TRX files; see [backend-validation-summary.json](backend-validation-summary.json).

```text
dotnet build RideHailing.Backend.slnx -c Release --nologo -v minimal && dotnet test RideHailing.Backend.slnx -c Release --no-build -m:1 --logger trx --results-directory /workspace/local-test-results/final-pass --nologo -v minimal
```

The final gate rebuilt Release and ran the complete solution sequentially with real
Testcontainers dependencies. Focused gates preceded it. Superseded failed/interrupted
runs remain in raw evidence, excluded from final totals. In particular four downgrade
concurrency failures were fixed in migration source, then all 11 focused migration tests
passed without changing those tests. Remote Actions: `WAIVED_DUE_TO_BILLING`; no local
failure uses that waiver.

## P. Android validation

**623 passed / 0 failed / 0 skipped**: domain 61, data 182, presentation 356, app 24. Lint: **0 errors / 30 warnings**. Debug/Release assemble and app/presentation instrumentation assembly: PASS.

```text
./android/gradlew.bat -p android --no-daemon test lint assembleDebug assembleRelease :app:assembleDebugAndroidTest :presentation:assembleDebugAndroidTest
```

The focused DriverTripViewModel suite passed before this final gate. The final gate executed 47 tasks and reused 282 up-to-date tasks on unchanged inputs. Counts are parsed from current XML, with no duplicate variant counting; see [android-validation-summary.json](android-validation-summary.json).

Instrumentation assembly is compilation/package evidence only. `adb devices -l`
found no attached device; real-device and two-device execution are NOT_RUN.

## Q. Test-quality audit

The [build-session review](build-session-review.md) records scope, verified findings
and fixes. Existing Saga/capture/source fences and Driver lifecycle coverage were
reused. New backend cases exercise connected behavioral seams and durable effects;
Android tests inspect actual wire requests and callback invalidation. No new skips,
weakened concurrency assertions or synthetic success were introduced. Full gates are
fresh evidence for this source, not inherited green counts.

## R. Security and credentials

Configured validation, exact service principals, server session grants and HTTPS
interfaces are implemented. Real issuer/credential provisioning, rotation/revocation,
binding mobile JWT session claims to B grants, approved secret delivery and Android's
real credential provider remain C/team deployment dependencies. Existing Android
authentication stays fail-closed; no valid production token/user/scope is fabricated.
Local authenticated HTTP proof uses ephemeral test credentials and does not establish
production authenticated E2E. The repository's high-confidence secret scan passed.

## S. Relay rollout

`DriverFactRelay:Enabled` remains false by absence in delivered configuration. No
production topology, ACLs, credentials, deployment or relay activation was performed.
The business relay and isolated sink relay cannot run simultaneously. Operators must
separately provision restricted producer/topic access, TLS, topology and worker settings
from the [Driver guide](../../../backend/src/Services/Driver/README.md#guarded-runtime-integration).
`RELAY_DEPLOYMENT: NOT_AUTHORIZED`.

## T. Files and semantic commits

| Commit | Functionality |
|---|---|
| `8858b95d7a08bfbf40f7abf7b7fa3641787a0942` | feat(contracts): define authenticated driver runtime boundaries |
| `ec3d8f0426dc797c39173468730e317f9e213996` | feat(driver): persist acceptance and guard lifecycle commands |
| `fec7c8b13f93662e3e5ca96b7681b7aabeb806ed` | feat(gateway): route authenticated mobile authority requests |
| `3212d01b511bad657f22a599280a3b7feb055886` | feat(trip): reconcile durable driver lifecycle operations |
| `9e67dc3d4f8e72066c11f5afc81b50d41370038a` | feat(android): connect driver trip actions to canonical APIs |

A separate final `docs(w10): record safe runtime validation and review handoff` checkpoint records the ADR, plan, root setup correction and evidence. It changes no executable source.

The machine-readable [file/commit ledger](runtime-commit-ledger.json) contains the
full changed-file inventory. New additive migrations retain populated operation,
history and outbox evidence on downgrade. Operational rollback stops traffic/workers
and retains durable state; it does not drop evidence or rekey commands.

## U. Member provenance

The [protection verification](protection-verification.json) compares all 81 pre-existing
refs and the other 45 worktrees with the original snapshot. All were unchanged; all
ten A/D replay commits retain original name, email, author date and ancestry. The
six independently attributable inherited leader corrections remain ancestors. Delivered
B/C W10 commits remain on the unchanged W09-delivered main ancestry. Original A #73
and D #75 and all four W11 PR heads were checked through read-only GitHub metadata;
see [protected-pr-heads.json](protected-pr-heads.json). No branch was rewritten/deleted.

## V. W11/W12 implications

W11 code and refs were not mutated or replayed. Future restacks must retain business
OperationId on DriverAccepted, source fences, kind-scoped receipts, new operation
tables/migration retention and pending-command/terminal semantics. W11 cannot rescue
around unresolved authority. W12 must supply current assignment-bound secure pickup
and a durable authorized Start transition; enabling a boolean or removing 412 alone
would violate the accepted architecture and canonical requirements.

## W. Remaining acceptance and deployment gaps

Full physical G1 is NO until W12 verified pickup and real ride evidence. Production
Identity, secret provisioning, session binding, TLS/private ingress, broker topology/ACLs,
explicit worker rollout and live relay authorization remain operational dependencies.
C's real payment provider and real devices are not invented. These gates do not grant
an exception to RHI-022/029/030 or count as executed E2E. The fresh independent review
must assess the complete immutable candidate before any W10 PR delivery.

## X. Readiness

```text
HYBRID_ARCHITECTURE: IMPLEMENTED
DRIVER_ACCEPTED_PRODUCER: PASS
TRIP_DRIVER_AUTHORITY: PASS
START_FAIL_CLOSED: PASS
COMPLETE_CONTRACT: PASS
EXACT_COMPENSATION: PASS
SAGA_PAYMENT: PASS
DRIVER_SCOPED_API: PASS
RECEIPT_PROJECTION: PASS
ANDROID_REAL_WIRING: PASS
POSTGRES_RABBITMQ: PASS
BACKEND_LOCAL: PASS
ANDROID_LOCAL: PASS
W10_RUNTIME_SOURCE_COMPLETE: YES
W10_FULL_G1_PHYSICAL_E2E: NO — W12 VERIFIED PICKUP REQUIRED
PRODUCTION_IDENTITY: TEAM_DEPENDENCY
RELAY_DEPLOYMENT: NOT_AUTHORIZED
W11_UNTOUCHED: YES
MAIN_UNCHANGED: YES
READY_FOR_FRESH_INDEPENDENT_REVIEW: YES
```

## Y. Next action

`START_FRESH_W10_SAFE_RUNTIME_REVIEW`

## Z. Final state

Created and committed five semantic runtime changes spanning 64 source/module-document files, then a documentation/evidence checkpoint. The final backend and Android gates passed on the recorded source trees; the only backend changes after its gate snapshot are the two documented module README corrections. Full pickup, production credentials, authorized live relay and real-device E2E remain incomplete by the approved sequencing boundary.

Raw successful, failed and interrupted receipts, final XML/TRX, lint outputs and APKs are retained outside the worktree at `D:/rh-w10-runtime-evidence/20261027-safe-runtime-build`; [raw-evidence-manifest.json](raw-evidence-manifest.json) records file sizes and SHA-256. Final totals use only the completed final gate, not superseded failures. Owned SDK containers exited and the temporary ADB discovery server was stopped; pre-existing project services were not stopped. Main, original sources, inherited checkpoints, other worktrees and W11/later branches remain protected. No push, PR, merge or deployment occurred. Stop after handing this immutable candidate to the next fresh review session.
