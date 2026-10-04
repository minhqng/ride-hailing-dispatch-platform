# B-W01-M01 — Matching/Search State Draft (DRAFT, Mobile preparation)

> **Status:** DRAFT, no code.
> **Parents:** `docs/00-product-scope-flows.md` (§4.5), `docs/01-trip-matching-safety-contract.md` (§3.4–3.7).
> **Rule:** These are Android-visible render states. They never decide reservation/Trip truth.

## States

| State | Meaning | Render hint |
|---|---|---|
| Searching S0 | narrow precision-first search open | "Đang tìm tài xế gần..." |
| Expanding S1 | S0 exhausted conclusively, wider search | "Đang mở rộng tìm kiếm..." |
| FinalExpansion S2 | last bounded expansion | "Đang tìm kiếm lần cuối..." |
| Unknown / Rechecking | attempt IN_FLIGHT/UNKNOWN, reconciling same reservation | "Kết nối gián đoạn. Đang kiểm tra trạng thái hiện tại..." (never "tạo chuyến mới") |
| DriverFound | round RESERVED, offer/assignment refetched | assigned driver safe fields |
| NoDriver | S2 exhausted conclusively | terminal, next journey |
| RecoveringAssignment | RECOVERING, old cleanup not yet conclusive | wait + show current resource, no duplicate action |

## Transition notes (product-level, binding rules in 01)

* S0 → S1 → S2 only when all current attempts conclusive. UNKNOWN blocks advancement (RHI-014).
* Monotonic, no skip/back (RHI-013).
* Map markers are projection; assignment is canonical snapshot refetch.
* Server owns offer expiry; local countdown is presentation only (RHI-021).

## Review

* Reviewers: A (Rider mapping), D (platform/layout owner; B only validates data semantics).
* Next: W5 matching summary API, W8 Rider diagnostics contract.
