# B-W14 Mobile Matching contract review (M01–M05)

Date: 2026-11-21 (Asia/Saigon). Source: W14 worktree on reviewed baseline
`8d4f596` (parent PR #101 head). This is a contract/semantics review; B does
not own the Rider screen (A) or Android platform behavior (D). No Android
production source was modified in W14. Findings below cite the current tree.

## B-W14-M01 — Rider Matching copy and diagnostics (A contract)

Required visible distinctions and the current Android mapping
(`android/presentation/src/main/java/dev/ridehailing/mobile/presentation/rider/activetrip/`):

| Required state | Backend evidence | Android rendering | Verdict |
|---|---|---|---|
| searching | Trip `MATCHING`, `matchingStage=S0`, `matchingStatus=OPEN` | `Matching` → label "Searching nearby…" (`RiderActiveTripMapper.searchLabel`) | Present |
| expanding | `matchingStage=S1/S2` | "Expanding search…" / "Final search expansion…" | Present |
| unknown / rechecking | `matchingStatus=UNKNOWN` (round unresolved) | "Recovering search status…" | Present; remains nonterminal |
| recovering | Trip `RECOVERING` (Rescue replacement pending) | `RiderActiveTripUiState.Recovering`, nonterminal; retained assignment preserved | Present |
| no-driver | Trip `MATCH_FAILED` after all stages exhaust | `RiderActiveTripUiState.MatchFailed` | Present |

Safety properties verified:

- Assignment-bearing UI states (`Assigned`, `Accepted`, `ReadyToStart`,
  `InProgress`) require both `assignedDriverId` and `reservationId`;
  missing/partial assignment maps to `Inconsistent`, never a synthetic Driver
  (`RiderActiveTripMapper.map`). Candidate ranking alone cannot produce an
  assignment because the mapper consumes only the Trip snapshot.
- `MATCHING` with a retained assignment maps to `Inconsistent` (fail closed).
- UNKNOWN does not become "no driver": `MATCH_FAILED` is a distinct Trip state;
  `matchingStatus=UNKNOWN` only changes the search label and keeps polling.
- Unknown/unrecognized server states map to `Inconsistent`; they are never
  silently reinterpreted as `MATCHING`.
- Unit tests: `RiderActiveTripMapperTest` covers canonical-stage labels,
  UNKNOWN visibility, partial-assignment failure and unknown-state fail-closed
  behavior (executed in the M05 JVM run; see `regression-summary.md`).

Handoff to A (Rider screen owner): these five visible states and the
"assignment requires server-confirmed Trip fields" rule are the contract. A's
runtime review remains **PENDING**; no approval from A is claimed.

## B-W14-M02 — Live map semantics

Current Android contains no map/marker implementation (`grep` for
`GoogleMap|MapView|Marker` finds none), so there is no client behavior that can
assert identity from marker proximity. B verified the surrounding contract:

- Location/availability markers are derived from the Driver Redis projection
  (`DriverProjectionUpdater`, GEO/FUNCTION projection); they are candidate
  discovery inputs, not assignment authority.
- Canonical assignment comes from the Trip snapshot (`assignedDriverId`,
  `reservationId`) produced by Trip authority; Driver authority is PostgreSQL.
- Delayed/reordered location events cannot roll back an authoritative
  assignment: no Android code path writes assignment from location events, and
  Matching revalidates candidates against Driver authority before reserving.
- Stale location can reduce matching efficiency only; it cannot override
  reservation safety (reservation winner is decided in PostgreSQL, not Redis).

D/A own the visual map. Visual/device validation is `TEAM_DEPENDENCY`; no
screenshots or device runs are claimed. B finding: no contract violation in the
current tree; map implementation remains open for D/A.

## B-W14-M03 — Driver online/location behavior (D contract)

Verified in `android/presentation/.../driver/home/DriverHomeViewModel.kt` and
`android/domain/.../driver/DriverPlatformState.kt`:

- "Driver Online" is rendered from the authoritative `DriverState.status`
  returned by the Driver service, not from a locally running foreground service.
- `GoOnline` requires a known authoritative `OFFLINE` state and a reachable
  backend; the backend `goOnline` call completes before local tracking starts.
  A local FGS/tracking failure is reported but does not fabricate a server
  AVAILABLE state.
- Permission, system location service, tracking lifecycle and telemetry upload
  are independent dimensions in `DriverPlatformState`; platform state never
  mutates server status.
- A typed UNKNOWN mutation outcome installs an uncertainty fence and reconciles
  from the authority; it is never replayed as a new command.
- Device permission/FGS lifecycle and process recreation on a physical device
  are D-owned; no device execution is claimed here.

Handoff to D: keep the backend-authoritative status as the only source of
"available" and keep projection age/freshness visible in diagnostics. D review
remains **PENDING**.

## B-W14-M04 — API 36 / adaptive support

B verified data/state semantics relevant to configuration change and process
recreation:

- `RiderActiveTripViewModel` preserves server snapshots across refreshes,
  rejects stale generation responses, restores from a persisted active Trip
  marker, and never treats a network failure as terminal.
- `StartupRecoveryCoordinator` and `RiderHomeRecoveryRaceTest` cover
  re-entry/recovery convergence.
- An instrumentation test for real window resizing exists
  (`RiderHomeWindowResizeTest`, D-W09-08) but requires an API 36 device/emulator.
  `adb devices` is empty in this environment; device-level API 36 execution is
  **NOT_RUN** and remains D-owned.

B finding: no data-semantics regression found. Adaptive layout/device behavior
is `TEAM_DEPENDENCY` (D).

## B-W14-M05 — Mobile Matching regression

Executed JVM layers only: `:domain:test`, `:data:testDebugUnitTest`,
`:presentation:testDebugUnitTest` with
`--no-daemon --max-workers=1 --no-build-cache --rerun-tasks`.
Results, including the matching-state mapper/recovery suites, are recorded in
`regression-summary.md`. Instrumented/connected tests were not executed because
no device/emulator is attached; they are **NOT_RUN**, not PASS.

Coverage relevant to W14:

- searching/expansion/UNKNOWN/recovering/no-driver mapper states;
- stale refresh/generation fencing and re-entry after cancellation;
- Rescue replacement (`RECOVERING`) preserves the old assignment until a
  canonical replacement exists;
- cross-team contract smoke tests for Trip snapshot fields and states;
- process-recreation recovery view models (JVM-level simulation).

## B-W14-M06 — Optional bounded P1

**NOT_APPLICABLE**: the required Core/M2 gate is not GREEN (team acceptance and
the real 3-node quorum campaign are external/blocked), and no P1 is justified
while W14 mandatory external evidence is pending. No optional feature was added.

## Cross-team status

```text
A_RIDER_SCREEN_REVIEW: PENDING
D_PLATFORM_REVIEW: PENDING
A_C_PICKUP_CHALLENGE: TEAM_DEPENDENCY (unchanged)
PHYSICAL_DEVICE_E2E: NOT_RUN
```
