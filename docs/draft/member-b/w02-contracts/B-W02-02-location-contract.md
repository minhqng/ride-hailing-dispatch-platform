# B-W02-02 — Location Contract (DRAFT)

> **Status:** DRAFT. **Parents:** `01 §10.3–10.4`, `00 §4.4`, RHI-012.

## Message fields (device → Driver ingest)

| Field | Source | Rule |
|---|---|---|
| `messageId` | device generated (UUID) | dedup key; duplicate `messageId` → safe no-op |
| `driverId` | derived from auth context | never trusted from body |
| `deviceSessionId` | device FGS session | distinguishes reinstall/restart streams |
| `sequenceNo` | monotonic per `deviceSessionId` | stale-order guard with `capturedAt` policy |
| `capturedAt` | device clock, ISO-8601 UTC | server may reject/normalize unreasonable timestamps; presentation only until validated |
| `lat` | GPS | `[-90,90]`, finite |
| `lon` | GPS | `[-180,180]`, finite |
| `accuracy?` | platform API | optional, policy use only |

Adapter note: internal GEO uses longitude-latitude order; boundary adapters convert explicitly. Never silently swap.

## Server policy (frozen behavior, thresholds versioned later)

* Validate finite/range → session/sequence/capturedAt policy → accept or reject.
* Accepted sample updates latest-location metadata only; never changes Driver status (fresh GPS ≠ AVAILABLE).
* Older tuple under `(session, sequence/time policy)` → no-op, never becomes newest, never re-adds ineligible Driver.
* Offline policy: no silent background tracking; collection only under explicit online/active policy (privacy, `00 §7.2`).
* Logs/traces: no raw precise-location history by default.
