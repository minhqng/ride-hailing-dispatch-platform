# D-W13 Driver process-death proof, scenario DRIVER_ACCEPTED - 20261125-102046

- Device API: 36
- ADB serial: emulator-5556
- DEVICE_MODEL: sdk_gphone64_x86_64
- WM_SIZE: Physical size: 1080x1920
Override size: 1920x720
- Package: dev.ridehailing.mobile
- Probe component: dev.ridehailing.mobile/.debug.DriverRecoveryProbeActivity
- Probe scenario: ACCEPTED
- AUTHORITY_FIXTURE: FixtureTripRepository + FixtureDriverRepository + DEBUG-ONLY simulated DRIVER session
- AUTHENTICATED_BACKEND_AUTHORITY: NO
- ACTIVITY_RECREATION: NO
- PROCESS_FORCE_STOP: YES
- SYSTEM_LMK: NOT_PROVEN
- FIXTURE_AUTHORITY: YES
- Kill method: adb shell am force-stop dev.ridehailing.mobile
- PID_BEFORE: 7678
- PID_AFTER_TERMINATION: NOT_RUNNING
- PID_AFTER_RELAUNCH: 7740
- SESSION_ROLE: DRIVER
- TRIP_ID: 00000000-0000-0000-0000-00000000d013
- RESERVATION_ID: reservation-fixture-d-w13
- MATCHING_ROUND: 2
- RECOVERY_MARKER: DriverState.currentTripId (persisted fixture); recovered assignment = 00000000-0000-0000-0000-00000000d013
- CANONICAL_POST_REFETCH: driverReads=1 tripReads=1 ui=Accepted
- PICKUP_VERIFICATION_STATE: Unverified
- LOCAL_TRACKING_STATE: Stopped (fresh coordinator; recovery never starts capture)
- OS_FGS_STATE: FGS_ABSENT_VERIFIED (bounded package-scoped dumpsys, no location ServiceRecord)
- START_COUNT / COMPLETE_COUNT / UNABLE_COUNT: 0 / 0 / 0 (fixture-backed counters; recovery issued none)
- GO_ONLINE_COUNT / GO_OFFLINE_COUNT: 0 / 0
- ACCEPT_COUNT / REJECT_COUNT: NOT_INSTRUMENTED_OFFER_WIRE (the production Offer port is query-only)
- OFFER_EXPIRY: NOT_IN_PORT (DriverOfferRef carries no expiry field; no local expiration is invented)
- NEGATIVE_CONTROL: n/a
- LOCAL_RECOVERY_PROOF: PASS
- LIVE_BACKEND_ACCEPT_E2E: WAITING_TEAM_DEPENDENCY
- Limitation: fixture authority; not a system-LMK proof; not an authenticated backend E2E.

## Seed launch

11-25 10:20:47.476  7678  7678 I W13DriverRecoveryProbe: W13_DRIVER_RECOVERY_PROBE scenario=ACCEPTED role=DRIVER mode=driver_fixture_session (DEBUG-ONLY simulated auth) pid=7678 launch=1 plan=DriverDefault(driverStateValidated=true, assignedTripId=00000000-0000-0000-0000-00000000d013) assigned=00000000-0000-0000-0000-00000000d013 driverReads=1 tripReads=1 ui=Accepted trip=00000000-0000-0000-0000-00000000d013 reservation=reservation-fixture-d-w13 round=2 driverStatus=RESERVED assignment=driver-fixture-d-w13 tripState=DRIVER_ACCEPTED tripVersion=12 sessionEpoch=2 verification=Unverified seedVerified=false canStart=false canComplete=false canUnable=true start=0 complete=0 unable=0 online=0 offline=0 accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED offerState=none offerReads=0 tracking=Stopped fgs=not_started_by_recovery pinSubmissions=0 destination=DriverTrip(00000000-0000-0000-0000-00000000d013) recordedAt=2026-11-25T03:20:47.470211Z

## Relaunch after force-stop

11-25 10:20:55.422  7740  7740 I W13DriverRecoveryProbe: W13_DRIVER_RECOVERY_PROBE scenario=ACCEPTED role=DRIVER mode=driver_fixture_session (DEBUG-ONLY simulated auth) pid=7740 launch=2 plan=DriverDefault(driverStateValidated=true, assignedTripId=00000000-0000-0000-0000-00000000d013) assigned=00000000-0000-0000-0000-00000000d013 driverReads=1 tripReads=1 ui=Accepted trip=00000000-0000-0000-0000-00000000d013 reservation=reservation-fixture-d-w13 round=2 driverStatus=RESERVED assignment=driver-fixture-d-w13 tripState=DRIVER_ACCEPTED tripVersion=12 sessionEpoch=2 verification=Unverified seedVerified=false canStart=false canComplete=false canUnable=true start=0 complete=0 unable=0 online=0 offline=0 accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED offerState=none offerReads=0 tracking=Stopped fgs=not_started_by_recovery pinSubmissions=0 destination=DriverTrip(00000000-0000-0000-0000-00000000d013) recordedAt=2026-11-25T03:20:55.415775Z

- Cleanup result: PASS
