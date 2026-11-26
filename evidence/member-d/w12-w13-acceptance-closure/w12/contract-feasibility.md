# W12 PickupChallenge feasibility audit

Audited source: `feature/D-W12-W13-acceptance-closure` at
`ac6456ecb60cf2d10b3f7dff4cb9579faa0e0148` (tree
`ba1066cf09b2f085663e0ef6437e2616efcb3d6a`), equal to reviewed W14 HEAD.
Remote `main` at audit time: `f32aa6b14c441650242d603b039bf1f096861bd8`
(tree `9f22c1a44f93c88e1dfc4bd755be74ee2a53188d`).

## Observed backend surface

| Item | Observed | Evidence |
|---|---|---|
| Driver trip reads | `GET /driver/rides/active`, `GET /driver/rides/{tripId}` | `backend/src/Services/Trip/Api/DriverTripEndpoints.cs:18-19`, blob `2c97201687745119ec0ae9dd35a8426f868d02f7` |
| Driver start | `POST /driver/rides/{tripId}/start` | same file, line 20 |
| Start outcome | Always `412 PICKUP_VERIFICATION_REQUIRED` after state/payment/assignment/version checks | same file, lines 75-82 |
| Start authority | "Production Start has no verified challenge authority." | same file, line 106 |
| Trip domain | Documents that the current PickupChallenge VERIFIED state is not checked because W12 has not delivered it | `backend/src/Services/Trip/Domain/Trip.cs:719`, blob `46b7cc311e7040d569f7f810a724ac24d5129e13` |
| Revocation hook | `PickupContextRevokedAt` only; no challenge identity/PIN columns | `Trip.cs:69`; `TripRecord.cs:78`, blob `2d0e3dfabf4bc1f47562dc184628bcbda1c5023c` |
| Gateway | `/rides/**` and `/driver/rides/**` forwarded to Trip; no challenge-specific route | `backend/src/Gateway/MobileAuthorityRoutes.cs:9`, blob `02f5fc7a65ca0797671ba1053d9c8bfda981d3e4` |
| Challenge entity/table | None in `backend/src` (case-insensitive search; only comments and auth "challenged" results) | repository search |
| VerifyPickupPin endpoint | None | repository search |

Canonical documents require `POST /rides/{tripId}/verify-pickup-pin`
(`docs/02-architecture-engineering.md:1175`), server-authoritative one-time
challenge semantics and Start gating (`docs/01-trip-matching-safety-contract.md`
§3.8, §6.10, RHI-022/RHI-029/RHI-030). The implementation does not exist.

## PR #101

`#101` is OPEN, head `8d4f596e8882d30ab74872b694b61b79e4b31803`, title
`feat(platform): deliver B W12 observability and W13 performance evidence`.
Its own evidence file
`evidence/member-b/w12-observability-resilience/pickup-challenge-review.md`
states:

```text
B_W12_PICKUP_REVIEW:
BLOCKED_BY_A_C_IMPLEMENTATION
```

and lists the same absent API/table/positive Start path. The PR is not a
PickupChallenge implementation despite containing "W12" in its title. A/C own
the server-side challenge; B explicitly refuses to implement a second PIN
service.

## Consequence for the Android client

- Implementing a production `VerifyPickupPin` Retrofit call would require
  guessing HTTP route, request/response schema, status codes, PIN length,
  expiry policy and identity binding. That is prohibited by the mission and by
  the canonical authority model.
- The Android client therefore keeps:
  - the isolated `PickupPinEntry` presentation component;
  - typed local verification states for presentation;
  - Start fail-closed through `TripStartGuard` and the backend 412.
- No production UI action pretends verification is available.
- Authenticated W12 acceptance remains a team dependency; the exact handoff is
  recorded in `integration/team-dependency-packet.md`.

## Recheck command set

```text
grep -rn -i "challenge" backend/src --include=*.cs
grep -rn "verify-pickup-pin" backend/src
grep -rn "PICKUP_VERIFICATION_REQUIRED" backend/src android
```

All three were executed against the audited tree; results match this document.
