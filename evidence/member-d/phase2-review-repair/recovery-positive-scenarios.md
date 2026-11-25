# Driver recovery — positive and evolution scenarios (device)

Environment: isolated emulator `emulator-5560` (AVD `D_PHASE2_REPAIR`), API 36, debug APK + no instrumentation for the probe. Fixture authority is labelled in every record (`fixtureAuthority=true`, `authenticatedBackend=false`).

Command per scenario:

```text
python android/scripts/driver-recovery-navigation-proof.py --adb <adb> --serial emulator-5560 \
  --scenario <SCENARIO> --evidence evidence/member-d/phase2-review-repair/recovery/<SCENARIO>
```

Each run: seed → observe before → real `am force-stop` (transport-confirmed absence) → relaunch with a new PID → observe production recovery, repository reads, actual NavController route/argument, real UI texts and buttons, FGS absence, coordinator state and counters.

| Scenario | Device result | Observed |
|---|---|---|
| DRIVER_OFFER | PASS | DriverHome; offer fixture open → DriverOffer; `Accept offer` absent (fail-closed); no invented assignment |
| DRIVER_OFFER_UNAVAILABLE | PASS | DriverHome; offer read failure stays honest; no assignment invention |
| DRIVER_ACCEPTED | PASS | DriverHome → active-trip card → tap → DriverTrip with the seeded canonical trip, reservation, round, version; Start disabled whilst unverified |
| DRIVER_READY_TO_START | PASS | Trip screen `Ready to Start`, single resource identity, Start disabled (no challenge authority), no PIN persistence implied |
| DRIVER_IN_PROGRESS | PASS | `Ride In Progress`; genuine driver role/identity; coordinator reports `Stopped` (see mutation/observability note: no tracking start was driven in recovery) |
| DRIVER_MISSING_MARKER | PASS (Case A) | No assignment returned ⇒ DriverHome with no stale Accepted UI, no trip VM, no Start/Complete/Unable affordance |
| DRIVER_MARKERLESS_ASSIGNMENT | PASS (Case B) | Missing local marker but canonical current assignment exists ⇒ canonical refetch (not the marker) yields the active-trip affordance and a legitimate DriverTrip |
| DRIVER_SUPERSEDED | PASS | Superseded assignment disappears after relaunch; no stale actions |
| DRIVER_UNKNOWN_READ | PASS | Unavailable canonical read ⇒ no stale trip UI, no action |
| DRIVER_WRONG_ROLE | PASS | Rider role ⇒ RiderHome; zero Driver reads |
| DRIVER_CHANGED_IDENTITY | REJECTED_AS_EXPECTED | Oracle rejects inconsistent canonical trip identity (`WRONG_TRIP_IDENTITY`) — device-level negative control |
| DRIVER_REFETCH_SKIPPED | REJECTED_AS_EXPECTED | Oracle rejects recovery that skipped the coordinator (`CANONICAL_REFETCH_SKIPPED`) — device-level negative control |
| DRIVER_TERMINAL | PASS | Terminal trip after relaunch ⇒ no active assignment/trip actions |
| DRIVER_CANONICAL_CHANGE | PASS | Legitimate newer canonical resource (new trip/reservation, higher round) converges to the fresh identity |

Totals: 12 PASS, 2 REJECTED_AS_EXPECTED, 0 FAIL (after the IN_PROGRESS text fix below).

Attempt history (preserved):

- `recovery/DRIVER_IN_PROGRESS-attempt1` — oracle expected "In Progress"; production renders "Ride In Progress". Oracle mapping corrected against `DriverTripScreen.kt:178`; rerun passed.
- `recovery/DRIVER_CHANGED_IDENTITY-attempt1`, `recovery/DRIVER_REFETCH_SKIPPED-attempt1` — failed for the intended reason before the `--expect-reject` mode existed; rerun classified `REJECTED_AS_EXPECTED` with the exact reason string.

Coordinator note: recovery scenarios do not start tracking (no GoOnline). The observed `tracking=Stopped` is the coordinator's default, so the IN_PROGRESS evidence explicitly records `TRACKING_COORDINATOR_NOT_OBSERVED` rather than claiming a fresh coordinator observation.
