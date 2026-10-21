# Báo cáo Member B — Week 8

## A. Verdict

`READY_FOR_INDEPENDENT_W8_REVIEW`

Phạm vi W8 cục bộ đã hoàn tất và kiểm chứng. Đây là candidate để reviewer độc
lập xem xét; chưa phải luồng production A/B/C/D được kết nối.

## B. Main thực tế dùng làm base

- `git ls-remote --heads origin main` và fetch trực tiếp xác nhận:
  `825ca023001d2eec015ce11eb987503c84de9b9e`.
- Base tree: `c211af7a552e2719716d11d465e9caa39447f645`.
- Branch: `feature/B-W08-progressive-matching`.
- Worktree: `D:/ride-hailing-dispatch-W8`.
- `D:/ride-hailing-dispatch-W7` không tồn tại. Repository hiện có tại
  `D:/ride-hailing-dispatch-platform` được dùng để tạo linked worktree từ
  commit main đã xác minh; không cherry-pick W7, không thay đổi nhánh W7.
- HEAD W8 vẫn là base trên. Local main vẫn ở
  `c4cd1275f010a267891947d10bdca5190a95e491`; không checkout hay cập nhật local main.

## C. Năng lực baseline được tái sử dụng

Giữ MatchingRound/Attempt, claim trước side effect, round-wide unique index,
UNKNOWN/reconciliation và typed reservation evidence. Driver PostgreSQL tiếp
tục là authority, với reservation history và permanent negative decision.
Mapper `DefinitivelyRejected` hiện tại được giữ nguyên. Session recovery,
Trip cancellation cleanup executor và các regression hiện có được bảo toàn.

Phần mới thuộc Matching: intake có receipt/input bền vững, bundle S0/S1/S2,
snapshot theo stage, progression có revision fence, trạng thái round RESERVED,
NO_DRIVER và pending MatchingFailed Outbox.

## D. Ánh xạ yêu cầu W8

| Yêu cầu | Code / bằng chứng |
|---|---|
| B-W08-01 | `RideRequestedIntakeService.AcceptAsync`, dùng shared envelope; core cục bộ, chưa bật transport. |
| B-W08-02 | Input duy nhất theo Trip/round; receipt theo MessageId; fingerprint bất biến. |
| B-W08-03 | `CompleteNoDriverAsync`: round và Outbox cùng transaction. |
| B-W08-04 | DriverReserved vẫn thuộc Driver; Matching không tạo publisher hay Driver version giả. |
| B-W08-05 | Replay cùng/khác MessageId, concurrent duplicate, conflict và commit ambiguity. |
| B-W08-M01 | `ProgressiveMatchingPolicy`: config có version, giới hạn và validation. |
| B-W08-M02 | `OpenStageAsync`: S0 → S1 → S2; khóa round và kiểm lại revision/ledger. |
| B-W08-M03 | READY/IN_FLIGHT/UNKNOWN/winner ngăn exhaustion/progression. |
| B-W08-M04 | `matching_stages`: policy, snapshot, thời điểm, ordinal interval bất biến. |
| B-W08-M05 | Test Redis thật về replay, determinism, dedup và race. |
| B-W08-M06 | DTO `MatchingProgressed`, S0/S1/S2 và OPEN/EXHAUSTED/UNKNOWN, workflow version của Matching. Chưa có publisher. |
| B-W08-M07 | Handoff Driver Offer về identity, revision, server expiry và authoritative refetch trong README. |

## E. Migration và bảo toàn legacy

Migration EF Core `20261020090345_AddProgressiveMatching` được sinh bằng tool
của repository trong official .NET 10 Docker workflow. PostgreSQL thật chứng
minh fresh install, upgrade dữ liệu UNKNOWN/RESERVED, giữ ordinal/reservation/
observed version/snapshot, catalog index và empty Down/Up.

Không remap PK attempt; giữ round-wide active/uncertain/winner index và unique
reservationId. Thêm unique Driver theo toàn round. Legacy không có lineage
giữ nguyên chế độ cũ, không được tự mở S1/S2. Dữ liệu legacy mâu thuẫn làm
migration thất bại rõ ràng, không bị xóa. Down khóa graph và từ chối khi đã
có evidence progressive. Receipt FK được defer đến commit để claim receipt
trước mà vẫn bảo đảm receipt/input tồn tại nguyên tử.

## F. Progressive state machine

Intake bền vững trước discovery. Trạng thái chưa mở stage dùng currentStage=-1,
sau đó chỉ mở S0, S1, S2 theo thứ tự. Snapshot từng stage khớp chính xác
interval ordinal toàn round; các interval phải dense, không chồng lấn.
Driver đã được admission ở stage trước bị loại trước candidate budget.

