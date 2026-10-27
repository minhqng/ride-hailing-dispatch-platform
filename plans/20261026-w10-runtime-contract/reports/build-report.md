# W10 runtime contract decision checkpoint

## A. Verdict

W10_ARCHITECTURE_DECISION_REQUIRED

The requested successful production Start conflicts with mandatory verified-pickup authority and the existing W10 placeholder boundary. The [ADR](architecture-decision.md) records source evidence, compares all three transport choices and requests a narrow scope decision. Runtime implementation stopped at the user's Section 5 decision barrier. This is not an implemented runtime candidate.

## B. Baseline and candidate

- Delivered remote W09 main: `7042c6d04e2da56bcc7b7c39654eefc917a0a6bf`, unchanged after fetch.
- Inherited implementation: `0c9df82125b3903863eb6cf28402fafd265f59ca`.
- Exact parent/checkpoint: `d48ac749c082396ec37d5ef775c1af77e8772def`.
- Inherited checkpoint tree: `a5286557da272d43ba00e57db11e543ebaf0ebff`, verified.
- Repair source candidate is identical to the inherited source; this branch adds decision/evidence documents only. The final chat receipt identifies the documentation commit SHA. No claim that a new runtime candidate is complete.

## C. Worktree and branch

`D:/ride-hailing-w10-runtime-repair`, `leader/repair-w10-runtime-contract`, created directly from the exact final checkpoint. The quality worktree remains at its original SHA. Primary checkout remains `feature/B-W07-reconciliation-fencing` at `ec562ea75ba964ae2306f03e85d981f583fd24db`; its unrelated untracked path is preserved.

Local `main` is `c4cd1275f010a267891947d10bdca5190a95e491`: `git merge-base --is-ancestor main origin/main` returned 0. It is behind, not an advanced competing main. Neither local main nor origin/main was moved. [All original refs](preflight-snapshot.json) and [worktree dirty states](worktree-status.json) are retained as evidence.

## D. Architecture decision

Recommended C: authenticated HTTP for synchronous authority requests and durable outbox/inbox for committed facts, Saga and recovery. Pure A duplicates durable delivery machinery for acceptance facts. Pure B adds command topology/query machinery around an existing synchronous authority interface. Both remain technically possible; lower LOC did not decide the recommendation. The ADR covers infrastructure, compatibility, security, reliability, operations, recovery, scope, W11, tests and duplication.

No final production authority contract is approved. Leader must choose real pickup verification brought into this repair, or explicit fail-closed partial W10 acceptance. No fake pickup or canonical guard relaxation is proposed.

## E. Ownership matrix

| Member | Owns | Integration responsibility |
|---|---|---|
| A | Trip FSM, assignment reference, Saga, Trip DB/outbox/inbox, pickup authority | Authenticated Driver intent, pending-operation fences, scoped reads and safe payment projection |
| B | Driver state, reservation/history/version and Driver outbox | Durable Driver acceptance and exact Start/Complete/Release effects |
| C | Payment effect/result, shared messaging/security and Identity platform | Authorize/Capture/Void results, broker transport, approved credentials/runtime configuration |
| D | Android rendering, intent, real repositories, session/tracking recovery | Backend snapshots, no local success inference, no fake pickup/payment truth |
| Leader | Cross-member resolution and local integration | Separate semantic repairs, evidence, preservation and review handoff |

## F. Authenticated Trip-to-Driver transport

Not implemented. Driver local lifecycle primitives exist, with UnknownTripLifecycleAuthority registered. Development cleanup HTTP does not establish a production transport. Existing BearerBaseline is a reusable validator, not a credential issuer. No token, user, scope, issuer or service principal was fabricated.

## G. DriverAccepted producer/consumer

Trip consumer exists; real B producer is absent. Driver relay excludes DriverAccepted and lifecycle events. The proposed producer must commit acceptance plus outbox atomically and use the current exact assignment/round and a newer Driver source version. Keep MessageId and business OperationId separate. Existing W09 reservation/release contract remains untouched. No relay was activated.

## H. Start/Complete/Release

Existing B application primitives were inspected; their guarded receipt/version behavior is retained. No production Start/Complete HTTP was added. A's domain Start omits pickup verification explicitly until W12; D production refuses unverified pickup. Existing Development release does not satisfy the requested authenticated production route. No fresh runtime success, replay or stale rejection proof is asserted.

## I. Saga/Payment atomicity and compensation

Inherited repository/workflow/message handler code retains atomic local Trip/Saga/outbox/receipt design, stable Payment keys, canonical release confirmation and forward capture recovery. No source changed and no new tests ran. These observations do not promote inherited validation into fresh cross-service proof.

## J. Driver-scoped Trip HTTP

Missing at this checkpoint. Existing Rider routes remain Rider-scoped. No arbitrary DriverId authorization or reuse of Rider endpoints was introduced. New assigned-Driver routes remain implementation work after the decision.

