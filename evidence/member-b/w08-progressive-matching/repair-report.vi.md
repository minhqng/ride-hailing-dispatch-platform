# Báo cáo bounded repair F-01 / F-02

## A. Verdict

`READY_FOR_INDEPENDENT_W8_REREVIEW`

Repair được kiểm chứng cục bộ; chưa có independent rereview mới hoặc approval
để commit/merge. Verdict gốc **INDEPENDENT_W8_REVIEW_REPAIR_REQUIRED** và RED
gốc được giữ nguyên. Kết quả 963 × 2 của Build cũ không chứng minh F-01.

## B. Git baseline

- Worktree `D:/ride-hailing-dispatch-W8`, branch `feature/B-W08-progressive-matching`.
- HEAD `825ca023001d2eec015ce11eb987503c84de9b9e`.
- HEAD tree `c211af7a552e2719716d11d465e9caa39447f645`.
- Initial staged tree `dfcd5db43be115de1c9b9ee70968a8cc242f3979`:
  628 stage-zero entries, 23 staged paths.
- Preflight xác minh đúng mọi identity; unstaged/untracked/unmerged = 0,
  không MERGE_HEAD. Không reset/stash/new branch hoặc thay baseline.
- New tested tree: `b33dac2c2cf1e066bf49a788259205db4c960cc1`.
- Final staged tree và exact delta: external artifact `final-git-audit.json`.
  Không nhúng hash tự tham chiếu vào chính tree; final response cũng ghi hash này.

## C. F-01 reproduction gốc và RED mới

Đã đọc test, run-repro.sh, repro.log và TRX trong
`D:/ride-hailing-w8-independent-review-Gc49Qn/`; không sửa reviewer artifacts.
Không tìm thấy file full independent report riêng trong thư mục được chỉ định;
request đã cung cấp đầy đủ hai findings và authorization sửa. Đã hỏi đường dẫn
report riêng nếu có. Không coi report Build lịch sử là independent review.

Interleaving đã chứng minh: UNKNOWN R1 → Driver NotObserved → local eligibility
cho phép → gate await → cancellation version 21 commit → stale Permitted →
Reserve R1. Regression adapt trước production repair thất bại với:

```text
CancellationCommittedDuringPermissionMustFenceNotObservedRetry
ReserveCalls=1; DriverHistory=1; Result=Reserved
```

RED mới: `D:/ride-hailing-w8-repair-artifacts-F01-F02/red.log` và
`red/permission-cancellation-red.trx`: 1 failed / 0 passed / 0 skipped, đúng
failure assertion trên. Đây là RED có chủ đích, không bị che trong kết quả mới.

## D. Sửa F-01

`backend/src/Services/Matching/Application/MatchingReservationExecutionService.cs`:

- `Snapshot`/`InspectAsync` (dòng 91–119): short repeatable-read snapshot giữ
  exact D/T/R/observedVersion/ordinal, attempt state/time, workflow revision,
  round/stage ownership và cancellation source epoch. Transaction đóng trước I/O.
- Sau gate trả `Permitted` (dòng 138), gọi `AdmitRetryAsync` (dòng 250).
- Transaction ngắn READ COMMITTED khóa đúng round bằng primitive có sẵn,
  đọc lại round + full ordered ledger, kiểm identity/state/time/stage/revision/
  cancellation epoch, predecessor và round-wide active/UNKNOWN/winner fences.
  Progressive snapshot validator hiện có tiếp tục kiểm interval và stage ownership.
- Denied/stale/invariant trả outcome không cấp phép và không sửa durable facts.
- Admission transaction commit/đóng trước Reserve ở dòng 142; retry dùng đúng
  original identity. Không tạo framework admission mới, endpoint, worker hay credential.
- Không sửa mapper `DefinitivelyRejected`, Driver authority hoặc finalization
  của conclusive evidence. Query exact R sau cancellation vẫn được phép.