Redis discovery và permission I/O chạy ngoài transaction giữ row lock.
Transaction ngắn khóa round, đọc lại revision và toàn ledger, rồi mới append.
Scan incomplete/outage không được coi là empty. Winner dừng progression;
UNKNOWN/IN_FLIGHT/READY không phải exhaustion. Recovery inspection/listing
đọc lại dữ liệu đã commit, không tái tạo snapshot bằng Redis/config mới.

## G. Tương thích Driver reconciliation

Giữ exact D/T/R/version, stable reservationId, claim bền vững và permanent
negative semantics. Timeout, NotObserved, NotAvailable và VersionConflict
không tự trở thành REJECTED. Test hai reconciler cùng quan sát NotObserved
rồi retry cùng D/T/R chứng minh một Driver history row và một version effect.
Late/stale response không ghi đè terminal state.

## H. RideRequested intake

Validate envelope, Trip/round, pickup hữu hạn, source version, correlation và
causation. Claim receipt trước; input/frozen policy/round/receipt commit cùng
transaction. Không gọi Redis hoặc Driver trong transaction intake.
Fingerprint business và envelope phân biệt replay với payload mâu thuẫn.
Lost commit response không đủ điều kiện ACK; replay cùng MessageId xác nhận
acceptance đã bền vững. Accepted-but-unstarted work có thể được tìm lại sau restart.

Không có unauthenticated public route, RabbitMQ stack thứ hai hay production
consumer được tự bật. Trip producer và approved queue/runtime vẫn là dependency.

## I. NO_DRIVER

Chỉ S2 đã thực sự exhausted, đúng revision, không READY/UNKNOWN/IN_FLIGHT/
winner/cancellation, và có permission mới được kết thúc. Một transaction ghi
NO_DRIVER và một pending MatchingFailed envelope với result/message identity
ổn định. Test fault sau database writes chứng minh rollback cả hai; replay và
lost commit response không sinh Outbox identity thứ hai. Chưa publish event.

## J. Cancellation và permission

Local trusted seam nhận source revision của Trip mới hơn input đã nhận;
cancellation được lưu dưới round lock, ngăn stage/claim/retry mới. Exact query
reconciliation vẫn chạy sau cancellation để giữ late reservation cho cleanup.
Test stale gate vẫn không cho NotObserved retry sau durable cancellation.

Production vẫn cần authenticated permission/current-epoch và cancellation
adapter từ A/C. Cancellation sau observation cuối vẫn có thể race; Trip phải
fence kết quả và thực thi exact cleanup. Main đã có cleanup executor với lease,
nhưng Development-only adapters không chứng minh production cleanup.

## K. Phát hiện contract A/C/D

- A W8 tip: `3d6bc8f852a4957f62da6e542d61fa1c87a0cd60`.
  Có proposed MatchingProgressed consumer; không có RideRequested producer
  trong Trip production source được kiểm tra; chưa nhận MatchingFailed.
- C W8 tip: `534fa71908ffc6f451c5d356f7b784661d851c5c`.
  Có shared confirm/manual-ACK/retry primitives; không tìm thấy approved
  Matching RideRequested queue/worker. Không import stacked branch. `gh` không được cài trong môi trường; trạng thái PR trực tiếp chưa xác minh, còn live branch tips và source đã được xác minh bằng Git.
- D W7 tip: `c0ed2793ff3dda1b2043ff4548c72ff314630a3e`.
  Offer query/UX foundation không đồng nghĩa production Offer delivery.
- DriverReserved phải do Driver sản xuất bằng version authority thật;
  Matching không thay thế producer đó.
- Proposed Offer cần DriverId, TripId, MatchingRound, reservation/current
  assignment identity, server revision/expiresAt và safe refetch. Countdown
  hoặc hint không có quyền release/reject.

## L. Ma trận focused test W8-01…W8-29

