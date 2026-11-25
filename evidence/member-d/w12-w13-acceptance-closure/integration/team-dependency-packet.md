# Cross-team dependency packet (Phase 2)

Audited at D Phase 2 HEAD. No issue, PR, message or backend change was made.
Each row names the canonical owner from `docs/04-team-execution-plan.md`,
`docs/05A`, `docs/05B`, `docs/05C`.

## Member A — Trip / PickupChallenge / Rider workflow

| Field | A-W12-M01/M02: challenge lifecycle and creation |
|---|---|
| Required contract | Durable PickupChallenge bound to `(tripId, matchingRound, reservationId, driverId, assignment version)`, states ACTIVE/VERIFIED/REVOKED/EXPIRED; created only for the current accepted assignment. |
| Current observed implementation | No entity, table, migration, route or service in `backend/src`; `Trip.PickupContextRevokedAt` is only a reserved hook (`Trip.cs:69`, `TripRecord.cs:78`). |
| Missing prerequisite | A-owned model, persistence, issuance on assignment, challenge read for Rider/Driver. |
| Owner | A (with C privacy review). |
| Android integration point | `PickupVerificationState`, Rider PIN display, Driver `PickupPinEntry`; no production transport exists. |
| Executable acceptance scenario | After Accept, Rider reads the current challenge; Driver reads the same challenge identity; a different assignment/round cannot read or use it. |
| Blocking impact | W12 presentation is implemented but authenticated verification/Start cannot be exercised. |

| Field | A-W12-M03/M04/M05: VerifyPickupPin, duplicate success, wrong/expired/revoked/superseded |
|---|---|
| Required contract | `POST /rides/{tripId}/verify-pickup-pin` with `tripId`, `pickupChallengeId`, PIN; actor derived server-side; typed outcomes for wrong/expired/revoked/replay; duplicate current verification returns canonical success. |
| Current observed implementation | Endpoint absent; no request/response schema; Android `RealTripRepository` has no verify call. |
| Missing prerequisite | The full verification handler and its typed error contract. |
| Owner | A (B reviews stale assignment; C reviews privacy). |
| Android integration point | New repository port + `DriverTripViewModel` verification method; explicitly blocked until the contract is real. |
| Executable acceptance scenario | Wrong → no Start; expired → no Start; revoked/superseded → no Start; duplicate verify → same canonical success; old Driver/reservation/round → denied. |
| Blocking impact | D-W12-03/05/11 remain TEAM_DEPENDENCY; no local Verified can substitute. |

| Field | A-W12-M06: StartTrip guard bound to current verification |
|---|---|
| Required contract | Start transitions READY_TO_START → IN_PROGRESS only with the current verified challenge plus current assignment/version/payment. |
| Current observed implementation | `DriverTripEndpoints.cs:75-82` always returns `412 PICKUP_VERIFICATION_REQUIRED`; `AuthorityAsync` states “Production Start has no verified challenge authority” (line 106). |
| Missing prerequisite | Positive Start path after server-side challenge check. |
| Owner | A (B reviews reservation fences). |
| Android integration point | `TripStartGuard` + `DriverTripViewModel.startRide`; server remains final guard. |
| Executable acceptance scenario | Valid current verification → 200 IN_PROGRESS; missing/stale/expired/revoked → 412 with no transition; replay → canonical snapshot. |
| Blocking impact | Authenticated positive Start, W12 exit, W10 G1-Mobile proof. |

| Field | A-W12-M07: Rider PIN display |
|---|---|
| Required contract | Authenticated current challenge read; accessible Rider PIN display; refresh on assignment change; clear on Rescue. |
| Current observed implementation | No Rider PIN UI or challenge fetch in `presentation/src/main` (grep: no PickupChallenge usage on the Rider side). |
| Missing prerequisite | A-owned Rider state plus the challenge read contract. |
| Owner | A. |
| Android integration point | Rider Active Trip screen; D supplies platform/accessibility pattern only. |
| Executable acceptance scenario | Rider sees the current PIN only for the current assignment; Rescue/reassignment clears it; TalkBack reads it without exposing it elsewhere. |
| Blocking impact | D-W12-01; full W12 two-device acceptance. |

| Field | Same-trip Ride Rescue (W11) |
|---|---|
| Required contract | `POST /rides/{tripId}/unable-to-pickup`, same Trip, replacement assignment, old challenge invalidated. |
| Current observed implementation | Backend endpoint exists (`DriverRideEndpoints.cs:19`); Android rescue path implemented and unit/instrumented tested; no authenticated two-device run. |
| Missing prerequisite | Authorized accounts + live services. |
| Owner | A+B joint implementation; D Android. |
| Android integration point | `DriverTripViewModel.confirmUnableToPickup`, `RiderActiveTrip` recovering state. |
| Executable acceptance scenario | Driver A unable → Rider RECOVERING (same trip) → Driver B offer/accept → old PIN cannot start. |
| Blocking impact | W11 exit and two-device evidence. |

## Member B — Driver authority / Matching / Offer

