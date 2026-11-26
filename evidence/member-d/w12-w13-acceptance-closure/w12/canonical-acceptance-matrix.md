# W12 canonical acceptance matrix

Canonical conditions from `docs/01` RHI-022/RHI-029/RHI-030, `docs/00` §W12,
`docs/05A` A-W12-*.

| Condition | D-owned evidence | Status |
|---|---|---|
| Rider sees only the current assignment PIN | No Rider PIN UI; A-W12-M07 missing | TEAM_DEPENDENCY |
| Driver numeric PIN entry, masked, accessible, IME-safe | `PickupPinEntryTest` + real IME test | PASS (component) |
| Wrong PIN does not verify/start | `DriverTripViewModelTest`, `TripStartGuardTest`, `PickupVerificationStatusTest` | PASS (typed outcome) |
| Expired PIN does not verify/start | `TripStartGuardTest`, `PickupVerificationStatusTest` | PASS (typed outcome) |
| Revoked/superseded PIN does not verify/start | Same + existing reassignment invalidation tests | PASS (typed outcome) |
| Replay/duplicate verification returns canonical success | No transport; duplicate dispatch blocked locally | TEAM_DEPENDENCY |
| Start enabled only from current canonical Verified | Client guard + state matrix; server Start still 412 | PASS (client); TEAM_DEPENDENCY (server) |
| Old Driver/reservation/round cannot start | Existing invalidation tests; server checks assignment | PASS (client) |
| Rescue invalidates old PIN | Existing Rescue invalidation tests + backend endpoint | PASS (client); TEAM_DEPENDENCY (server challenge) |
| Clear PIN never persisted/logged | Static audit + real-process privacy checks | PASS (local paths) |
| PIN process destruction | `DRIVER_READY_TO_START` real force-stop (6/6 → 0/6, Verified → Unverified) | PASS (fixture authority) |
| No implicit verify/start after relaunch | Probe counters + ViewModel init | PASS (fixture authority) |
| Authenticated positive Start | Requires A/C challenge + C identity | NOT_PROVEN |

No row marked PASS claims a server verification result.
