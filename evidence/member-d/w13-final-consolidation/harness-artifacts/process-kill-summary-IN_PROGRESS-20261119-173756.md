# D-W09-09 process-kill proof, scenario IN_PROGRESS - 20261119-173756

- Device API: 36
- ADB serial: emulator-5554
- Package: dev.ridehailing.mobile
- Probe component: dev.ridehailing.mobile/.debug.ProcessKillRecoveryProbeActivity
- Scenario: IN_PROGRESS
- Session mode for recovery: DEBUG-ONLY fixture Rider session
- Backend: local SharedPreferences fixture (NOT a live backend)
- Kill method: adb shell am force-stop dev.ridehailing.mobile (explicit force-stop, not system LMK)
- Before PID: 29171 (PID_FOUND: pidof exit 0; pids: 29171)
- Stop observation: NOT_RUNNING (PID_NOT_FOUND: pidof exit 1, empty stdout/stderr, transport healthy before and after query)
- After PID: 29248 (PID_FOUND: pidof exit 0; pids: 29248)
- Marker before: 00000000-0000-0000-0000-00000000c0de
- Marker after: 00000000-0000-0000-0000-00000000c0de
- Fixture pre-state: 00000000-0000-0000-0000-00000000c0de / IN_PROGRESS
- Canonical refetched Trip: 00000000-0000-0000-0000-00000000c0de
- State served by the canonical refetch: IN_PROGRESS (asserted from what the fixture repository returned)
- Recovered plan: RiderActiveTrip(tripId=00000000-0000-0000-0000-00000000c0de)
- CreateRide calls: 0
- CancelRide calls: 0
- Install verification: pm path on emulator-5554 confirmed the debug APK on the selected device before the run
- Production-session plan: RequireAuthentication (Identity fail-closed)
- Production-session canonical fetch: none (fail-closed short-circuits before any repository)

## Seed launch

11-19 17:37:21.146 29171 29171 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=fixture_session (DEBUG-ONLY simulated auth) pid=29171 launch=1 session=Authenticated(role=RIDER) markerBefore=00000000-0000-0000-0000-00000000c0de markerAfter=00000000-0000-0000-0000-00000000c0de plan=RiderActiveTrip(tripId=00000000-0000-0000-0000-00000000c0de) canonical=00000000-0000-0000-0000-00000000c0de fixture=00000000-0000-0000-0000-00000000c0de driverId=null driverState=null served=null driverReads=0 epoch=null tracking=null fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=IN_PROGRESS refetched=IN_PROGRESS creates=0 cancels=0 recordedAt=2026-11-19T10:37:21.001005Z

## Relaunch after force-stop

11-19 17:37:38.928 29248 29248 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=fixture_session (DEBUG-ONLY simulated auth) pid=29248 launch=2 session=Authenticated(role=RIDER) markerBefore=00000000-0000-0000-0000-00000000c0de markerAfter=00000000-0000-0000-0000-00000000c0de plan=RiderActiveTrip(tripId=00000000-0000-0000-0000-00000000c0de) canonical=00000000-0000-0000-0000-00000000c0de fixture=00000000-0000-0000-0000-00000000c0de driverId=null driverState=null served=null driverReads=0 epoch=null tracking=null fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=IN_PROGRESS refetched=IN_PROGRESS creates=0 cancels=0 recordedAt=2026-11-19T10:37:38.618948Z

## Production-session launch

11-19 17:37:57.684 29313 29313 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=production_session (fail-closed) pid=29313 launch=3 session=Unauthenticated markerBefore=00000000-0000-0000-0000-00000000c0de markerAfter=00000000-0000-0000-0000-00000000c0de plan=RequireAuthentication canonical=null fixture=00000000-0000-0000-0000-00000000c0de driverId=null driverState=null served=null driverReads=0 epoch=null tracking=null fgs=false fgsFailure=null lastSample=false goOnline=0 goOffline=0 state=IN_PROGRESS refetched=null creates=0 cancels=0 recordedAt=2026-11-19T10:37:57.545374Z

## Interpretation

DataStore survived the force-stop, the relaunch used a different PID, the
canonical refetch still resolved the same Trip in state IN_PROGRESS, and no
business mutation was issued. PID absence after force-stop was established
only as NOT_RUNNING (confirmed pidof no-process outcome with online
transport) -- never from a timeout, transport error or malformed response.
This is force-stop durability, not a system-LMK proof, and the fixture
session is not production authentication. A MATCHING fixture state proves
app-side recovery only (server matching lifecycle is a Member A dependency);
a RECOVERING fixture state proves no rescue signature and fabricates none.
See the W13 rider-recovery evidence document for the exact limitation
statement.

- Cleanup result: PASS