| Field | B-W08-M07: Driver offer contract and Android transport |
|---|---|
| Required contract | Server-authoritative current offer query with expiry, and Accept/Reject commands bound to reservation/round. |
| Current observed implementation | No mobile offer route in the Gateway (only `/rides/**` and `/driver/**`); Android production repository is `UnavailableDriverOfferRepository` (fail-closed); the domain port is query-only. |
| Missing prerequisite | Offer query wire schema + accept/reject commands + expiry field. |
| Owner | B. |
| Android integration point | `DriverOfferRepository`, `DriverOfferViewModel`, `DriverOfferScreen`. |
| Executable acceptance scenario | Current offer query returns identity/expiry; expired offer cannot Accept; duplicate Accept is idempotent; stale accept is rejected. |
| Blocking impact | D-W13-05A minted a fixture query-only proof only; W06 M0 and real Driver offer flow blocked. |

| Field | Assignment/reservation/round snapshots and stale rejection |
|---|---|
| Required contract | Trip/Driver reads carry exact current assignment, reservation and matching round; stale command → 409. |
| Current observed implementation | Present: `DriverState`/`TripSnapshot`, backend `STALE_ASSIGNMENT` (`DriverTripEndpoints.cs:60-73`), Android conflict mapping. |
| Missing prerequisite | Authenticated proof. |
| Owner | B. |
| Android integration point | `DriverTripViewModel` assignment binding; `TripStartGuard`. |
| Executable acceptance scenario | Old Driver/reservation/round + current challenge → denied; superseded assignment shows `Superseded`, no Start. |
| Blocking impact | Authenticated driver regression; W13 authenticated acceptance. |

| Field | Driver recovery authority |
|---|---|
| Required contract | Authenticated Driver state read exposing current trip/reservation without granting business authority. |
| Current observed implementation | Domain/repository read implemented; Phase 2 fixture probe proves the Android recovery path; no live-backend run. |
| Missing prerequisite | Live authenticated session + services. |
| Owner | B (contract) + C (identity). |
| Android integration point | `StartupRecoveryCoordinator.resolveDriver`, `DriverTripViewModel`. |
| Executable acceptance scenario | Force-stop Driver IN_PROGRESS → relaunch → DriverState currentTripId → Trip refetch → same trip, zero Start/Complete replay. |
| Blocking impact | W13 authenticated acceptance and M2. |

## Member C — Identity, trust, notification, payment projection

| Field | Identity/auth session |
|---|---|
| Required contract | Authoritative Rider/Driver authentication and session/role expiry feeding `SessionProvider`. |
| Current observed implementation | `DefaultSessionProvider` returns `Unauthenticated`; no login service client. |
| Missing prerequisite | C-owned Identity baseline and mobile wiring. |
| Owner | C (Week 3 Identity/security baseline). |
| Android integration point | `SessionProvider`, auth screens, role graphs. |
| Executable acceptance scenario | Login as Rider/Driver; role-correct graph; logout clears session and recovery pointers; expired session fails closed. |
| Blocking impact | Every authenticated acceptance (W06, W10, W11, W12, W13), R8 authenticated runtime, real two-device E2E. |

| Field | C-W11-M01: FCM notification adapter |
|---|---|
| Required contract | Notification signal only; payload contains no PIN/token/authority; app refetches canonical state. |
| Current observed implementation | No `FirebaseMessagingService` or notification intake in the Android app. |
| Missing prerequisite | C backend send + D client intake contract (C+D). |
| Owner | C (backend path) + D (client). |
| Android integration point | Future notification intake → canonical refetch. |
| Executable acceptance scenario | Duplicate/stale notification → one canonical refetch, no mutation, no PIN in payload. |
| Blocking impact | D-W08/W12-09 notification privacy proof; W12/W13 notification-driven recovery. |

| Field | Pickup-PIN privacy review (A-W12-M08) |
|---|---|
| Required contract | PIN absent from FCM, logs, traces, analytics, screenshots; constant-time comparison/rate limiting server-side. |
| Current observed implementation | Android static/runtime audit PASS (see `w12/privacy-audit.md`); server-side challenge/privacy does not exist. |
| Missing prerequisite | A/C challenge implementation to review. |
| Owner | C with A. |
| Executable acceptance scenario | Search live logs/notifications/traces for a synthetic PIN → absent. |
| Blocking impact | W12-09 server-side closure. |

| Field | Payment/receipt projection |
|---|---|
| Required contract | Safe server-owned payment status displayed without rolling back completion. |
| Current observed implementation | Implemented and tested in `DriverTripScreen` (`PaymentReceiptState`); backend snapshot projects CAPTURED/PENDING/REVIEW/UNAVAILABLE. |
| Missing prerequisite | Authenticated live payment run. |
| Owner | C. |
| Executable acceptance scenario | Complete → payment pending/captured/review renders correctly; failure does not reopen the ride. |
| Blocking impact | W10/W12 authenticated regression only. |

## Consolidated blocker

The single highest-leverage missing prerequisite is C's authenticated Identity
session plus A's PickupChallenge service. Until both exist, D can only produce
fixture-authority process/platform proofs, not canonical two-device acceptance.
