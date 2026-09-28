# B-W01-01 — Driver Authority Matrix (DRAFT)

> **Status:** DRAFT for review, not frozen.
> **Scope:** Member B, Week 1, `SHARED-CORE`.
> **Parents (source of truth):** `docs/00-product-scope-flows.md`, `docs/01-trip-matching-safety-contract.md` (§2.1, §3.1, §6.5), `docs/02-architecture-engineering.md` (Driver Service), `docs/04-team-execution-plan.md` (W1).
> **This file refines understanding only. It MUST NOT redefine authority or invariants.**

## Authority rule

Driver Service owns Driver availability/reservation/current-trip truth.
Matching/Redis/map/notification/Android never decide it (`01 §2.1`).
Cross-service mutation is forbidden: Matching calls `ReserveDriver`, never writes Driver DB.

## Matrix

| Op | Legal source state | Required identity | State mutation | Version effect | Event / outgoing intent | Duplicate behavior | Conflict behavior |
|---|---|---|---|---|---|---|---|
| GoOnline | OFFLINE | `driverId` (from auth) + valid/fresh location per policy | → AVAILABLE | version++ | `DriverAvailable` intent (Outbox arrives W9, not now) | same online state → canonical success/no-op | already RESERVED/ON_TRIP → INVALID |
| GoOffline | AVAILABLE (baseline; RESERVED/ON_TRIP only by explicit policy, never blind overwrite) | `driverId` | → OFFLINE | version++ | `DriverOffline` intent | already OFFLINE → canonical success | raced Reserve won first → CONFLICT, stays RESERVED (`01 §6.5`) |
| UpdateLocation | any (ingest only) | `messageId`, `driverId` from auth, `deviceSessionId`, `sequenceNo`, `capturedAt`, `lat/lon` | none on status; updates latest accepted input + projection input | no aggregate version bump (separate freshness dimension) | none authoritative; feeds Redis projection | same `messageId` → safe no-op | stale/invalid sample → reject, keeps newest (`RHI-012`) |
| ReserveDriver | AVAILABLE only | `driverId`, `tripId`, `reservationId` (stable per attempt), `expectedVersion`/guard | → RESERVED + `reservationId` + `reservedTripId` | version++ | `DriverReserved` intent | same `driverId+tripId+reservationId` already current → `SUCCESS_CURRENT` / `ALREADY_OWNED_BY_SAME_RESERVATION` | other trip/token or not AVAILABLE → `CONFLICT_NOT_AVAILABLE` / `CONFLICT_OTHER_RESERVATION`, never overwrite |
| ReleaseDriver | RESERVED only | `driverId`, `tripId`, `reservationId` (exact fence) | → AVAILABLE or OFFLINE per policy | version++ | `DriverReservationReleased` intent | same exact reservation already released → canonical success/no-op | stale `reservationId` (RB current, RA arrives late) → reject/no-op, RB survives (`RHI-005`) |
| MarkTripStarted (MarkOnTrip) | RESERVED | current `tripId` + current `reservationId`, actor = assigned Driver | → ON_TRIP | version++ | `DriverTripStarted` intent | same current assignment already ON_TRIP → canonical success | stale reservation → reject (`RHI-028` mindset) |
| MarkTripCompleted | ON_TRIP | current `activeTripId`, actor = assigned Driver | → AVAILABLE or OFFLINE per policy | version++ | `DriverTripCompleted` intent | already completed for same Trip → canonical success | wrong Trip / not ON_TRIP → INVALID |

## Theory answers (for review)

1. Redis is not source of truth because it is a derived GEO projection; only Driver DB commit serializes reservation.
2. `reservationId` is needed besides `tripId` because one Trip can have multiple rounds/attempts; fencing + UNKNOWN reconcile need attempt-level identity.
3. Matching cannot write Driver DB directly: violates `01 §2.4` cross-service ownership.
4. Nearest ≠ assigned: map/Redis is candidate discovery; assignment requires authoritative `ReserveDriver` success.

## Review

* Reviewer: A (assignment/current-round side).
* Consulted: D (online/location fields needed by Android).
* Exit: no hidden assumption that map/Redis implies assignment.
