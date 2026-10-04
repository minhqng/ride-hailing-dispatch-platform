# B-W02-01 — Driver Command Semantics (DRAFT)

> **Status:** DRAFT for review, not frozen.
> **Parents:** `docs/01-trip-matching-safety-contract.md` (§2.1, §3.1, §6.5), `docs/05B-member-b-matching-live-mobility.md` (W2).
> **Rule:** Defines guard/identity/duplicate semantics. Exact endpoint paths/DTOs and SQL belong to implementation (Doc 02 + code), not here.

## GoOnline

* Actor: authenticated Driver (identity derived from auth, never body `driverId`).
* Guard: `status == OFFLINE` + valid/fresh location per policy (policy values versioned later, not invented here).
* Identity: `driverId`.
* Mutation: → AVAILABLE, version++.
* Result: `SUCCESS_CURRENT` (already AVAILABLE → canonical success).
* Duplicate: same state replay → success/no-op. Conflict: RESERVED/ON_TRIP → INVALID.

## GoOffline

* Actor: Driver.
* Guard: `status == AVAILABLE` (baseline). RESERVED/ON_TRIP offline only by explicit policy path, never blind overwrite.
* Mutation: → OFFLINE, version++.
* Duplicate: already OFFLINE → success. Conflict: raced Reserve won first → CONFLICT, stays RESERVED.

## ReserveDriver (internal command, Matching → Driver)

* Caller: Matching workflow only. No direct client/Redis write.
* Guard: `status == AVAILABLE` + expected version/guard + no conflicting reservation/trip + reservation identity not conflicting.
* Identity: `driverId, tripId, reservationId` (stable per attempt) + `expectedVersion`.
* Mutation: → RESERVED + `reservationId` + `reservedTripId`, version++.
* Results: `SUCCESS_CURRENT | ALREADY_OWNED_BY_SAME_RESERVATION | CONFLICT_NOT_AVAILABLE | CONFLICT_OTHER_RESERVATION | INVALID`. See B-W02-03.
* Duplicate same `driverId+tripId+reservationId` already current → canonical success.
* Never overwrites other token/trip.

## ReleaseDriver (exact fenced release)

* Caller: Trip workflow / Saga compensation / Rescue cleanup / reject-expiry path.
* Guard: `status == RESERVED` + exact `driverId + tripId + reservationId`.
* Mutation: → AVAILABLE or OFFLINE per policy, version++.
* Duplicate same exact reservation already released → success/no-op.
* Stale `reservationId` (RB current, RA late) → reject/no-op (RHI-005).

## MarkTripStarted (MarkOnTrip)

* Actor: assigned Driver. Guard: RESERVED + current `tripId + reservationId`.
* Mutation: → ON_TRIP, version++. Duplicate same current assignment → success. Stale → reject.

## MarkTripCompleted

* Actor: assigned Driver. Guard: ON_TRIP + current `activeTripId`.
* Mutation: → AVAILABLE or OFFLINE per policy, version++. Duplicate → success. Wrong Trip → INVALID.

## Review

* A: confirms assignment/current-round mapping sufficient.
* C: confirms retry owner separation (no transport-level blind retry of Reserve).
* D: confirms online/offline fields sufficient for Android contract.