## E. F-01 regression

Mandatory test dùng TCS để gate thực sự pending. Matching PostgreSQL connection
độc lập xác nhận cancellation version 21 đã commit trước khi release stale
Permitted. Driver PostgreSQL riêng và actual Driver services là oracle.

GREEN yêu cầu ReserveCalls=0, DriverHistory=0, Driver AVAILABLE/version 7/no R,
attempt UNKNOWN/same R1, D2 vẫn READY, stage vẫn S0, cancellation còn durable.
Một lần reconcile query tiếp theo vẫn dùng đúng R1 và không retry Reserve.

Additional cases: cancellation đã durable trước gate; NotPermitted; Unknown;
permission dependency unavailable; competing winner; competing definitive
negative + stage advance; permission hợp lệ không cancellation; và hai worker
được admit cùng R trước Driver effect. Tất cả được assert trên persisted state.

## F. Ranh giới distributed cancellation

Cancellation đã commit trong gate await bị final local admission chặn.
Cancellation commit **sau** admission vẫn có thể race với request đã được cấp
phép. `CancellationAfterFinalRetryAdmissionRetainsLateWinnerForExactCleanup`
commit cancellation ngay tại Driver call boundary, chứng minh không còn Matching
row lock, rồi giữ exact late winner. Trip vẫn sở hữu fenced result/cleanup;
Matching không reactivate Trip hoặc thực hiện compensation mới.

## G. F-02 intake đồng thời mâu thuẫn

`ConcurrentContradictoryIntakePreservesOnlyWinningInputAndReceipt` có 4 cases:
new MessageId/same logical input khác business; same MessageId khác business;
same MessageId khác lineage; same MessageId khác aggregate/Trip identity.

Hai instances/connections được barrier đồng bộ ngay trước graph persistence
cho round unique arbitration hoặc receipt INSERT cho message arbitration.
Test xác nhận hai PostgreSQL backend PIDs khác nhau. Chính xác một input/round/
receipt commit; loser Conflict; canonical pickup/source/policy/lineage giữ theo
winner. Không orphan receipt/partial second input; restart đọc đúng winner,
winning replay hội tụ, losing replay tiếp tục conflict. Không phát hiện defect
intake production mới, nên không sửa intake source.

## H. F-02 migration

`PopulatedLegacyDownAndUpPreservesDataAndCatalog`: schema pre-W8 hợp lệ,
UNKNOWN và RESERVED trên separate rounds, capture data/catalog, Up, guarded
Down khi chỉ có legacy-compatible data, so lại schema/history/records gốc,
rồi Up và so lại identity/R/ordinal/version/state/snapshot/timestamps.

`ContradictoryLegacyDuplicateDriverFailsUpgradeWithoutDeletingRows`: fixture
hợp lệ theo pre-W8 schema nhưng vi phạm W8 round-driver uniqueness. Sau lỗi
23505, **new Npgsql connection** so toàn bộ records, tables, columns/types/
defaults/nullability, constraints/deferral, indexes và EF history với baseline.
Không half-created W8 object/history entry. Deliberate fixture correction đổi
duy nhất DriverId gây duplicate; migration sau đó thành công, toàn identity
và state khác giữ nguyên. Không rewrite migration để chiều fixture.

## I. Bảo toàn U1/U2/W8

Giữ stage monotonic/snapshot/global ordinal/dedup, round-wide UNKNOWN/winner
index, source revision fencing, Driver negative semantics, stable D/T/R,
conclusive reconciliation sau cancellation, Redis guards, receipt/input atomicity,
NO_DRIVER/pending Outbox và legacy compatibility. Full suite bao gồm regression
Driver/Trip hiện tại. Production authority/permission adapters vẫn fail-closed.

## J. Inventory thay đổi so với initial candidate

