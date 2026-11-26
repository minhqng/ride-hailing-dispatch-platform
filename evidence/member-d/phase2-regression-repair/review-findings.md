# Member D R-01 through R-07 targeted regression review

Base candidate: `fcef9766863177b87c5ec80211598990f8f88b81`, 30 commits above `main` at `f32aa6b14c441650242d603b039bf1f096861bd8`. All 30 commits remain ancestors of the local repair branch `leader/repair-d-phase2-regression`. Source checkpoint: `526552500ed9b555b82784123a9fc8457b1189d2` (repair operation query).

| Finding | Local repair and proof | Remaining gate |
| --- | --- | --- |
| R-01 contrast | Light `outline` and disabled Driver Trip text colors corrected; four production-token contrast tests pass. The connected presentation suite (196/196) executes all 40 `CoreScreenAccessibilityTest` fixtures on API 36 1080×1920@420, including the three Login and two Driver Trip identities that previously failed strict ATF checks. | Manual TalkBack remains a human/team gate. |
| R-02 resize | The test derives a changed display width, rejects a no-op and requires display restoration. `RiderHomeWindowResizeTest` 3/3 (in-place, recreation, ineffective-resize negative control) and `TrackingWindowResizeTest` 2/2 (the two original identities) pass on the failing profile. | None for the specified identities. |
| R-03 historical edits | Ten historical documents restored exactly to their `bb34a69` Git blobs in commit `2996372`; the original manifest is unchanged. | None for source integrity. |
| R-04 reconciliation | Per-file dual-hash ledger, correction addendum and ignored-receipt classification; 372 archived manifest hashes match; 231 CRLF-only differences and 10 content edits are classified; zero historical content edits remain. The evidence validator passes on the committed manifest. | None after the evidence commit. |
| R-05 Accept liveness | Durable reservation-scoped ledger, explicit same-operation retry, canonical-first reconciliation, session fencing, and a server-authoritative `POST /driver/runtime-operations/query`. Stale old-session records are retired only on `NotFound` or an exact `Committed` echo; `NotOwned`, mismatched echoes and failures are retained. The reservation being processed is never queried, so a replacement session cannot mint a second logical operation. A full ledger returns `ContextUnavailable` instead of throwing. Adapter 25/25, interaction 10/10, backend query 7/7 pure tests. | Live authenticated Android/backend execution remains a team dependency. |
| R-06 receipt retention | Unique run directories retain Gradle output, changed JUnit XML, hashes, device state and test identities. Full JVM receipt 740/740 and connected receipts 196/196 and 6/6 at `5265525`; see [jvm-summary](validation/jvm-summary.json) and [connected-summary](validation/connected-summary.json). | None for local; live device receipts are the source. |
| R-07 validator | Duplicate manifest path and missing repository reference negative controls added; validator 10/10, receipt tool 2/2, host wrapper contracts 45/45. The regenerated repair manifest passes the validator. | Historical broken links remain mapped in the correction addendum. |

Full Android JVM regression, lint, debug build and optimized release build pass at `5265525` (740/740; see [jvm-summary](validation/jvm-summary.json)). The connected presentation 196/196 and app 6/6 pass on API 36 1080×1920@420 with retained receipts; see [connected-summary](validation/connected-summary.json) and [connected-evidence](validation/connected-evidence.md). R8 startup smoke PASS; see [r8-startup-smoke](validation/r8-startup-smoke.md). Manual TalkBack and live authenticated two-device acceptance remain open team/human gates.

**Verdict: `D_PHASE2_LOCAL_REPAIR_GREEN`.** For the D-owned repair scope, R-01–R-07 and the specified connected profile are resolved locally with retained receipts. This is not a Core Gate, M2/M3, W15 performance or production-release claim: manual TalkBack, live authenticated two-device acceptance, and the integrated A/B/C/D stack remain team/human gates.

## Integrated verification note (2026-11-26)

The figures and verdict above are the D repair checkpoint at `5265525`
(740/740 JVM, 196/196 presentation connected, 6/6 app connected). The integrated
`main` `ba89548` (code tree `bd01832`) re-ran the combined Android suite:
**763/763 JVM** (domain 62, data 220, presentation 453, app 28) and
**197/197 presentation connected** on API 36 1080x1920@420, plus 6/6 app
connected. That is 23 more JVM tests and one more presentation connected test
than the D checkpoint; the difference reflects the integrated tree's combined
A/B/C/D suites, not a reclassification of the D results. The D
server-authoritative operation query is merged in `bd01832`.

Receipts (local Gradle output, not committed):
`android/build/test-receipts/20261126T064742Z-88786476` (presentation
connected, identical tree `8103255`) and
`android/build/test-receipts/20261126T065825Z-ae48d5f6` (app connected). See
`docs/INTEGRATION-2026-11-26.md`.

This note records the integrated re-run only. The
`D_PHASE2_LOCAL_REPAIR_GREEN` verdict and its open human/live gates remain
unchanged; no Core Gate, M2/M3, performance or production claim is added.
