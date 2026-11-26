# B-W12-M02 PickupChallenge Review

```text
B_W12_PICKUP_REVIEW:
BLOCKED_BY_A_C_IMPLEMENTATION
```

## Observed current implementation (origin/main `f32aa6b1`)

- `Trip/DriverTripEndpoints.cs` Start branch validates `READY_TO_START`,
  payment authorization, current assignment (`driverId`, `reservationId`,
  `matchingRound`) and Driver `RESERVED` status, then unconditionally returns
  `412 PICKUP_VERIFICATION_REQUIRED`. There is no challenge request/verify API,
  no challenge table, no server-owned PIN verification and no positive Start
  path.
- `Trip.Domain.Trip` documents the W12 dependency: current PickupChallenge is
  not checked because it does not exist; `PickupContextRevokedAt` is only a
  revocation hook reserved for W12.
- `TripRecord` persists `PickupContextRevokedAt`; no challenge identity/PIN
  fields exist.
- A/C own the server-side PickupChallenge. B owns the Driver/reservation safety
  review and must not implement a second PIN verification service.

## Required contract checklist for A/C

1. Challenge identity is server-issued and bound to the exact current
   `(tripId, matchingRound, reservationId, driverId, trip assignment version)`;
   no client-supplied identity may choose it.
2. Challenge state is durable, single-use and has an expiry; a verified
   challenge is bound to the current assignment and cannot be replayed for a
   later round/reservation.
3. Verification is server-owned: no hardcoded PIN, no `pickupVerified=true`
   shortcut, no test-only public endpoint, no Rider/Driver identity bypass.
4. Revocation/supersession: rescue, reassignment or a new round revokes the old
   challenge; a revoked/superseded challenge cannot authorize Start.
5. Start is fail-closed: missing/invalid/expired/revoked → `412
   PICKUP_VERIFICATION_REQUIRED`; only a current, verified challenge plus
   current assignment/version may transition `READY_TO_START → IN_PROGRESS`.
6. The Start transaction re-checks the exact current assignment and challenge
   (no TOCTOU between verification and Start).
7. PINs/verification secrets are never logged, never returned to the Rider and
   compared in constant time; verification attempts are rate-limited.
8. Idempotent Start replay for the same operation returns the existing
   snapshot; it never performs a second transition.

## Adversarial tests B requires before signing off

```text
old DriverId + current challenge                 -> denied
old ReservationId + current challenge            -> denied
old MatchingRound + current challenge            -> denied
revoked/superseded challenge                     -> 412, no transition
rescue issues replacement; old challenge reused  -> denied, replacement only
challenge for another Trip/Driver                -> denied
expired challenge                                -> 412
concurrent verify + Start / concurrent Starts    -> exactly one transition, no duplicate
replay Start after success                       -> replay, no second transition
missing challenge field / malformed API body     -> 412 or 400, never success
PIN brute-force attempts                         -> bounded, no timing oracle
PIN/secret in logs or response                   -> absent
```

## B-side residual work

Once A/C deliver the challenge, B will review the Driver/reservation fences:
old Driver/Reservation/Round cannot satisfy the current assignment; rescue
cannot reactivate old pickup authority; revocation is durable and checked
inside the Start path. No B implementation is claimed before that delivery.