## K. Payment/receipt projection

No new projection was implemented. Existing D behavior preserves unavailable settlement evidence. Proposed read states come from A/C persisted evidence, separate authorization from capture, and exclude provider credentials/operation secrets. Physical COMPLETED must remain terminal under capture failure.

## L. Android wiring

Existing MainActivity/NavHost/DriverGraph/ViewModel composition and RealTripRepository remain intact. Its Start/Complete methods are unavailable and Trip reads are Rider routes; DefaultAuthRepository fails closed. DriverTrip starts with Unverified pickup and cannot obtain real verified evidence. A testing setter is not production authority. No fixture fallback or simulated receipt was introduced.

## M. Durable failure/recovery

Existing idempotency, OCC, source fences, durable inbox/outbox and W09 startup/session recovery were retained. ADR requires durable pending Start to fence cancellation before crossing the Driver boundary, same-operation read-back after uncertainty, and post-COMPLETED Driver/capture recovery. These are design requirements, not newly executed runtime paths.

## N. Real infrastructure and scenario evidence

Fresh execution for this decision-only checkpoint:

| Proof layer | Status |
|---|---|
| REAL_HTTP_E2E | NOT_RUN |
| REAL_BROKER_INTEGRATION | NOT_RUN |
| REAL_DATABASE_INTEGRATION | NOT_RUN |
| COMPONENT_TEST | NOT_RUN |
| TEST_DOUBLE_ONLY | NOT_RUN |
| REAL_DEVICE_E2E | NOT_RUN |

| Requested scenarios | Current proof / remaining requirement |
|---|---|
| 1 acceptance to authorization intent | Real producer absent; existing Trip handler tests cannot prove it |
| 2 authorization to READY_TO_START | Inherited A/C test evidence only; rerun after source changes |
| 3 final failure to exact release | Production release path absent; existing Development/component proof insufficient |
| 4 duplicate acceptance | Inherited consumer tests; real producer/transport proof still required |
| 5 duplicate Payment results | Inherited A/C tests; not freshly executed |
| 6 stale acceptance after reassignment | Inherited source/round fences; real producer path still required |
| 7 old release versus new reservation | Inherited B exact guards; full production transport still required |
| 8 Start success/replay | Blocked by pickup scope and missing transport |
| 9 Start stale reservation | Existing component guards; new HTTP boundary proof required |
| 10 Complete success/replay | Existing B primitive; production A/B path absent |
| 11 completion versus capture failure | Inherited Saga rule; full runtime path proof required |
| 12 Driver outage during compensation | Production compensation transport/recovery proof required |
| 13 unknown commit convergence | Existing B receipts; pending A intent and real transport faults still required |
| 14 crash before broker publication | Inherited outbox proofs; acceptance producer crash proof still required |
| 15 commit before ACK crash | Inherited messaging receipts; new acceptance path proof still required |
| 16 unauthorized Driver read/mutation | Missing Driver routes; new HTTP authorization tests required |
| 17 Android UnknownOutcome/refetch | Inherited ViewModel/component tests; real repository path still required |
| 18 session/account invalidation | Inherited W09 tests; real authenticated device proof absent |

Scenarios focus on authorization, state transitions, timing, error cascades, integration and data integrity. No new scale/UI/compliance scenario sweep was performed because no runtime feature changed; this is not a claim those dimensions are irrelevant to later implementation. No artificial concurrency sleeps or redundant tests were added.

## O. Backend validation

Fresh backend test total: **0 executed**. Release build, Trip.Tests, Driver.Tests, Payment.Tests, Messaging.Tests, DriverMatching.Integration, Security.Tests and full solution: **NOT_RUN** at the architecture stop barrier. There is no fresh green or red runtime verdict.

Inherited report: 1262 passed / 0 failed / 0 skipped. Its JSON breakdown is Security 13, Messaging 45, Driver 342, DriverMatching 135, Gateway 2, Identity 2, Matching 290, Notification 21, Payment 112 and Trip 300. The JSON sum was checked in this session: 1262. Release backend proof remains inherited only. No result was changed or waived. Remote Actions remains WAIVED_DUE_TO_BILLING; this waiver cannot excuse any local failure.

## P. Android validation

Fresh JVM total: **0 executed**; domain/data/presentation/app tests, lint, Debug/Release, instrumentation compile and device execution: **NOT_RUN**. Inherited JVM counts are domain 61, data 178, presentation 351, app 24 = 614 passed, 0 failed, 0 skipped. Inherited lint has 0 errors, with 25 app and 4 presentation warnings. Debug/Release and instrumentation compilation were reported PASS; device execution was NOT_RUN. No fresh toolchain/device availability probe was needed to settle this source-level authority conflict.

## Q. Security and service identity

