# W7 main integration: canonical-first Driver lifecycle repair

## Scope and authority

This is an uncommitted repair of the open W7/main merge. It implements only
the existing Driver-owned lifecycle for an already-authorized `drivers` row.
It does not add Driver enrollment, a new HTTP endpoint, a Matching-to-Driver
transport, or any U2 work.

The decision authority is, in order, Docs 00 through 05B. The relevant
requirements are:

- `docs/00-product-scope-flows.md` sections 4.4, 4.5.2, and 5.3 through 5.6:
  the backend owns availability; Redis/GEO is derived and stale data cannot
  become an assignment or a second logical effect.
- `docs/01-trip-matching-safety-contract.md` sections 0.3 through 0.4, 2.1
  through 2.4, 3.1, 4.2, 6.3, 6.5, 6.14, 7.6, and 10: Driver is the authority,
  local state changes are atomic, legal FSM transitions are guarded, Redis
  projection has independent state and location ordering, and GoOffline versus
  Reserve has exactly one winner.
- `docs/02-architecture-engineering.md` sections 12.2 and 13.1: PostgreSQL is
  the correctness authority and Redis is a rebuildable projection.
- `docs/03-verification-demo.md` sections 7.3, 8.2 through 8.7, CON-02, and
  REL-10 through REL-12: use real database boundaries for state, contention,
  migration, reorder, and Redis degradation evidence.
- `docs/04-team-execution-plan.md` section 1.2 and
  `docs/05B-member-b-matching-live-mobility.md` sections 8, 10, and 22: retain
  the Driver authority boundary, exact reservation fencing, and real
  PostgreSQL/Redis tests.

## Implemented authority path

`POST /driver/go-online` and `POST /driver/go-offline` now use Driver-owned
PostgreSQL transactions. They lock the existing Driver row, evaluate the
current state, write exactly one guarded state/version change, commit, and only
then attempt a Redis projection. No Redis read supplies an expected aggregate
version and no Redis operation occurs while the row lock is held.

- GoOnline accepts only `OFFLINE -> AVAILABLE`, validates the current location
  fix with the existing two-minute freshness and sixty-second future-skew
  rules, and returns the committed PostgreSQL version.
- GoOffline returns the current state without another increment for the exact
  replay, transitions `AVAILABLE -> OFFLINE` once, and rejects `RESERVED` and
  `ON_TRIP` without detaching their reservation/trip identity.
- Both operations distinguish an unavailable authority from a commit that may
  have completed but whose result cannot be known. The latter maps to
  `503 UNKNOWN_COMMIT` with `RECONCILE_EXISTING`; it is not a fabricated
  business rejection.
- `/driver/state` reads PostgreSQL, not Redis. `/driver/location` is derived
  ingress only: it first observes authoritative `AVAILABLE` state, requires the
  current online session, and rejects a sample that predates the current state
  transition.
- The Android DTO field names and `DriverStateContract` fields remain
  `driverId`, `status`, `version`, `currentTripId`, and
  `currentReservationId`. Authentication remains Driver-role based; the
  existing 401/403 behavior is retained.

## Missing-row and replay policy

An authenticated principal with the Driver role is not enrollment authority.
If no Driver row exists, GoOnline, GoOffline, state readback, and location
ingress fail closed with `404 DRIVER_UNKNOWN`; no row is inserted. Test-only
fixtures seed valid rows. Trusted production Driver onboarding/materialization
is a known functional gap.

Lifecycle commands persist the last `deviceSessionId`, `sequenceNo`,
`messageId`, `capturedAt`, and command kind in the Driver-owned table. This
allows exact same-session replay and rejects stale or conflicting same-session
messages. A populated fence is now bound to that session: GoOnline and
GoOffline reject a different session rather than treating a client `capturedAt`
as a session-rebinding credential. This prevents a delayed prior-session
GoOnline from resurrecting an OFFLINE Driver. Multi-device session rebinding
remains deliberately unsupported until an independently trusted rebind
protocol exists.

## Redis projection and version domains

The Redis function library is `driver_projection_v2`. It has two atomic
operations:

- a location-aware update takes the PostgreSQL status/version plus independently
  ordered location metadata; and
- a status-only update takes only Driver id, authoritative status, and
  authoritative version.

Status-only `OFFLINE`, `RESERVED`, and `ON_TRIP` updates monotonically remove
GEO membership without coordinates. `AVAILABLE` without a fresh location also
removes GEO membership; a later fresh, current-session sample may restore it.
The function preflights arguments and key types before writes. It retains the
main F-02 protection: stale location input cannot resurrect OFFLINE or
RESERVED, and an older availability version cannot make a new release eligible.

