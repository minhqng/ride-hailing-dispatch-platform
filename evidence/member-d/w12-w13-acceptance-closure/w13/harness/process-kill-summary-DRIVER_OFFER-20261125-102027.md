# D-W13 Driver process-death proof, scenario DRIVER_OFFER - 20261125-102027

- Device API: 36
- ADB serial: emulator-5556
- DEVICE_MODEL: sdk_gphone64_x86_64
- WM_SIZE: Physical size: 1080x1920
Override size: 1920x720
- Package: dev.ridehailing.mobile
- Probe component: dev.ridehailing.mobile/.debug.DriverRecoveryProbeActivity
- Probe scenario: OFFER
- AUTHORITY_FIXTURE: FixtureTripRepository + FixtureDriverRepository + DEBUG-ONLY simulated DRIVER session
- AUTHENTICATED_BACKEND_AUTHORITY: NO
- ACTIVITY_RECREATION: NO
- PROCESS_FORCE_STOP: YES
- SYSTEM_LMK: NOT_PROVEN
- FIXTURE_AUTHORITY: YES
- Kill method: adb shell am force-stop dev.ridehailing.mobile
- PID_BEFORE: 7490
- PID_AFTER_TERMINATION: NOT_RUNNING
- PID_AFTER_RELAUNCH: 7552
- SESSION_ROLE: DRIVER
- TRIP_ID: NOT_APPLICABLE
- RESERVATION_ID: NOT_APPLICABLE
- MATCHING_ROUND: NOT_APPLICABLE
- RECOVERY_MARKER: DriverState.currentTripId (persisted fixture); recovered assignment = none
- CANONICAL_POST_REFETCH: driverReads=1 tripReads=0 ui=OfferReady
- PICKUP_VERIFICATION_STATE: none
- LOCAL_TRACKING_STATE: NOT_APPLICABLE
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

11-25 10:20:28.987  7490  7490 I W13DriverRecoveryProbe: W13_DRIVER_RECOVERY_PROBE scenario=OFFER role=DRIVER mode=driver_fixture_session (DEBUG-ONLY simulated auth) pid=7490 launch=1 plan=DriverDefault(driverStateValidated=true, assignedTripId=null) assigned=none driverReads=1 tripReads=0 ui=OfferReady trip=none reservation=none round=2 driverStatus=AVAILABLE assignment=none tripState=none tripVersion=none sessionEpoch=2 verification=none seedVerified=false canStart=false canComplete=false canUnable=false start=0 complete=0 unable=0 online=0 offline=0 accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED offerState=OfferReady offerReads=1 tracking=none fgs=none pinSubmissions=0 destination=DriverHome recordedAt=2026-11-25T03:20:28.982276Z

## Relaunch after force-stop

11-25 10:20:36.897  7552  7552 I W13DriverRecoveryProbe: W13_DRIVER_RECOVERY_PROBE scenario=OFFER role=DRIVER mode=driver_fixture_session (DEBUG-ONLY simulated auth) pid=7552 launch=2 plan=DriverDefault(driverStateValidated=true, assignedTripId=null) assigned=none driverReads=1 tripReads=0 ui=OfferReady trip=none reservation=none round=2 driverStatus=AVAILABLE assignment=none tripState=none tripVersion=none sessionEpoch=2 verification=none seedVerified=false canStart=false canComplete=false canUnable=false start=0 complete=0 unable=0 online=0 offline=0 accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED offerState=OfferReady offerReads=1 tracking=none fgs=none pinSubmissions=0 destination=DriverHome recordedAt=2026-11-25T03:20:36.890482Z

- Cleanup result: PASS
