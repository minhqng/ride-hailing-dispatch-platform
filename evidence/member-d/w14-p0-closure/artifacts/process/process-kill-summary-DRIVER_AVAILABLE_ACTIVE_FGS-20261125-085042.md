# D-W13-04 driver-AVAILABLE ACTIVE-FGS boundary proof, scenario DRIVER_AVAILABLE_ACTIVE_FGS - 20261125-085042

- Device API: 36
- ADB serial: emulator-5554
- DEVICE_MODEL: sdk_gphone64_x86_64
- WM_SIZE: Physical size: 1080x1920
- Package: dev.ridehailing.mobile
- Probe component: dev.ridehailing.mobile/.debug.ProcessKillRecoveryProbeActivity
- Scenario: DRIVER_AVAILABLE_ACTIVE_FGS (driver AVAILABLE with an ACTIVE location FGS before force-stop)
- AUTHORITY_FIXTURE: FixtureDriverRepository + FixtureDriverSessionProvider (DEBUG-ONLY)
- CANONICAL_PRE_STATE: DriverStatus.AVAILABLE, version=1
- DRIVER_ID: driver-fixture-d-w13-04
- TRIP_ID: NOT_APPLICABLE
- RESERVATION_ID: NOT_APPLICABLE
- MATCHING_ROUND: NOT_APPLICABLE
- SESSION_EPOCH: 1
- RECOVERY_MARKER: driver fixture seed keys (SharedPreferences) re-reported in launch 2 (driverState=AVAILABLE); rider activeTripId DataStore pointer = null, NOT_APPLICABLE for D-W13-04
- PID_BEFORE: 4112
- PID_AFTER_TERMINATION: NOT_RUNNING
- PID_AFTER_RELAUNCH: 4201
- PRE_KILL_LOCAL_TRACKING: coordinator Running with a consumed fixture sample (receipt: fgs=true fgsFailure=null lastSample=true)
- PRE_KILL_OS_FGS_STATE: FGS_PRESENT (bounded package-scoped dumpsys, header-validated; target ServiceRecord isForeground=true with location FGS type)
- CANONICAL_POST_REFETCH: DriverDefault(driverStateValidated=True, assignedTripId=null); driverReads=1 in the new process
- PICKUP_VERIFICATION_STATE: NOT_APPLICABLE
- LOCAL_TRACKING_STATE_POST_RELAUNCH: Stopped (fresh process-local coordinator; capture not requested; receipt: fgs=false lastSample=false)
- OS_FGS_STATE_POST_RELAUNCH: FGS_ABSENT_VERIFIED (bounded package-scoped dumpsys, exit 0, header-validated; no location ServiceRecord)
- GO_ONLINE_COUNT / GO_OFFLINE_COUNT: 0 (fixture-backed counters)
- ACCEPT_COUNT / START_COUNT / COMPLETE_COUNT: NOT_INSTRUMENTED_OFFER_WIRE (fail-closed; no command path exists in this scenario)
- Kill method: adb shell am force-stop dev.ridehailing.mobile (with an ACTIVE location FGS)
- LOCAL_QUERY/RECOVERY_PROOF: PASS
- LIVE_BACKEND_ACCEPT_E2E: WAITING_TEAM_DEPENDENCY
- Limitation: NOT a system-LMK proof; NOT an authenticated live-backend E2E; the pre-kill tracking session is a DEBUG-ONLY fixture session, not production tracking.
- Pre-kill dumpsys capture: fgs-dump-prekill-DRIVER_AVAILABLE_ACTIVE_FGS-20261125-085042.txt
- Post-relaunch dumpsys capture: fgs-dump-after-relaunch-DRIVER_AVAILABLE_ACTIVE_FGS-20261125-085042.txt

## Pre-kill seed launch (tracking + foreground service active)

11-25 08:50:45.527  4112  4112 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=driver_session (DEBUG-ONLY simulated driver auth) pid=4112 launch=1 session=Authenticated(role=DRIVER) markerBefore=null markerAfter=null plan=DriverDefault(driverStateValidated=true, assignedTripId=null) canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1 tracking=Running(sessionId=a1ef0aa3-593e-4eeb-a6d3-e6b2fa9128ff, startedAt=1795571445310) fgs=true fgsFailure=null lastSample=true goOnline=0 goOffline=0 state=IN_PROGRESS refetched=null creates=0 cancels=0 recordedAt=2026-11-25T01:50:45.523313Z

## Relaunch after force-stop (fresh process, capture not requested)

11-25 08:50:52.990  4201  4201 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=driver_session (DEBUG-ONLY simulated driver auth) pid=4201 launch=2 session=Authenticated(role=DRIVER) markerBefore=null markerAfter=null plan=DriverDefault(driverStateValidated=true, assignedTripId=null) canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=AVAILABLE driverReads=1 epoch=1 tracking=Stopped fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=IN_PROGRESS refetched=null creates=0 cancels=0 recordedAt=2026-11-25T01:50:52.979694Z

## Production-session launch

11-25 08:50:58.802  4265  4265 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=production_session (fail-closed) pid=4265 launch=3 session=Unauthenticated markerBefore=null markerAfter=null plan=RequireAuthentication canonical=null fixture=null driverId=driver-fixture-d-w13-04 driverState=AVAILABLE served=null driverReads=0 epoch=1 tracking=Stopped fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=IN_PROGRESS refetched=null creates=0 cancels=0 recordedAt=2026-11-25T01:50:58.793410Z


- Cleanup result: PASS
