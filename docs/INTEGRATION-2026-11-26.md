# Integrated delivery note — 2026-11-26

## Baseline

`main` at this note contains six delivery commits above `f32aa6b`, followed by
this documentation commit:

| Commit | Author | Scope |
| --- | --- | --- |
| `4d3011d` | giaback | D W12-W14 Android platform and accessibility |
| `3b3d9e8` | vitquaybarking | C W12-W16 trust, reliability and release |
| `f367ba3` | vitquaybarking | A W12-W16 rider workflow and rescue |
| `e4cd079` | Khahn_nh | B W12-W13 delivery |
| `a9c4a2c` | Khahn_nh | B W14-W16 delivery |
| `bd01832` | vitquaybarking | D R-05 server-authoritative regression repair |

The historical member baselines and tags remain available on their branches:
`member-a-w16-release` (`8dc82bb`), `member-c-w16-release` (`073513d`) with
`member-c-w16-review-loop` (`ba6464a`), the B delivery branches, the D repair
baseline `5265525`, and the closed/superseded checkpoint `f7d78f7`. Evidence
documents that cite member commit SHAs refer to those baselines. The integrated
verification was re-run at `bd01832` (presentation connected at the identical
tree `8103255`).

## Integrated verification

| Gate | Result | Receipt |
| --- | --- | --- |
| Android JVM | 763/763 (domain 62, data 220, presentation 453, app 28) | local Gradle result |
| Presentation connected | 197/197, API 36 1080×1920@420 | `android/build/test-receipts/20261126T064742Z-88786476` (tree identical) |
| App connected | 6/6, FGS fencing + real resize | `android/build/test-receipts/20261126T065825Z-ae48d5f6` |
| Backend Release build | succeeded, 0 errors | `integrated-backend.log` |
| D operation query | 7/7 pure tests; adapter 25/25; interaction 10/10 | D evidence |

CI checks on pull requests are billing-blocked (zero-step startup failures). No
branch ruleset is active; merges were performed with repository write permission.
The local receipts above are the executed evidence.

## Provenance and review boundary

- **A**: `release-manifest.json` cites `9836288`; `release-verification.md` cites
  `1b160a7`. Both are member-branch baselines; the integrated baseline is
  `bd01832`. The A tag remains on the member branch.
- **B**: the B README's "PR #101 open / no tag / preliminary" status predates the
  integration. PRs #101 and #105 are merged (squash) and main has no open PRs.
- **C**: the release checklist's tag/checksum PASS is scoped to the audited
  `073513d` baseline. The 76-file checksum set is archival for that baseline; two
  entries (`release-verification.md`, `grafana-dashboard.json`) changed after the
  tag and do not validate against the integrated tree. This is a documented
  boundary, not a claim that the integrated tree carries the same checksums. The
  C review-loop head `ba6464a` and the tag boundary are recorded in
  `evidence/member-c/final/release-verification.md`.
- **D**: `review-findings.md` records the D-line figures at `5265525` (740 JVM,
  196 presentation, 6 app). The integrated tree re-ran 763 JVM and 197
  presentation; the D server-authoritative operation query is merged in `bd01832`.
  The alternative checkpoint `f7d78f7` is closed as superseded; the branch is
  preserved as an evidence alternative.
- **Review**: the delivery leader is the primary reviewer for this integration.
  External A/B/D sign-off is waived by the leader's decision; the leader's review
  is the review of record for this delivery.

## Open gates

No M0/M2/M3/Core Gate or production release claim is made here. Open items:

- live authenticated two-device journey and credentials;
- production Driver Offer query/Reject/expiry mapped to Android;
- identity/credential issuance (C non-goal/external);
- Android FCM/deep-link client;
- full R8 runtime acceptance (issue #98); startup smoke only;
- manual TalkBack and landscape IME;
- Docker/Testcontainers suites, W15 performance, CI billing.