Assets are authoritative Trip/Driver state, Rider data, reservation ownership and Payment evidence. Trust boundaries are mobile claims, internal HTTP and broker ingress. Missing issuance and configuration must remain fail-closed; the existing validator and test auth do not establish real trusted E2E. New documents contain no credentials. A full dependency/STRIDE audit was not run; SECURITY FAIL below means the complete requested runtime security gate is unproven, not a newly demonstrated exploit. Identity provisioning remains TEAM_DEPENDENCY.

## R. Test quality audit

No tests added, rewritten, deleted, skipped or weakened. Existing lowest-layer tests already reveal the difference between server Start's missing pickup guard and Android's required verification. Another mock would not resolve the scope decision. No expensive unchanged suite was run to conceal the absent runtime path with green counts. Final source/infrastructure gates remain mandatory after implementation.

## S. Changed files and commit ledger

Only `plans/20261026-w10-runtime-contract/` is added: plan, ADR, this report, immutable preflight/dirty-worktree/ref evidence, inherited author/commit ledger and preservation verification. No source, tests, migrations, workflow or configuration files changed. One local conventional documentation commit under the configured human author seals this checkpoint; its exact SHA is in the final chat receipt. No implementation commit is invented.

## T. Original member provenance

The parent retains all ten original A/D replay commits and six separate leader corrections. [Inherited ledger](inherited-commit-ledger.txt) lists all 17 commits after W09, including the final documentation commit. A has four replay commits; D has six. Existing B/C delivered W10 code is inherited through W09 main. No cherry-pick, squash, amendment, rebase, author override or Co-authored-by trailer was used. [Prior mapping](../../20261026-w10-quality-restack/reports/provenance.md) remains intact; current checks compare replay authors/dates and ancestry directly rather than treating that report as proof.

## U. W11 and later protection

Original A/D W10 refs and all W11 refs were snapshotted before mutation. Snapshot captures all existing local/remote branch refs, including any later-week refs, without reading or copying W11 business code. Additionally, 19 protected local snapshot refs were created under `refs/snapshots/w10-runtime-20261026/`; their exact targets are in [provenance checks](document-and-provenance-check.json). No W12+ source branch was found by the initial week-name scan. Final preservation verification compares all pre-existing refs and worktree heads/dirty states. Later restack must preserve pending-operation fences, exact assignment lineage, member authors and all six previous corrections. No future restack occurred here.

## V. Remaining dependencies

Leader pickup scope decision first; then runtime implementation for all four blockers, database migration/recovery proofs, Driver acceptance publication eligibility, authenticated service/mobile configuration, broker ACL/routing review, gateway routing, real credentials, full final validation and independent review. Production relay activation/deployment still needs separate authorization. Actual device access and valid sessions are required before real-device/authenticated E2E can be claimed.

## W. Final readiness

FAIL indicates the requested end-to-end acceptance gate is not satisfied, including unexecuted gates; it does not relabel preserved component behavior as a fresh test failure.

```text
AUTHORITY_CONTRACT_APPROVED: NO
TRIP_DRIVER_TRANSPORT: FAIL
DRIVER_ACCEPTED_PRODUCER: FAIL
DRIVER_START_COMPLETE: FAIL
EXACT_COMPENSATION: FAIL
SAGA_PAYMENT_INTEGRATION: FAIL
DRIVER_SCOPED_API: FAIL
RECEIPT_PROJECTION: FAIL
ANDROID_REAL_WIRING: FAIL
REAL_INFRASTRUCTURE: FAIL
LOCAL_BACKEND: FAIL
LOCAL_ANDROID: FAIL
SECURITY: FAIL
PRODUCTION_IDENTITY: TEAM_DEPENDENCY
REAL_DEVICE_E2E: NOT_RUN
MEMBER_AUTHORSHIP: PASS
MAIN_UNCHANGED: YES
W11_UNTOUCHED: YES
READY_FOR_FRESH_INDEPENDENT_REVIEW: NO
```

Production boundary: inherited source is present, new runtime SOURCE_INTEGRATED is not achieved. LOCAL_RUNTIME_PROVEN, REAL_BROKER_PROVEN, AUTHENTICATED_INTEGRATION_PROVEN and REAL_DEVICE_E2E_PROVEN are not established by this session. PRODUCTION_DEPLOYMENT_AUTHORIZED is NO.

## X. Next action

REQUEST_W10_ARCHITECTURE_DECISION

## Y. Final state

Created a dedicated repair branch/worktree and a concrete ADR/evidence checkpoint, committed locally after documentation/ref checks. Runtime source remains the inherited candidate. Production lifecycle, acceptance producer, Driver APIs, receipt projection and Android real calls remain incomplete. Existing main, candidate, member history, source branches and worktrees are protected. No remote push, PR, merge, reset, deployment or background process was started. Resume only after the ADR scope decision; the final message reports the exact new documentation SHA.