Projection hashes carry `projectionAuthority=postgres-v1`. A legacy hash that
lacks that marker is rejected before writes, so lower PostgreSQL versions never
silently mix with old Redis-minted version values. PostgreSQL is the one
aggregate lifecycle/reservation version source; location updates do not mint
it. Redis failure after commit is reported separately through
`X-Driver-Projection: degraded`, while the HTTP body remains the authoritative
state result.

## Required deployment-only cutover (not executed)

This change is not safe for mixed old Redis-authoritative lifecycle writers and
new PostgreSQL-authoritative lifecycle writers. A production deployment must:

1. Quiesce every legacy lifecycle writer.
2. Verify each PostgreSQL Driver row and fail closed for identities without a
   trusted row.
3. Reconcile or invalidate B-owned legacy Redis projection hashes.
4. Rebuild status/GEO projection from PostgreSQL authority and only verified
   fresh location samples.
5. Enable the new lifecycle path.
6. Canary authoritative state/version, GEO membership, and projection
   degradation before wider rollout.

No production Redis key was changed or deleted by this repair.

## Schema and fresh test evidence

The Driver migration `20261018103000_AddDriverLifecycleCommandFence` adds only
nullable lifecycle-fence fields plus a shape check constraint. It preserves
legacy rows without fabricating a command identity.

### W7-IR-04: durable PostgreSQL commit followed by HTTP response loss

`DriverAuthoritativeLifecycleApiTests.HttpResponseLossAfterDurableCommit_IsTransportUncertaintyAndExactRetryDoesNotTransitionAgain`
is a real PostgreSQL/Redis/TestServer integration test. Its test-only
`DiscardCompletedResponseHandler` sits in the test assembly's HTTP client
chain, calls the production authenticated endpoint, receives its completed
response, disposes it, and throws `HttpRequestException` before the caller can
observe a successful response. No production service or endpoint contains the
fault injection.

The test seeds an AVAILABLE Driver at v7, sends the authenticated GoOffline
command `(response-loss-s1, 8, response-loss-offline-8)`, and proves on a new
PostgreSQL DbContext connection that the resulting row is OFFLINE v8 with that
durable command identity. It then writes a deliberately contradictory Redis
hash (AVAILABLE v999) and proves `/driver/state` and the exact command retry
still return PostgreSQL's OFFLINE v8; the retry does not produce a second
transition. The focused result is **1 passed, 0 failed, 0 skipped**; its TRX
and full log are under `D:/tmp/w7-ir04-focused-final/results`.

This is specifically HTTP response loss after the service's durable commit. It
does **not** prove PostgreSQL COMMIT-acknowledgment loss. The separate deferred
trigger/backend-termination test remains a non-conclusive during-COMMIT test
and is not represented as coverage of that database-level loss mode.

### W7-IR-05: staged-index source-bound full regression

Each counted run exported every staged tracked file with `git checkout-index`
into a clean directory outside the repository. Every exported file was rehashed
with `git hash-object --path` and matched the staged blob identity, preserving
Git clean-filter and line-ending semantics. The run manifest contained 560
staged paths and had SHA256
`E6F3150B3CB604A0966B399791719AA5ED99F3E8F1F6B591BE9D81B2CFFF9A67`.
The manifest was checked again after each run and was unchanged.

Both runs used `mcr.microsoft.com/dotnet/sdk:10.0.402` (runtime 10.0.13),
compiled Release inside the copied source tree, and used Testcontainers
`postgres:18.6` and `redis:8.10.2`. They ran every one of the ten backend test
projects without filters:

| Project | Run 1 | Run 2 |
| --- | ---: | ---: |
| Messaging.Tests | 10/10 | 10/10 |
| Security.Tests | 13/13 | 13/13 |
| Driver.Tests | 233/233 | 233/233 |
| DriverMatching.Integration | 1/1 | 1/1 |
| Gateway.Tests | 2/2 | 2/2 |
| Identity.Tests | 2/2 | 2/2 |
| Matching.Tests | 210/210 | 210/210 |
| Notification.Tests | 3/3 | 3/3 |
| Payment.Tests | 90/90 | 90/90 |
| Trip.Tests | 204/204 | 204/204 |
| **Total** | **768/768** | **768/768** |

Both runs had **0 failed and 0 skipped**. Their manifests, source-equivalence
receipts, full project logs, TRX files, .NET diagnostics, and assembly hashes
are outside the repository at `D:/tmp/w7-ir05-final-run1` and
`D:/tmp/w7-ir05-final-run2`. The complete ten-assembly SHA256 inventories are
in each run's `results/test-assembly-sha256.txt`.

## Preserved integration surface

