# Updated cross-team dependency packet (after repair)

Canonical ownership re-checked in `docs/04-team-execution-plan.md`, `docs/05A`, `docs/05B`, `docs/05C`, `docs/05D`. This supersedes the D-side status rows of the Phase 2 packet; the detailed contract text of `w12-w13-acceptance-closure/integration/team-dependency-packet.md` remains valid.

## D (Android/platform) — current status

| Obligation | Status |
|---|---|
| Android Accept transport against the verified server contract | Implemented + tested; production action fail-closed until Offer/session authority exists ([transport](accept-transport-proof.md)) |
| Client-side command lifecycle (identity, fencing, UNKNOWN reconciliation) | Implemented + tested ([identity](accept-identity-and-reconciliation.md)) |
| Recovery oracle + actual navigation proofs | Repaired and executed ([positive](recovery-positive-scenarios.md), [controls](recovery-negative-controls.md)) |
| Android permission/session/FGS tests | Executed on device ([permission](permission-permanent-denial.md), [session](session-switch-fgs-proof.md), [background FGS](background-fgs-policy.md)) |
| Manual TalkBack (Rider/Driver) | Pending human acceptance ([manual](remaining-manual-acceptance.md)) |
| Notification intake (Driver Offer refetch) | Contract not yet established; no `FirebaseMessagingService` exists. Precise remaining scope below — not started to avoid an unreviewed FCM integration |

### Remaining W08/notification-client scope (precise, not started)

When C publishes the FCM signal contract (message data schema, collapse key, dedup/idempotency and privacy rules), D's bounded task is:

1. Add a `FirebaseMessagingService` intake that treats the push strictly as a signal: validate the payload shape, discard unknown types, never mutate Trip/Driver state.
2. Trigger `DriverOfferRepository.getCurrentOffer()`/StartupRecovery refetch; no navigation authority from the push.
3. Deduplicate by message identity + collapse key; no PIN or coordinates in logs/notifications.
4. Tests: duplicate delivery ⇒ one refetch per logical signal; malformed/absent payload ⇒ refetch only, no state change; background/killed process ⇒ recovery path only.
5. Requires C's backend send path and FCM project configuration; without them the intake cannot be executed end-to-end and remains blocked.

## A — unchanged blockers (verified absent)

- PickupChallenge model/issuance/read; canonical VerifyPickupPin; positive StartTrip after verification; Rider PIN display and Trip authority. No server implementation exists (`backend/src`); Start always returns `412 PICKUP_VERIFICATION_REQUIRED`.

## B — unchanged blockers

- Backend current Offer query (fields: current trip, reservation, matching round, Driver version, session-bound context), Reject command, Offer expiry/current authority, Driver/Matching authority review. Without them D's Accept action stays fail-closed by design.

## C — unchanged blockers

- Identity/authenticated session provisioning verified against canonical ownership (Android currently has no production credential provider; `NoOpRequestCredentialProvider` by default), notification/FCM contracts, payment/runtime integration, privacy review of notification payloads.

## Cross-team truth

- The Android Accept adapter is no longer a “missing implementation”; it is integrated and cannot be enabled end-to-end without B (Offer context) and C (authenticated credential).
- No fake Offer, Reject or expiry transport was created.