[README](README.md#w8-01-through-w8-29-matrix) liệt kê từng case, test identity,
file và assertion thực. Không dùng kết quả W7 lịch sử làm bằng chứng W8.
`verification-summary.json` ghi số lần thực thi từng critical method trong
cả hai lượt đầy đủ; mọi method mới và dual-reconciler regression đều phải pass.
Các proof bền vững/concurrency/discovery dùng PostgreSQL/Redis thật; authority
proof gọi application services Driver thật vào database Driver riêng.
Đây không phải bằng chứng authenticated production HTTP hay two-device M1.

## M. Toàn bộ regression và provenance

Release build: 0 lỗi, 6 warning ở file legacy (3 xUnit assertion, 3 EF1002 trong
Trip migration tests); không che hoặc sửa ngoài scope.

| Project | Lượt 1 passed | Lượt 2 passed | Failed / skipped |
|---|---:|---:|---:|
| Messaging.Tests | 27 | 27 | 0 / 0 |
| Security.Tests | 13 | 13 | 0 / 0 |
| Driver.Tests | 258 | 258 | 0 / 0 |
| DriverMatching.Integration | 50 | 50 | 0 / 0 |
| Gateway.Tests | 2 | 2 | 0 / 0 |
| Identity.Tests | 2 | 2 | 0 / 0 |
| Matching.Tests | 270 | 270 | 0 / 0 |
| Notification.Tests | 3 | 3 | 0 / 0 |
| Payment.Tests | 90 | 90 | 0 / 0 |
| Trip.Tests | 248 | 248 | 0 / 0 |

Mỗi lượt: **963 passed, 0 failed, 0 skipped**, đủ 10 project, không filter.
Không rebuild giữa hai lượt. TRX, thời gian bắt đầu/kết thúc và SHA-256 từng
test assembly nằm trong [verification-summary.json](verification-summary.json).

- Tested index tree: `5aa28c2f6d7acb622891df238fe031b0e5d7b461`.
- Đã kiểm tra **626 file theo path/mode/blob** trước build.
- Trên Linux export, kiểm mode và SHA-256 mọi file trước/sau hai lượt test.
- Assembly hashes giữ nguyên trước/sau hai lượt.
- SDK official image `mcr.microsoft.com/dotnet/sdk:10.0`, SDK thực tế 10.0.402.
- Testcontainers PostgreSQL 18.6 và Redis 8.10.2 có Docker lifecycle evidence.
- Thời gian local (Asia/Saigon): lượt 1: 16:21:14 20/10/2026 – 16:25:56 20/10/2026 (UTC+7); lượt 2: 16:25:56 20/10/2026 – 16:30:37 20/10/2026 (UTC+7).
- Sau tested snapshot chỉ thay evidence metadata, không thay source/test inputs.

Artifact gốc ngoài repository: `D:/ride-hailing-w8-artifacts/` gồm
`candidate.tar`, `candidate-index-manifest.json`, `full-1/`, `full-2/`,
`assemblies-before.sha256`, source verification logs, Docker events và
`tested-to-final-evidence-only.diff`. `final-git-audit.json` ghi final staged tree
chính xác; để ngoài tree nhằm tránh self-referential hash.

## N. Staged candidate

Toàn bộ thay đổi được stage, HEAD chưa đổi. Danh sách chính xác nằm trong
`final-git-audit.json`; gồm Matching source/migration, Matching tests,
DriverMatching test fixtures/proofs và evidence của W8. Final tree chỉ khác
tested tree ở evidence metadata. Unstaged/untracked/unmerged đều bằng 0.

## O. Findings còn lại

Local BLOCKER/HIGH/MEDIUM: không có finding chưa xử lý được xác nhận trong
phạm vi kiểm tra. Local LOW: 6 compiler/analyzer warning legacy nêu ở M.

External production integration gates: Trip RideRequested producer, Matching
queue/consumer và ACK wiring được C phê duyệt, service identity/permission và
cancellation adapter, DriverReserved producer/transport, Trip MatchingFailed
consumer, approved Outbox relay ở W9, và actual Driver Offer delivery/refetch.
Các gate này không được giả lập thành production-ready trong candidate.

## P. Tính độc lập của reviewer

Không tái sử dụng independent-review session làm implementation authorization.
Review trong phiên này chỉ là quality control của implementation. Không tự
phê duyệt integration checkpoint hoặc tuyên bố đã qua independent review.

## Q. Bảo toàn Git và tài nguyên

Không commit, push, tạo/sửa PR, merge, reset, clean hoặc rewrite history.
Main và W7 branch/worktree được giữ nguyên. W7 HEAD:
`ec562ea75ba964ae2306f03e85d981f583fd24db`, worktree sạch.
Không sửa production code Driver/Trip/Payment/Android/shared messaging.
Không dừng container/worktree của thành viên khác. Testcontainers/SDK và
Docker event monitor do phiên này khởi chạy đã kết thúc; build/log/export được
giữ ngoài repository. Android không đổi nên không chạy lại Android.

## R. Hành động tiếp theo

`START_INDEPENDENT_W8_REVIEW`

Dừng sau báo cáo này; chưa được commit/push hoặc triển khai W9.