The repair keeps Member A Trip round/assignment/cancellation protections;
Member B reservation history, exact ReleaseDriver fencing,
QueryReservationOutcome, MatchingAttemptClaim, UNKNOWN gating, and U1 partial
unique constraint; main F-02, role hardening, route/DTO shape, and
Payment/Notification configuration; and Member D Android request/response
shape. It does not implement Member C production transport/security work.

## Independent-review bounded repair status

- **W7-IR-01:** Android now composes the production initial-fix collector,
  foreground tracking collector, and offline command through one persisted,
  non-secret `DriverLifecycleSessionStore`. It binds only after `/driver/state`
  returns the authenticated Driver id, allocates sequences under a coroutine
  mutex plus DataStore transaction, and retains a pending offline command
  identity across a transport-ambiguous retry. It does not persist GPS history
  or credentials.
- **W7-IR-02:** a W6 `AVAILABLE` row whose complete lifecycle tuple is NULL may
  perform exactly one authenticated, row-locked GoOffline transition. The
  transition initializes every fence field atomically. A partial tuple is not
  legacy state and is rejected fail-closed.
- **W7-IR-03:** cross-session online takeover by client timestamp is removed;
  the added HTTP/PostgreSQL/Redis regression asserts that an S0 request leaves
  an S1 OFFLINE row and GEO membership unchanged. It is not yet executed here.
- **W7-IR-04:** complete. The test-only response-discarding transport harness
  proves durable PostgreSQL state, client transport uncertainty, a new
  PostgreSQL connection's authoritative readback, exact-command idempotent
  retry, and Redis non-authority. It does not claim COMMIT-acknowledgment-loss
  coverage.
- **W7-IR-05:** complete. Two unfiltered Release backend passes are bound to
  independently exported, staged-index-equivalent source snapshots and retain
  their manifests, per-project TRX/logs, SDK diagnostics, and test-assembly
  hashes outside the repository.
- **W7-RR-01:** the Android Driver logout/account-switch path now advances a
  durable `lifecycle_generation` in `DriverLifecycleSessionStore`. Binding a
  different Driver resets that device session and sequence and advances the
  generation; `invalidate()` on logout clears identity and the pending offline
  intent and advances the generation; and every command-identity allocation
  fails closed with `IllegalStateException` when the minting generation is
  stale or when no durable store is bound. `RealDriverRepository` re-verifies
  the generation after allocation and before every HTTP send, and
  `AndroidLocationSource` pins its collection generation. Production DI
  (`DataModule`, `AppContainer`) requires the durable DataStore-backed store
  and fails closed when it is missing; logout invalidation is routed through
  the `DefaultAuthRepository` invalidation hook. Regression A1-A8 use real
  file-backed DataStore instances under `runTest` without sleeps: A1-A6 cover
  store semantics, A7-A8 cover repository-level stale-callback fencing against
  a real MockWebServer client.
- **W7-RR-02:** a newer authenticated same-session GoOffline while the Driver
  is already OFFLINE now advances the durable command fence under the held
  PostgreSQL row lock in `GoOfflineService`, without a version bump, without
  releasing reservation identity, and without a Redis write. Stale, cross
  -session, RESERVED, and legacy null-fence rows keep their previous
  semantics. Eight `[Fact]` tests in `GoOfflineFenceAdvanceTests` lock this
  behavior, including the four-command resurrection trace (online s1 seq 1,
  offline seq 2, offline seq 10 advances the fence, late online seq 3
  rejected).
- **W7-RR-03:** this README was corrected to state only verifiable runs. The
  pre-repair IR-04/IR-05 and Android baseline claims remain backed by their
  binder directories under `D:/tmp` and are retained below; the post-repair
  W7-RR revalidation was added with its own receipts.

### W7-RR bounded-repair revalidation (post W7-RR-02 repair)

The full regression set was re-executed on the final staged merge state. The
staged merge index (563 tracked paths, HEAD
`5efc61f0a1c02bf7ae06de5e549700338a8732f2`, MERGE_HEAD
`c4cd1275f010a267891947d10bdca5190a95e491`) was exported with
`git checkout-index` into an outside-of-repository directory. All 563 exported
files were re-hashed as raw blobs and matched their staged blob OIDs
(563/563 matched, 0 mismatched). The run binder records the index write-tree
`805ceabb15df518918426d4e48e91e4eee6c758e` and manifest SHA256
`3d72263eedac72e81c123f15cd166d9b71ea4daea647e4503b1876078f397afc`, under
`C:/Users/PC/AppData/Local/Temp/opencode/w7-rr-validate/` (`rr-run-bind-receipt.txt`,
`rr-staged-manifest-run.txt`, `backend-run1/`, `backend-run2/`, `android-full/`,
`android-rerun/`). The delta from the pre-repair merge snapshot (write-tree
`353bd5ca301f269ef1920948798036f477a5dff3`, 560 paths; the saved checkout
snapshot re-verified 560/560 blob-identical) is exactly these 13 repair files:
`GoOfflineService.cs`, `GoOfflineFenceAdvanceTests.cs` (new),
`CommitOutcomeAmbiguityTests.cs`, `DriverLifecycleSessionStore.kt`,
`RealDriverRepository.kt`, `AndroidLocationSource.kt`, `DataModule.kt`,
`DefaultAuthRepository.kt`, `AppContainer.kt`, `app/build.gradle.kts`,
`AppContainerWiringTest.kt`, `DriverLifecycleSessionStoreTest.kt` (new), and
`RealDriverRepositoryLifecycleGenerationTest.kt` (new).