| File | Lý do |
|---|---|
| Matching/Application/MatchingReservationExecutionService.cs | Final retry admission sau awaited permission, exact snapshot/fences. |
| DriverMatching.Integration/ProgressiveAuthorityTests.cs | RED→GREEN và adversarial/positive/distributed-boundary proofs. |
| DriverMatching.Integration/ReservationReconciliationTests.cs | Barrier bảo đảm hai same-R retry được admit trước remote effect; giữ mọi assertion cũ. |
| Matching.Tests/ProgressiveMatchingTests.cs | 4 concurrent contradictory intake cases và real-connection barriers. |
| Matching.Tests/ProgressiveMigrationTests.cs | Populated Down/Up và failed-upgrade full catalog/history/data rollback assertions. |
| evidence/member-b/w08-progressive-matching/README.md | Current repair status, liên kết evidence mới; giữ bảng Build lịch sử. |
| evidence/member-b/w08-progressive-matching/repair-report.vi.md | Báo cáo repair A–P này. |
| evidence/member-b/w08-progressive-matching/repair-verification-summary.json | Counts/hashes/TRX/critical execution/provenance của repair. |

Các file test Matching nằm dưới `backend/tests/`; các file Integration cũng
ở `backend/tests/`; production file ở `backend/src/Services/`. Exact paths và
delta được lưu tại external `final-git-audit.json`. Không đổi file ngoài scope.
Historical `review-report.vi.md` và `verification-summary.json` giữ nguyên blob.

## K. Targeted tests thực tế

| Test / group | Assertion chính | Kết quả |
|---|---|---|
| CancellationCommittedDuringPermissionMustFenceNotObservedRetry | Cancellation durable trong gate; no Reserve/history/ownership; same UNKNOWN R; D2/stage không tiến; later query vẫn chạy | RED 1 fail trước sửa; GREEN 1 pass sau sửa |
| DurableCancellationPreventsNotObservedRetryEvenWithStaleLocalGate | Cancellation trước permission; no new effect | Pass trong authority suite |
| RetryWithoutConfirmedPermissionPreservesUnknownAndDriverState | Denied/Unknown/dependency outage; no Reserve, UNKNOWN giữ nguyên | 3 cases pass |
| CompetingDecisionWhilePermissionAwaitsCannotAuthorizeStaleRetry | Winner hoặc rejection+S1 trong gate await; không retry stale | 2 cases pass |
| UncancelledPermissionAllowsBoundedExactRetry | Valid permission/no cancellation; 1 reserve đúng D/T/R/version | Pass |
| CancellationAfterFinalRetryAdmissionRetainsLateWinnerForExactCleanup | No held Matching lock tại I/O; cancellation sau admission vẫn giữ late fact | Pass |
| ConcurrentNotObservedReconcilersRetrySameIdentityWithOneDriverEffect | Hai exact retries, một Driver effect/version increment | Pass |
| ConcurrentContradictoryIntakePreservesOnlyWinningInputAndReceipt | One canonical winner, loser conflict, no orphan và safe restart/replay | 4 cases pass |
| PopulatedLegacyDownAndUpPreservesDataAndCatalog | Data/catalog/history nguyên vẹn qua Up/Down/Up | Pass |
| ContradictoryLegacyDuplicateDriverFailsUpgradeWithoutDeletingRows | Full rollback oracle qua new connection; correction permits Up | Pass |

Focused progressive/migration: **42 passed / 0 failed / 0 skipped**.
Full Driver–Matching focused project: **58 passed / 0 failed / 0 skipped**.
TRX mới tại `focused/`; toàn bộ method mới cũng được xác nhận trong cả hai
unfiltered full runs. Barriers/faultpoints thay arbitrary sleeps.

## L. Full backend regression mới

Release build: **0 errors, 6 legacy warnings**; không che warning/failure.

