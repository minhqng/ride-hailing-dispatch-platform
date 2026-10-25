# D-W09-09 process-kill proof - 20261025-122224

- Device API: 36
- Package: dev.ridehailing.mobile
- Probe component: dev.ridehailing.mobile/.debug.ProcessKillRecoveryProbeActivity
- Session mode for recovery: DEBUG-ONLY fixture Rider session
- Backend: local SharedPreferences fixture (NOT a live backend)
- Kill method: db shell am force-stop dev.ridehailing.mobile (explicit force-stop, not system LMK)
- Before PID: 6587
- Stopped PID after force-stop: (empty)
- After PID: 6656
- Marker before: 00000000-0000-0000-0000-00000000c0de
- Marker after: 00000000-0000-0000-0000-00000000c0de
- Fixture pre-state: 00000000-0000-0000-0000-00000000c0de / IN_PROGRESS
- Canonical refetched Trip: 00000000-0000-0000-0000-00000000c0de
- Recovered plan: RiderActiveTrip(tripId=00000000-0000-0000-0000-00000000c0de)
- CreateRide calls: 0
- CancelRide calls: 0
- Production-session plan: RequireAuthentication (Identity fail-closed)

## Seed launch

10-25 12:22:29.236  6587  6587 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=fixture_session (DEBUG-ONLY simulated auth) pid=6587 launch=1 session=Authenticated(role=RIDER) markerBefore=00000000-0000-0000-0000-00000000c0de markerAfter=00000000-0000-0000-0000-00000000c0de plan=RiderActiveTrip(tripId=00000000-0000-0000-0000-00000000c0de) canonical=00000000-0000-0000-0000-00000000c0de fixture=00000000-0000-0000-0000-00000000c0de state=IN_PROGRESS creates=0 cancels=0 recordedAt=2026-10-25T05:22:29.189220Z

## Relaunch after force-stop

10-25 12:22:39.825  6656  6656 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=fixture_session (DEBUG-ONLY simulated auth) pid=6656 launch=2 session=Authenticated(role=RIDER) markerBefore=00000000-0000-0000-0000-00000000c0de markerAfter=00000000-0000-0000-0000-00000000c0de plan=RiderActiveTrip(tripId=00000000-0000-0000-0000-00000000c0de) canonical=00000000-0000-0000-0000-00000000c0de fixture=00000000-0000-0000-0000-00000000c0de state=IN_PROGRESS creates=0 cancels=0 recordedAt=2026-10-25T05:22:39.690622Z

## Production-session launch

10-25 12:22:50.812  6734  6734 I W09ProcessKillProbe: W09_PROCESS_KILL_PROBE mode=production_session (fail-closed) pid=6734 launch=3 session=Unauthenticated markerBefore=00000000-0000-0000-0000-00000000c0de markerAfter=00000000-0000-0000-0000-00000000c0de plan=RequireAuthentication canonical=null fixture=00000000-0000-0000-0000-00000000c0de state=IN_PROGRESS creates=0 cancels=0 recordedAt=2026-10-25T05:22:50.744575Z

## Interpretation

DataStore survived the force-stop, the relaunch used a different PID, the
canonical refetch still resolved the same Trip, and no business mutation was
issued. This is force-stop durability, not a system-LMK proof, and the fixture
session is not production authentication. See the W09 evidence document for
the exact limitation statement.
