# B-W02-08 — Review Log (DRAFT)

> **Status:** DRAFT template. Fill after A/C/D sync. Blocker template: `05B §25`.

## Checklist

* [ ] A: `matchingRound`/assignment — Trip accepts only current round; stores exact Driver + reservation; late old round ignored.
* [ ] C: retry/message duplication — one retry owner per boundary; broker retry never multiplies HTTP reserve; poison/schema bounded.
* [ ] D: Driver state/location/offer fields — online status, authoritative state, location accept/reject, server expiry, recovery guidance sufficient for Android contract.

## Log

| Date | With | Observed | Expected | Decision / owner | Deadline | Gate impact |
|---|---|---|---|---|---|---|
| — | A | — | current-round guard agreed | — | — | G0 freeze |
| — | C | — | retry ownership explicit | — | — | G0 freeze |
| — | D | — | offer/location fields sufficient | — | — | W4 integration |

## Exit

No downstream needs hidden assumption such as "timeout == failure". Ready for W3 skeleton + real-dependency harness.