Both backend runs used `mcr.microsoft.com/dotnet/sdk:10.0.402`, compiled
Release inside the exported source tree, and used Testcontainers `postgres:18.6`
and `redis:8.10.2`. All ten backend test projects ran without filters:

| Project | Run 1 | Run 2 |
| --- | ---: | ---: |
| Messaging.Tests | 10/10 | 10/10 |
| Security.Tests | 13/13 | 13/13 |
| Driver.Tests | 241/241 | 241/241 |
| DriverMatching.Integration | 1/1 | 1/1 |
| Gateway.Tests | 2/2 | 2/2 |
| Identity.Tests | 2/2 | 2/2 |
| Matching.Tests | 210/210 | 210/210 |
| Notification.Tests | 3/3 | 3/3 |
| Payment.Tests | 90/90 | 90/90 |
| Trip.Tests | 204/204 | 204/204 |
| **Total** | **776/776** | **776/776** |

Both runs had **0 failed and 0 skipped**. Their per-project logs and TRX files
are under `C:/Users/PC/AppData/Local/Temp/opencode/w7-rr-validate/backend-run1`
and `backend-run2`. The eight `GoOfflineFenceAdvanceTests` facts passed in both
runs, including
`FourCommandTrace_NewerAlreadyOfflineAdvancesFence_DeadGoOnlineRejected` and
the concurrent monotonic advance under the row lock.

The same exported tree was validated with Gradle 9.6.0 on JDK 17.0.20.1
(Eclipse Adoptium) in an Android SDK container (platforms `android-35`,
`android-37.0`, build-tools `35.0.0`, `36.0.0`):

- `./gradlew test --no-daemon`: **342 passed, 0 failed, 0 skipped** across
  domain 49, data 117, presentation 161, and app 15. The repair tests are
  `DriverLifecycleSessionStoreTest` (A1-A6: 6 tests),
  `RealDriverRepositoryLifecycleGenerationTest` (A7-A8: 2 tests), and the
  rewritten `AppContainerWiringTest` (15 tests including both fail-closed
  factory assertions and the logout invalidation wiring).
- `./gradlew lint --no-daemon`: **BUILD SUCCESSFUL**.
- `./gradlew :app:assembleDebug --no-daemon`: **BUILD SUCCESSFUL**; APK
  SHA256 `6cfc3e4c90b2921d3c6a639c1eaace8d5555d78f564469ef8c68eff15c626ea5`.
- Because the Gradle build cache served `:data` and `:app` unit tests from
  cache in the full run, both tasks were re-executed with `--rerun` on the
  same exported source and passed again (117 tests and 15 tests, distinct
  result snapshots under `android-rerun/`).

### Android CI-compatible validation

Pre-repair baseline run (before the W7-RR repairs of this merge; for the
current repaired state see the W7-RR bounded-repair revalidation section
above).

The workflow's JDK 17 compatibility target was reproduced in an isolated
Android SDK container after installing OpenJDK **17.0.20.1**, SDK platforms
`android-37.0` and `android-36`, and build-tools `36.0.0`. Gradle 9.6.0 ran:

- `./gradlew projects --no-daemon`;
- `./gradlew :domain:test --no-daemon`;
- `./gradlew test --no-daemon`: **331 passed, 0 failed, 0 skipped** across
  domain 49, data 109 (including durable session store and fallback-only
  repository behavior), presentation 161, and app 12;
- `./gradlew lint --no-daemon`: **BUILD SUCCESSFUL**; and
- `./gradlew :app:assembleDebug --no-daemon`: **BUILD SUCCESSFUL**.

The generated debug APK is
`D:/tmp/w7-android-jdk17-valid/results/app-debug.apk` (SHA256
`06815A83BD0F6CE82406A836562D70A0D956C081F226F8F94FC10276A4B6E91F`).
All Android logs, JUnit XML, lint reports, and toolchain receipts are at
`D:/tmp/w7-android-jdk17-valid`.