| Project | Lượt 1 passed | Lượt 2 passed | Failed/skipped |
|---|---:|---:|---:|
| Driver.Tests | 258 | 258 | 0/0 |
| DriverMatching.Integration | 58 | 58 | 0/0 |
| Gateway.Tests | 2 | 2 | 0/0 |
| Identity.Tests | 2 | 2 | 0/0 |
| Matching.Tests | 275 | 275 | 0/0 |
| Messaging.Tests | 27 | 27 | 0/0 |
| Notification.Tests | 3 | 3 | 0/0 |
| Payment.Tests | 90 | 90 | 0/0 |
| Security.Tests | 13 | 13 | 0/0 |
| Trip.Tests | 248 | 248 | 0/0 |

Tổng mỗi lượt: **976 passed, 0 failed, 0 skipped**; đủ 10 backend test
projects, không filter, không rebuild giữa hai lượt, cùng snapshot và assemblies.
Thời gian local Asia/Saigon: lượt 1: 18:44:53 20/10/2026 – 18:49:34 20/10/2026 (UTC+7); lượt 2: 18:49:34 20/10/2026 – 18:54:15 20/10/2026 (UTC+7).

## M. Source provenance

- Initial candidate: `dfcd5db43be115de1c9b9ee70968a8cc242f3979`.
- New tested index tree: `b33dac2c2cf1e066bf49a788259205db4c960cc1`, 629 paths/modes/blobs verified.
- Source bytes/modes và assembly hashes trước/sau không đổi.
- Mỗi project có TRX filename riêng cho mỗi lượt; hash và execution counts
  nằm trong [repair-verification-summary.json](repair-verification-summary.json).
- Final staged tree/exact evidence-only delta ở external `final-git-audit.json`
  và `tested-to-final-evidence-only.diff`; final response ghi final SHA.
- Sau validation chỉ sửa evidence metadata. Không source/test drift.
- Artifact mới độc lập: `D:/ride-hailing-w8-repair-artifacts-F01-F02/` gồm
  `candidate.tar`, full index manifest, RED/GREEN/focused/full TRX/logs,
  assembly SHA-256, source verification và Testcontainers lifecycle evidence.
- Official SDK Docker 10.0; PostgreSQL 18.6, Redis 8.10.2, separate Driver DB.
  Reviewer artifacts được kiểm lại SHA-256 không đổi. Build cũ không bị ghi đè.

## N. Findings còn lại

Local BLOCKER/HIGH/MEDIUM chưa xử lý: không phát hiện trong phạm vi repair và
validation này. F-01 được sửa nguyên nhân, F-02 có executable evidence mới.
LOW: 6 warning legacy và không có full independent report file riêng tại đường
dẫn được chỉ định; đã đọc reproduction và findings trong authorized request.

External gates vẫn giữ nguyên: producer/approved consumer + ACK runtime,
authenticated permission/cancellation identity, DriverReserved transport,
Trip MatchingFailed consumer, W9 relay, actual Driver Offer delivery/refetch.
Cancellation-after-admission cần exact late cleanup; chưa tuyên bố end-to-end
production hoặc authenticated HTTP được chứng minh bởi local service fixtures.

## O. Git preservation và attribution

Toàn candidate được staged; HEAD/branch giữ nguyên. Unstaged/untracked/unmerged
đều 0, không active merge. Không commit, push, merge, rebase/reset/stash,
PR modification hoặc rewrite history. Main và W7 không đổi. Không sửa production
Driver/Trip/Payment/Android/shared messaging, không import A/C/D hoặc bắt đầu W9.

Future Member B author email theo merge owner: `nghoangkhanh67@gmail.com`.
Author name chưa được chỉ định; không bịa tên hoặc set global Git attribution.
Không commit được ủy quyền trong phiên này. Owned test processes/containers và
event monitor đã kết thúc; outputs giữ ngoài Git staging.

## P. Exact next action

`START_FRESH_INDEPENDENT_W8_REREVIEW`

Dừng với repaired candidate staged, uncommitted. Không tự dùng implementation
quality review làm fresh independent rereview hoặc integration approval.
