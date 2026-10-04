# B-W01-02 — Stale-Read Matrix (DRAFT)

> **Status:** DRAFT for review.
> **Parents:** `docs/01-trip-matching-safety-contract.md` (§5.4, §6.14, §7.6, RHI-007/011/012), `docs/00-product-scope-flows.md` (§5.4).
> **Thesis:** `R(t) != A(t)` is allowed temporarily. Stale Redis costs efficiency, never safety, because `ReserveDriver` authority resolves it.

Let `A(t)` = Driver/PostgreSQL authoritative state, `R(t)` = Redis/Matching projection.

| # | Scenario | Efficiency impact | Safety impact | Resolving authority |
|---|---|---|---|---|
| 1 | Redis AVAILABLE / DB OFFLINE (driver went offline, projection lagging) | wasted candidate attempt, extra latency | none: reserve conflicts, Matching continues | Driver Service `ReserveDriver` → CONFLICT; projection converges later |
| 2 | Redis AVAILABLE / DB RESERVED (driver just reserved by another Trip) | wasted attempt, contender loses this round | none: exactly one winner preserved (`RHI-001`) | Driver conditional write / OCC guard; losers get conclusive CONFLICT |
| 3 | Redis OFFLINE / DB AVAILABLE (driver online, projection lagging or GEO removed) | missed candidate, lower fill rate for this stage | none (under-utilization, not over-assignment) | Matching treats as not-discovered; next refresh/projection event converges; never force-assign from DB scan |
| 4 | Fresh map point / old Driver state (new location, stale status e.g. projection still AVAILABLE but DB ON_TRIP) | wasted attempt | none if eligibility checks derived status + authority re-checks | Driver authority rejects; projection version guard (`RHI-011`) prevents old state overwriting newer |
| 5 | New Driver state / stale location (DB AVAILABLE v10, projection holds seq5 while seq9 exists) | candidate may be filtered as not-fresh, or tried with old coords | none: stale location cannot resurrect ineligible driver nor make RESERVED→AVAILABLE (`01 §10.4`) | Location freshness/order guard (`RHI-012`); new sample never changes status; newer state never manufactures coordinates |

## Rules restated

* New location sample MUST NOT cause `RESERVED → AVAILABLE`.
* Newer state event MUST NOT manufacture a fresh coordinate.
* `Redis says AVAILABLE → assignment valid` is forbidden. Correct path: `stale candidate → authority rejects → attempt conclusive → continue`.
