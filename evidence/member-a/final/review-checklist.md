# A W12-W16 review checklist

Branch `codex/member-a-w16`, base C W16, measured code commit `1b160a7`, release evidence/tag `0a303c1`, 2026-11-26.
Status vocabulary: **PASS** = retained, reproducible evidence backs the claim.
**PARTIAL** = source/test exists, but a run, artifact or counterpart sign-off is
missing. **OPEN** = not done. A PASS here is never a Core Gate or HA claim.

## Backend W12 - PickupChallenge and hardening

| ID | Item | Status | Evidence | Gap |
| --- | --- | --- | --- | --- |
| RHI-029 | Challenge bound to current assignment, PIN secret at rest | PARTIAL | `backend/src/Services/Trip/Infrastructure/Persistence/TripPickupChallenge.cs`; `Application/PickupPinProtector.cs`; `evidence/member-a/w12-pickup-challenge/README.md` | No DB ciphertext readback artifact, no PIN secrecy scan, no device read |
| RHI-030 | Wrong/expired/replayed/revoked/superseded PIN cannot Start | PARTIAL | `backend/tests/Trip.Tests/Reliability/RescuePickupChallengeReliabilityTests.cs` (executed 2026-11-25); `Integration/PickupChallengeApiTests.cs` (6/6 working tree per `w12-pickup-challenge/core-evidence-audit.md`) | No TRX retained; release evidence is the `1b160a7` suite + retained rehearsal |
| A-W12-01 | Trip/Saga/Outbox spans and logs | OPEN | `backend/src/Services/Trip/Application/TripTelemetry.cs` (metrics only, no span artifact) | No trace/log capture, no correlation-id artifact |
| A-W12-02 | Metrics | PARTIAL | `TripTelemetry.cs`: counters `trip_created_total`, `trip_transition_rejected_total`, `trip_cancelled_total`, `saga_compensation_total`, `rescue_started_total`, `rescue_completed_total`; gauges `saga_active_by_step`, `outbox_pending_count`, `outbox_oldest_pending_age` | No scrape/dashboard output; no PIN/identity tags by code |
| A-W12-03 | Security/authorization regression | PARTIAL | `PickupChallengeApiTests` 6/6 (another Rider 404, Rider/Driver policies, PIN absent from normal snapshot); PIN redaction/scan artifact missing | Not executed at release commit |
| A-W12-04 | Core evidence audit | PARTIAL | `evidence/member-a/w12-pickup-challenge/core-evidence-audit.md` (read-only audit, 2026-11-25) | Audit disclaims Core Gate sign-off; no release-commit re-run |

## Android W13 - rider recovery

| ID | Item | Status | Evidence | Gap |
| --- | --- | --- | --- | --- |
| A-W13-M01 | Rider recovery routing table | PARTIAL | `android/presentation/src/main/java/dev/ridehailing/mobile/presentation/rider/recovery/RiderRecoveryRouting.kt` | `evidence/member-a/w13-rider-recovery/routing-table.md` pending; graph still has one `RiderTrip(tripId)` route |
| A-W13-M02 | Process death: MATCHING | OPEN | `StartupRecoveryCoordinator.kt`; D fixture record only | No A device run |
| A-W13-M03 | Process death: RECOVERING | OPEN | `RiderRecoveryRouting` (Rescue destination) | No A device run; old assignment must not revive |
| A-W13-M04 | Process death: READY_TO_START | OPEN | `PickupPinUiState.pickupPinOrNull()` | No device run; old PIN after Rescue unproven on device |
| A-W13-M05 | Terminal marker clearing | PARTIAL | `RiderRecoveryRouting.isTerminal`; coordinator CAS clear | No retained `process-death-cases.md` |
| A-W13-M06 | Wrong-account recovery | OPEN | - | No test; production Identity external |
| A-W13-M07 | Notification-loss recovery | PARTIAL | Rider home reconciliation/refresh tests in the working tree | No retained W13 execution; live FCM not executed |

## W14 - reliability and rider polish

| ID | Item | Status | Evidence | Gap |
| --- | --- | --- | --- | --- |
| A-W14-01 | Review quorum failure from Trip producer view | PASS (bounded) | `evidence/member-a/w14-rabbit-node-loss/run.json` + README (real `TripOutbox.DispatchOneAsync`, 3-node quorum, node killed mid-dispatch, outcome Unknown -> PENDING, retry same MessageId -> PUBLISHED, 1 delivery/0 dup) | Broker profile only; not whole-system HA |
| A-W14-02 | Re-run Outbox during node loss | PASS (bounded) | Same run: `AttemptCount=2`, `PublishedAt` only after confirmed retry, 0 false SENT rows | Single Trip outbox probe row |
| A-W14-03 | Invariant audit after reconnect/backlog | PARTIAL | `evidence/member-a/w14-rabbit-node-loss/outbox-state.txt`, `broker-cluster.txt` (probe audit: 0 false SENT, survivors 2/3) | No full-service backlog drain/reconnect audit |
| A-W14-M01 | Rider API36 layout/accessibility review | OPEN | `RiderActiveTripScreen.kt` PIN card | No review artifact |
| A-W14-M02 | Predictive-back behavior review | OPEN | - | Not reviewed |
| A-W14-M03 | Unknown/recovering copy audit | OPEN | - | Not reviewed |
| A-W14-M04 | TalkBack/semantics pass | OPEN | `pickupPinContentDescription` (digit-by-digit) | No TalkBack session |
| A-W14-M05 | Rider regression | OPEN | - | Not run |

