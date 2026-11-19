# D-W13-04 driver-AVAILABLE process-death proof, scenario DRIVER_AVAILABLE - 20261119-174023

- Device API: 36
- ADB serial: emulator-5554
- DEVICE_MODEL: sdk_gphone64_x86_64
- WM_SIZE: Physical size: 2560x1600
- Package: dev.ridehailing.mobile
- Probe component: dev.ridehailing.mobile/.debug.ProcessKillRecoveryProbeActivity
- Scenario: DRIVER_AVAILABLE (driver AVAILABLE process death)
- AUTHORITY_FIXTURE: FixtureDriverRepository + FixtureDriverSessionProvider (DEBUG-ONLY)
- CANONICAL_PRE_STATE: DriverStatus.AVAILABLE, version=1
- DRIVER_ID: driver-fixture-d-w13-04
- TRIP_ID: NOT_APPLICABLE
- RESERVATION_ID: NOT_APPLICABLE
- MATCHING_ROUND: NOT_APPLICABLE
- SESSION_EPOCH: 1
- RECOVERY_MARKER: driver fixture seed keys (SharedPreferences) survived force-stop and relaunch (driverState=AVAILABLE re-reported from persisted keys in launch 2); rider DataStore activeTripId pointer = null, NOT_APPLICABLE for D-W13-04
- PID_BEFORE: 29909
- PID_AFTER_TERMINATION: NOT_RUNNING
- PID_AFTER_RELAUNCH: 29973
- CANONICAL_POST_REFETCH: DriverDefault(driverStateValidated=True, assignedTripId=null)
- PICKUP_VERIFICATION_STATE: NOT_APPLICABLE
- LOCAL_TRACKING_STATE: Stopped (relaunched fresh coordinator; capture never requested)
- OS_FGS_STATE: FGS_ABSENT_VERIFIED (bounded package-scoped dumpsys, exit 0, header-validated; no location ServiceRecord)
- GO_ONLINE_COUNT / GO_OFFLINE_COUNT: 0 (fixture-backed counters)
- ACCEPT_COUNT / START_COUNT / COMPLETE_COUNT: NOT_INSTRUMENTED_OFFER_WIRE (fail-closed; no command path exists in this scenario)
- Kill method: adb shell am force-stop dev.ridehailing.mobile
- LOCAL_QUERY/RECOVERY_PROOF: PASS
- LIVE_BACKEND_ACCEPT_E2E: WAITING_TEAM_DEPENDENCY
- Limitation: NOT a system-LMK proof; NOT an authenticated live-backend E2E.

## Seed launch

11-19 17:39:45.921 29909 29909 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=driver_session (DEBUG-ONLY simulated driver auth) pid=29909 launch=1 session=Authenticated(role=DRIVER) markerBefore=null markerAfter=null plan=DriverDefault(driverStateValidated=true, assignedTripId=null) canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1 tracking=Stopped fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=IN_PROGRESS refetched=null creates=0 cancels=0 recordedAt=2026-11-19T10:39:45.865913Z

## Relaunch after force-stop

11-19 17:39:55.311 29973 29973 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=driver_session (DEBUG-ONLY simulated driver auth) pid=29973 launch=2 session=Authenticated(role=DRIVER) markerBefore=null markerAfter=null plan=DriverDefault(driverStateValidated=true, assignedTripId=null) canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1 tracking=Stopped fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=IN_PROGRESS refetched=null creates=0 cancels=0 recordedAt=2026-11-19T10:39:55.267831Z

## Production-session launch

11-19 17:40:03.583 30035 30035 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=production_session (fail-closed) pid=30035 launch=3 session=Unauthenticated markerBefore=null markerAfter=null plan=RequireAuthentication canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=null driverReads=0 epoch=1 tracking=Stopped fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=IN_PROGRESS refetched=null creates=0 cancels=0 recordedAt=2026-11-19T10:40:03.542634Z

- Cleanup result: PASS
