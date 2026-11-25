# D-W13 Driver process-death proof, scenario DRIVER_OFFER_UNAVAILABLE - 20261125-102447

- Device API: 36
- ADB serial: emulator-5556
- DEVICE_MODEL: sdk_gphone64_x86_64
- WM_SIZE: Physical size: 1080x1920
Override size: 1920x720
- Package: dev.ridehailing.mobile
- Probe component: dev.ridehailing.mobile/.debug.DriverRecoveryProbeActivity
- Probe scenario: OFFER_UNAVAILABLE
- AUTHORITY_FIXTURE: FixtureTripRepository + FixtureDriverRepository + DEBUG-ONLY simulated DRIVER session
- AUTHENTICATED_BACKEND_AUTHORITY: NO
- ACTIVITY_RECREATION: NO
- PROCESS_FORCE_STOP: YES
- SYSTEM_LMK: NOT_PROVEN
- FIXTURE_AUTHORITY: YES
- Kill method: adb shell am force-stop dev.ridehailing.mobile
- PID_BEFORE: 9517
- PID_AFTER_TERMINATION: NOT_RUNNING
- PID_AFTER_RELAUNCH: 9587
- SESSION_ROLE: DRIVER
- TRIP_ID: NOT_APPLICABLE
- RESERVATION_ID: NOT_APPLICABLE
- MATCHING_ROUND: NOT_APPLICABLE
- RECOVERY_MARKER: DriverState.currentTripId (persisted fixture); recovered assignment = none
- CANONICAL_POST_REFETCH: driverReads=1 tripReads=0 ui=Error
- PICKUP_VERIFICATION_STATE: none
- LOCAL_TRACKING_STATE: NOT_APPLICABLE
- OS_FGS_STATE: FGS_ABSENT_VERIFIED (bounded package-scoped dumpsys, no location ServiceRecord)
- START_COUNT / COMPLETE_COUNT / UNABLE_COUNT: 0 / 0 / 0 (fixture-backed counters; recovery issued none)
- GO_ONLINE_COUNT / GO_OFFLINE_COUNT: 0 / 0
- ACCEPT_COUNT / REJECT_COUNT: NOT_INSTRUMENTED_OFFER_WIRE (the production Offer port is query-only)
- OFFER_EXPIRY: NOT_IN_PORT (DriverOfferRef carries no expiry field; no local expiration is invented)
- NEGATIVE_CONTROL: offer_unavailable_never_no_offer
- LOCAL_RECOVERY_PROOF: PASS
- LIVE_BACKEND_ACCEPT_E2E: WAITING_TEAM_DEPENDENCY
- Limitation: fixture authority; not a system-LMK proof; not an authenticated backend E2E.

## Seed launch

11-25 10:24:49.844  9517  9517 I W13DriverRecoveryProbe: W13_DRIVER_RECOVERY_PROBE scenario=OFFER_UNAVAILABLE role=DRIVER mode=driver_fixture_session (DEBUG-ONLY simulated auth) pid=9517 launch=1 plan=DriverDefault(driverStateValidated=true, assignedTripId=null) assigned=none driverReads=1 tripReads=0 ui=Error trip=none reservation=none round=2 driverStatus=AVAILABLE assignment=none tripState=none tripVersion=none sessionEpoch=2 verification=none seedVerified=false canStart=false canComplete=false canUnable=false start=0 complete=0 unable=0 online=0 offline=0 accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED offerState=Error offerReads=1 tracking=none fgs=none pinSubmissions=0 destination=DriverHome recordedAt=2026-11-25T03:24:49.791878Z

## Relaunch after force-stop

11-25 10:24:59.796  9587  9587 I W13DriverRecoveryProbe: W13_DRIVER_RECOVERY_PROBE scenario=OFFER_UNAVAILABLE role=DRIVER mode=driver_fixture_session (DEBUG-ONLY simulated auth) pid=9587 launch=2 plan=DriverDefault(driverStateValidated=true, assignedTripId=null) assigned=none driverReads=1 tripReads=0 ui=Error trip=none reservation=none round=2 driverStatus=AVAILABLE assignment=none tripState=none tripVersion=none sessionEpoch=2 verification=none seedVerified=false canStart=false canComplete=false canUnable=false start=0 complete=0 unable=0 online=0 offline=0 accept=NOT_INSTRUMENTED reject=NOT_INSTRUMENTED offerState=Error offerReads=1 tracking=none fgs=none pinSubmissions=0 destination=DriverHome recordedAt=2026-11-25T03:24:59.788818Z

- Cleanup result: PASS