Note: `docs/05A` §18 defines `A-W14-01..03` only; `A-W14-04/-05` do not exist
and are not claimed.

## W15 - report and freeze

| ID | Item | Status | Evidence | Gap |
| --- | --- | --- | --- | --- |
| A-W15-01 | Feature freeze/dead-path cleanup | PARTIAL | W12-W16 committed on `codex/member-a-*`; no dead-path scan artifact | Complete after evidence commit |
| A-W15-02 | Full A regression from clean environment | PASS | `final/release-verification.md`; `final/rehearsal/local-a-final-20261126-r1-summary.json` (3 rounds, 486 executions, 0 failed, sourceCommit 1b160a7) | Code commit, not release-evidence commit |
| A-W15-03 | Curate evidence manifest | PASS | `final/release-manifest.json` + `.sha256` (generated and verified from a fresh clone) | See manifest for the 41-file set |
| A-W15-04 | Trip FSM report section | PARTIAL | `evidence/member-a/final/report-contribution.md` §1 | Draft; no release-commit numbers |
| A-W15-05 | Idempotency/assignment section | PARTIAL | `report-contribution.md` §2 | Draft |
| A-W15-06 | Transactional Outbox section | PARTIAL | `report-contribution.md` §3 | Draft |
| A-W15-07 | Saga/compensation section | PARTIAL | `report-contribution.md` §4 | Draft |
| A-W15-08 | Ride Rescue section | PARTIAL | `report-contribution.md` §5 | Draft; no 3x demo |
| A-W15-09 | Rider recovery/PIN section | PARTIAL | `report-contribution.md` §7 | Draft; no device proof |
| A-W15-10 | Final diagram/code consistency check | PARTIAL | `report-contribution.md` (metrics/limits aligned 2026-11-25) | Final check after freeze |

## W16 - release rehearsal

| ID | Item | Status | Evidence | Gap |
| --- | --- | --- | --- | --- |
| A-W16-01 | Re-run final evidence on release commit | PASS | `final/release-verification.md`: Trip 403/403, Notification 38/38, rehearsal PASS at `1b160a7` | Evidence commit follows measured code commit |
| A-W16-02 | Rehearse main Rider flow 3x | OPEN | - | Not executed |
| A-W16-03 | Rehearse Ride Rescue 3x | OPEN | - | Not executed |
| A-W16-04 | Rehearse one distributed fault segment | PASS (bounded) | `w14-rabbit-node-loss/run.json` + `Reliability/` 5/5 in rehearsal | Broker-profile scope only |
| A-W16-05 | Rehearse Rider process-death proof | OPEN | - | No device/two-device run |
| A-W16-06 | Oral defense drill with B/C/D | PARTIAL | `evidence/member-a/final/oral-defense.md` (22 answers) | Drill not held |
| A-W16-07 | Final artifact/contribution verification | PASS | `final/release-verification.md`, `final/release-manifest.json`, `oral-defense.md` | Device/Core Gate gates explicit |
| A-W16-08 | Backup/fallback evidence package | OPEN | - | Not assembled |
| A-W16-09 | Final tag/checksum/readme check | PASS | Manifest + sidecar verified from a fresh clone; tag `member-a-w16-release` at the manifest commit | None |

## Cross-check rows (counterpart sign-off)

| Pair | Check | Status | Evidence |
| --- | --- | --- | --- |
| A<->B | One active assignment; Trip does not decide availability | PARTIAL | Trip-side tests executed; joint Driver OCC run absent |
| A<->B | `reservationId` stable on retry/reconciliation | PARTIAL | Trip fence code; B sign-off absent |
| A<->B | Exact release, old Driver action after Rescue fails | PARTIAL | Rescue reliability test executed; no two-service run |
| A<->C | PIN absent from telemetry/signals/analytics | PARTIAL | `TripTelemetry` tags are workflow-only by code; C scan not retained |
| A<->C | Outbox commit+publish; only positive confirm is `PUBLISHED` | PARTIAL | `TripOutbox` + reliability test; no live broker kill |
| A<->C | Duplicate delivery safe; ACK after durable effect | PARTIAL | Same-identity test; Payment-side joint proof not run |
| A<->C | Capture failure after completion is forward recovery | PARTIAL | `TripSagaIntegrationTests` source; live provider not used |
| A<->D | Rider PIN shown, refreshed, cleared after assignment change | PARTIAL | `PickupPinUiState`, `RiderActiveTripScreen`; no device |
| A<->D | Marker is not authority; notification triggers refetch | PARTIAL | Coordinator code; live FCM absent |
| A<->D | Back is not cancel; RECOVERING distinct from MATCHING | OPEN | Copy/navigation review pending |

## Forbidden overclaims

- No "Core Gate green", "whole-system HA", "exactly-once", "live FCM proven",
  "two-device PIN proven", "system-LMK survived", "5/5 final rehearsal" or
  "release ready".
- Do not cite C's RabbitMQ PASS as A producer PASS.
- Do not turn the 2026-11-25 Reliability 5/5 session into a release-commit run;
it has no retained W12 TRX and predates the release evidence commit; the
release-commit proof is the 403-test Trip suite and the 3-round rehearsal at
`1b160a7`, with TRX retained under `final/rehearsal/`.
- No latency/SLO number: none is measured.
