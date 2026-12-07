# 11 - Nợ kỹ thuật & sẵn sàng production

> **Ngày:** 2026-11-27. **Phạm vi:** toàn repo `leader-ui-v2-toi` (backend, Android,
> deploy, vận hành, sản phẩm/pháp lý). **Tính chất:** sổ nợ kỹ thuật + điều kiện
> sẵn sàng production, không phải biên bản kiểm thử.
>
> **Phương pháp:** 5 audit tĩnh song song (backend, bảo mật, Android, ops/SRE,
> sản phẩm/pháp lý). Mọi phát hiện phải có `file:line`; không chạy build, Docker,
> thiết bị hay quét mạng. Các kết luận cần test động được ghi ở mục "Không kết
> luận được" của từng phần.
>
> **Cảnh báo:** tài liệu này **không** phải tư vấn pháp lý. Các mục pháp lý phải
> được luật sư/kế toán xác nhận trước khi dùng để ra quyết định.

## 0. Cách đọc

| Nhãn | Nghĩa | Khi nào phải xong |
|---|---|---|
| **P0** | Chặn production/launch: mất dữ liệu, lộ quyền, không boot được, vi phạm pháp lý, sai tiền | Trước khi có người dùng thật |
| **P1** | Phải xong trước pilot thật hoặc trước khi mở cho người ngoài | Trong 30-60 ngày |
| **P2** | Nợ chất lượng, mở rộng, vận hành dài hạn | Sau pilot, có owner/ngày |

**CV:** S ≤ 3 ngày; M 1-2 tuần; L > 2 tuần (ước lượng thô, chưa gồm thời gian chờ
pháp lý/đối tác/thiết bị).

**Quy tắc cập nhật:** một mục chỉ được đánh "đóng" khi có nghiệm thu tương ứng
(receipt, test, log, ảnh, video, hoặc quyết định có người ký). Không xoá mục nợ;
chuyển sang bảng "Đã đóng" kèm bằng chứng.

> **Lưu ý về SEC-01:** audit tĩnh nghi Gateway bị SSRF qua path `//host`. Mình đã
> test trực tiếp trên gateway local (27/11): `//example.com/rides`, `/%2Fexample.com/rides`,
> `/..//example.com/rides` đều bị Kestrel trả `404` trước khi vào handler, nên
> **chưa khai thác được** ở cấu hình hiện tại. Vẫn giữ trong sổ nợ ở mức P1 và
> phải test lại trên edge (Caddy/tunnel) trước khi đóng.

## 1. Tổng hợp

| Miền | P0 | P1 | P2 | Tổng | Nặng nhất |
|---|---:|---:|---:|---:|---|
| Backend & distributed correctness | 2 | 15 | 11 | 28 | Prod bundle không boot (Rabbit TLS), thiếu migration Payment/Notification |
| Bảo mật & riêng tư | 4 | 10 | 11 | 25 | Admin API công khai + key tĩnh, auth không rate limit, token trong backup |
| Android | 3 | 11 | 11 | 25 | Không tự phát hiện offer, receipt "Đã thu" sai, token trong backup |
| Vận hành & SRE | 4 | 16 | 4 | 24 | Không alert ngoài host, chưa drill restore, release không rollback |
| Sản phẩm, pháp lý, kinh doanh | 17 | 12 | 1 | 30 | Thiếu tư cách vận tải/KYC/hợp đồng/hóa đơn, không có ledger tiền mặt |
| **Tổng** | **30** | **64** | **38** | **132** | |

> Con số 132 không phải thước đo chất lượng. Vấn đề là **30 mục P0**, trong đó
> 17 mục pháp lý/kinh doanh không thể giải quyết bằng code.

## 2. Việc chặn production (xuyên miền)

Thứ tự dưới đây là thứ tự mình sẽ làm, không phải thứ tự ID.

### Nhóm A - Hệ thống không boot / không cứu được dữ liệu

1. **BE-01 - Prod bundle không boot.** `deploy/prod/compose.yaml` chạy
   `Production` nhưng đặt `Messaging__Tls: "false"` cho trip/driver/matching/payment;
   `RabbitBrokerSettings` fail-closed ⇒ crash-loop. *Nghiệm thu:* `up --wait` xanh
   với artifact prod, 3 service giữ broker > 5 phút.
2. **BE-02 + OPS-01 - Không có migration Production cho Payment/Notification.**
   DDL chỉ chạy ở Development; first boot sẽ 503 vĩnh viễn hoặc job chạy trên bảng
   không tồn tại. *Nghiệm thu:* DB trắng + job migrate ⇒ mọi service ready; test
   upgrade từ schema cũ.
3. **OPS-02 + OPS-16 + SEC-09 - Backup chưa từng drill, offsite tắt, archive
   plaintext chứa PII + `.env.prod`.** *Nghiệm thu:* object offsite mã hoá, restore
   trên máy khác đủ 6 DB + app boot + một booking CASH, ghi RTO thực.
4. **OPS-03 - Không có alert ngoài host.** Healthcheck chạy cron trên chính VM bị
   giám sát. *Nghiệm thu:* tắt stack/VM ⇒ có alert < 5 phút.

### Nhóm B - Bảo mật / quyền

5. **SEC-03 + BE-09 + DAT-01 - Admin API ở edge công khai, chỉ có static key,
   không audit.** *Nghiệm thu:* gọi từ Internet trả 404 (hoặc admin JWT + MFA +
   RBAC), mọi thao tác có audit row.
6. **SEC-02 + BE-08 - Login không rate limit, client IP dồn về Caddy ⇒ lockout
   thành DoS tài khoản.** *Nghiệm thu:* 2 IP độc lập, flood trả 429, RAM không
   tăng vô hạn.
7. **SEC-04 + AND-04 - Refresh token 30 ngày nằm trong cloud backup/device
   transfer.** *Nghiệm thu:* restore máy sạch không có token.
8. **SEC-09 + OPS-11 - Secret plaintext trong worktree/backup, chưa có secret
   store/rotation.** *Nghiệm thu:* rotate toàn bộ, giá trị cũ bị từ chối.

### Nhóm C - Sai sự thật nghiệp vụ (nguy hiểm khi demo/ thu tiền)

9. **AND-03 + BE-28 + PAY-01 - Receipt nói "Đã thu" dù chỉ `AUTHORIZED`; không có
   `CASH_COLLECTED`.** *Nghiệm thu:* CASH chưa xác nhận hiện "Chưa thu"; chỉ lên
   earnings/membership sau xác nhận.
10. **AND-01 + AND-13 - Tài xế không tự thấy offer.** Home dùng card tĩnh, không
    poll `/driver-offers/current`; FCM data-only bị bỏ, notification không content
    intent. *Nghiệm thu:* rider tạo ⇒ banner ≤ 5 giây không bấm; app nền/killed mở
    đúng offer.
11. **PAY-05 + PAY-06 - Promo vô hạn và API vẫn nhận `CARD/WALLET`.** *Nghiệm thu:*
    promo 1 lần/user + budget; API fail-closed chỉ `CASH`.
12. **PAY-02 - Không có ledger công nợ/hoa hồng/quyết toán.** Với tiền mặt, nền
    tảng không có cơ chế thu 20%. *Nghiệm thu:* mỗi trip có bút toán; số dư theo
    tài xế; đối soát cuối ngày.

### Nhóm D - Phát hành & pháp lý

13. **AND-02 + AND-12 - APK hard-code quick tunnel, versionCode 2/versionName
    1.1.0 cho tag v1.2.1.** *Nghiệm thu:* endpoint cố định; build fail nếu thiếu
    HTTPS; version khớp tag.
14. **LEG-01/02/03/08 - Không có tư cách đơn vị vận tải, KYC tài xế-xe, hợp đồng
    điện tử, hóa đơn điện tử.** Đây là điều kiện mở bán, không phải feature.
15. **LEG-04/05/06/07 - Không có privacy/consent/DPIA/retention/đường xoá.**
16. **SAF-01/02 - Không SOS, không chia sẻ hành trình, không hotline/ticket/SLA.**

## 3. Nợ backend & distributed correctness
> Phương pháp: đọc code tĩnh, không chạy gì. Mọi dòng có `file:line`.

### Tóm tắt

- **Prod bundle không boot được**: `deploy/prod/compose.yaml` chạy `Production` nhưng đặt `Messaging__Tls: "false"`; `RabbitBrokerSettings` fail-closed nên Trip/Matching/Payment crash-loop ngay khi start.
- **Payment và Notification không có đường migrate schema cho Production**: DDL chỉ chạy trong Development/Testing, không có job nào trong `deploy/prod`; first boot hoặc 503 vĩnh viễn hoặc job fail âm thầm.
- **Health/readiness không đáng tin**: Gateway và Identity trả ready cố định; Notification chỉ có heartbeat file. Orchestrator/tunnel có thể route traffic vào service đang hỏng.
- **Lỗ hổng state machine/saga**: endpoint rescue luôn mở dù replacement transport đang tắt; Driver outbox ghi 6 loại event nhưng relay chỉ gửi 3, phần còn lại treo vĩnh viễn; Start conflict được retry không giới hạn.
- **Vận hành thiếu chốt**: không có consumer/redrive cho `.dead/.reconcile/.rejected`, không có retention cho outbox/inbox/receipt, metric backend không được export đầy đủ.

### Bảng nợ

| ID | Mức | Khu vực | Phát hiện (file:line) | Tác động | Cách sửa | Nghiệm thu | CV |
|---|---|---|---|---|---|---|---|
| BE-01 | P0 | Config/Deploy | `deploy/prod/compose.yaml:38,212,270,309,354` đặt `Production` nhưng `Messaging__Tls: "false"`; `backend/src/BuildingBlocks/Messaging/RabbitBrokerSettings.cs:68-70` ném lỗi khi `!isDevelopment && !tls`. | Matching fault ngay khi build host (`backend/src/Services/Matching/Program.cs:158-159`); Trip/Payment fault sau 3 lần thử (khoảng 20s); container restart loop, `docker compose up --wait` không bao giờ xanh. Notification lại nối plaintext vì bỏ qua validator (`NotificationMessageWorker.cs:23-28`). | Bật TLS AMQP thật (hoặc TLS proxy) và đặt `Messaging__Tls=true`; thêm boot smoke test chạy đúng artifact prod. | `docker compose -f deploy/prod/compose.yaml up --wait` xanh; 3 service giữ broker >5 phút; CI boot production config. | S |
| BE-02 | P0 | Migration/Schema | `backend/src/Services/Payment/Persistence/PaymentDatabaseInitializer.cs:14-18` và `backend/src/Workers/Notification/NotificationDatabaseInitializer.cs:14-18` chỉ chạy DDL trong Development/Testing; `deploy/prod/compose.yaml:336-430` không có migration job; schema là SQL thủ công (`payment-schema.sql:1`, `notification-schema.sql:1`). | First boot Production: Payment readiness `SELECT 1 FROM payment_operations` (`Payment/Program.cs:67`) trả 503 mãi; Notification start nhưng mọi job fail vì thiếu bảng. | Đóng gói schema thành migration versioned (EF migration hoặc Flyway/DbUp), chạy job one-shot trước service; cấm DDL runtime. | DB trắng + job migrate thì các service dùng DB ready; có test upgrade từ schema phiên bản trước. | L |
| BE-03 | P1 | Health checks | `backend/src/Gateway/Program.cs:54-56` và `backend/src/Services/Identity/Program.cs:105-106` trả ready cố định; `deploy/prod/compose.yaml:57-58` dùng `/health/ready` làm healthcheck. | Gateway/Identity được báo healthy khi DB/auth down; Caddy/compose không restart; client nhận 500/503 từ endpoint. | Readiness kiểm tra DB ping, broker consumer và cấu hình bắt buộc; tách live/ready. | Rút DB thì ready 503 trong ≤10s; khôi phục thì 200; có test host. | S |
| BE-04 | P1 | State machine/Rescue | **ĐÃ SỬA.** Bản ghi gốc: `backend/src/Services/Trip/Program.cs:212-222` chỉ bật replacement theo `ReplacementTransport:Enabled`; nhưng `backend/src/Services/Trip/Api/DriverRideEndpoints.cs:19` luôn map `/unable-to-pickup`; prod không đặt cờ (`deploy/prod/compose.yaml:196-230`). Nay `MapDriverRideEndpoints(replacementEnabled)` chỉ map route rescue khi `ReplacementTransport:Enabled=true`, đúng DEC-W11-REPLACEMENT-TRANSPORT §6 ("Default deny on both sides"); các lệnh Driver ride khác không đổi. | Driver bấm rescue thì Trip vào RECOVERING nhưng không có Matching intake/offer mới; chuyến kẹt, rider không tiếp tục được. | Gate endpoint theo cùng cờ replacement, hoặc triển khai transport trước khi mở endpoint; thêm đường hủy/hoàn tiền cho RECOVERING. | Cờ tắt thì endpoint 404/409; cờ bật thì rescue tạo offer mới trong test end-to-end. **Cờ tắt: 404 và Trip không đổi trạng thái/version/assignment (đã chạy); cờ bật: rescue → release → round+1 → offer mới → accept (đã chạy trên PostgreSQL+Redis+RabbitMQ thật).** Phần "đường hủy/hoàn tiền cho RECOVERING" vẫn là residual đã được duyệt trong DEC §"Deliberate residual", không phải lỗi. | M |
| BE-05 | P1 | Outbox/Driver | `backend/src/Services/Driver/Infrastructure/Persistence/DriverOutboxWriter.cs:20-22` ghi mọi `messageType`; `DriverTransitionEvents.cs:8-13` có 6 loại; `DriverFactRelay.cs:11-12` chỉ duyệt 3; `DriverOutboxStore.cs:122` bỏ qua row không duyệt mà không tăng attempt hay park. | `DriverAvailable/DriverOffline/DriverTripStarted/DriverTripCompleted` tồn PENDING vĩnh viễn; outbox phình, mỗi 250ms quét lại; relay health vẫn xanh. | Chỉ ghi loại có consumer, hoặc park/archive loại không gửi; thêm metric backlog và tuổi row. | Sau 1 giờ chạy bot, `driver_outbox` không còn row PENDING quá TTL; metric backlog = 0. | M |
| BE-06 | P1 | Saga/Retry | `backend/src/Services/Trip/Application/TripDriverDispatch.cs:23-27` map `Conflict` của Start thành PENDING, không giới hạn attempt; `TripDriverRecovery` chạy 5s/lần (`:45`). | Nếu Driver từ chối Start mãi (session/version lệch), Trip IN_PROGRESS còn Driver RESERVED; retry vô hạn, không review/alert. | Đếm attempt; sau N lần chuyển REQUIRES_REVIEW + metric/log; hoặc phát hiện conflict vĩnh viễn để bù trừ. | Test conflict lặp thì status REQUIRES_REVIEW sau N lần; không còn call mỗi 5s. | M |
| BE-07 | P1 | Messaging/Notification | `backend/src/Workers/Notification/NotificationMessageWorker.cs:23-28` tự tạo `ConnectionFactory`, bỏ qua `RabbitBrokerSettings`; không đọc `Messaging:VirtualHost/Tls/Hosts`, mặc định `rabbitmq:5672`. | Notification là service duy nhất nối plaintext trong prod; không fail-closed, không HA, không TLS; cấu hình lệch các service khác. | Dùng `RabbitBrokerSettings.FromConfiguration` như Trip/Payment; bật TLS và test. | Notification từ chối start khi thiếu TLS/vhost/credential trong Production; kết nối được broker TLS. | M |
| BE-08 | P1 | Auth/Rate limit | `backend/src/Services/Identity/Program.cs:65-74` chỉ rate-limit `auth-register`; `/auth/login` không có policy; `LoginAttemptLimiter.cs:22,39` giữ entry vĩnh viễn theo (identifier, IP). | Brute-force qua nhiều identifier không bị chặn; mỗi identifier mới làm dictionary phình đến OOM; multi-replica mỗi instance một budget. | Rate limit theo IP + account cho login; TTL/eviction cho limiter; chuyển state sang Redis khi >1 replica. | 10k identifier rác không làm tăng RAM vô hạn; login vượt ngưỡng bị 429; test 2 instance. | M |
| BE-09 | P1 | Admin/Audit | `backend/src/Services/Identity/IdentityEndpoints.cs:376-438` approve/enable/disable không ghi audit; `IdentityDbContext.cs:18-19` chỉ có Accounts/RefreshTokens; admin key tĩnh tại `IdentityEndpoints.cs:573-582`. | Không truy vết ai duyệt/khóa tài khoản; key lộ là toàn quyền, không rotate/audit. | Bảng audit append-only (actor, action, target, timestamp, correlation); endpoint list/read; key xoay theo env + rate limit. | Mọi thao tác admin tạo audit row; test rotate key; không có audit row thì không đổi trạng thái. | M |
| BE-10 | P1 | Config/Seed | `backend/src/Services/Trip/appsettings.json:75-78` đặt `rider-demo`, `rider-ui-1795732585@toi.local`, `rider-e2e@toi.local` là GOLD; file này load ở mọi môi trường; `MembershipService.cs:50-51` áp override trước khi tính stats. | Trong Production, account demo/e2e được GOLD vĩnh viễn, bỏ qua hạng thật; sai giá/khuyến mãi. | Chuyển override sang `appsettings.Development.json` hoặc env demo; fail startup nếu Overrides khác rỗng ở Production. | Production config rỗng Overrides; test boot Production từ chối override. | S |
| BE-11 | P1 | Auth/Driver session | `backend/src/BuildingBlocks/Security/RuntimeAuthentication.cs:66-89` nhận grant từ header `X-Driver-Session-*`; `DriverSessionRecoveryService.cs:38-62` cho chính token hiện tại tự tăng epoch và nhận session mới. | Session không nằm trong token, không ký; một client có token có thể rotate epoch, đá client khác; không device binding/revoke độc lập. | Đưa epoch/session vào access token do Identity ký, hoặc cấp grant signed ngắn hạn; recovery yêu cầu proof thiết bị. | Token cũ không dùng được sau recovery; 2 device không thể cùng online; test đổi epoch. | L |
| BE-12 | P1 | Messaging/DLQ | `backend/src/BuildingBlocks/Messaging/RabbitTopologyV1.cs:93-107` khai báo `.retry/.dead/.reconcile/.rejected`; `FailureRouter.cs:63-65` route vào đó; không có consumer/redrive/alert trong `backend/src/**`. | Message lỗi schema/domain hoặc unknown side-effect nằm im; không có cách replay; dung lượng tăng, không ai biết. | Thêm công cụ redrive có kiểm soát + dashboard/alert theo queue; viết runbook. | Redrive 1 message từ `.reconcile` thành công; alert khi depth >0 trong 5 phút. | M |
| BE-13 | P1 | Observability | `backend/src/Services/Trip/Program.cs:9-20` chỉ `WithTracing`, không `WithMetrics`; `Identity/Program.cs:11-88` không có OTel; `Gateway/Program.cs:9-20` không có metrics; appsettings chỉ có `LogLevel`, không JSON console (`Gateway/appsettings.json:1-6`). | Metric outbox/payment/trip không lên Prometheus; log text khó parse, thiếu correlation field; sự cố prod khó điều tra. | Bật `WithMetrics` + OTLP cho mọi service, thêm JSON console + scopes; gauge backlog/DLQ. | Prometheus thấy metric outbox/DLQ của Trip; log JSON có TraceId/CorrelationId. | M |
| BE-14 | P1 | Payment/Concurrency | `backend/src/Services/Payment/Persistence/PaymentRepository.cs:93` dùng `pg_advisory_xact_lock(74004001)` cho mọi lệnh Payment. | Toàn bộ authorize/capture/void tuần tự; throughput bị chặn bởi một lock toàn cục, dễ nghẽn khi nhiều trip đồng thời. | Scope lock theo operation key/trip, hoặc dùng unique constraint + optimistic state transition. | Test 50 trip song song vẫn dưới 2s; không còn lock toàn cục. | M |
| BE-15 | P1 | Data lifecycle | `backend/src/Services/Trip/Messaging/TripOutbox.cs:85` chỉ set PUBLISHED, không xóa/archive; `payment-schema.sql:28-34` payment_events append; `TripDbContext.cs:239` receipts; `notification-schema.sql:23-36` jobs. | Các bảng outbox/inbox/receipt/job tăng mãi; vacuum/index phình; backup lớn; truy vấn chậm dần. | Retention/partition theo tháng; job archive sang bảng lạnh; đặt SLO dung lượng. | Sau 30 ngày test, bảng nóng không vượt ngưỡng; restore vẫn đủ. | L |
| BE-16 | P1 | Outbox/Payment | `backend/src/Services/Payment/Persistence/PaymentOutbox.cs:40-45` luôn `next_attempt_at=now()+5s`, không max attempt/park; `Unroutable/Nacked` quay lại mãi. | Event Payment không route được sẽ ghi DB mỗi 5s vô hạn, không alert; backlog giả tạo. | Bounded attempt + park + metric/alert; redrive thủ công. | Sau 5 lần fail thì PARKED + alert; không còn write mỗi 5s. | S |
| BE-17 | P2 | Outbox/Trip | `backend/src/Services/Trip/Messaging/TripOutbox.cs:82-86` tăng `NextAttemptAt` tối đa 60s nhưng không có max attempt/park. | Row poison/unroutable giữ PENDING vĩnh viễn; metric `failed` tăng, không có trạng thái review. | Park sau N lần; tách lỗi schema/permanent; alert. | Sau N lần thì PARKED + audit; redrive được. | S |
| BE-18 | P2 | Contract versioning | `backend/src/BuildingBlocks/Messaging/MessageEnvelopeV1.cs:30-31` từ chối mọi `SchemaVersion != 1`. | Rolling deploy producer v2 thì consumer cũ dead-letter toàn bộ; không thể tiến hóa schema. | Chấp nhận 1..N với parser tương thích; unknown version vào DLQ có tag; contract test. | Consumer v1 nhận message v1, đẩy v2 vào DLQ có nhãn; deploy cuốn chiếu không mất message. | M |
| BE-19 | P2 | API contract/Error | `IdentityEndpoints.cs:590-591` chỉ `{code,message}`; `DriverEndpoints.cs:364-366` không `retryDirective/correlationId`; Gateway thêm `retryDirective` (`MobileAuthorityRoutes.cs:233-238`); Trip dùng `ErrorEnvelope`. | Client phải xử lý nhiều shape; retry semantics mơ hồ; khó log/alert theo code. | Chuẩn hóa ProblemDetails/ErrorEnvelope cho mọi service, có `code`, `retryDirective`, `correlationId`. | Contract test một shape cho 4 service; client parse được mọi lỗi. | M |
| BE-20 | P2 | API contract/Versioning | `backend/src/Gateway/MobileAuthorityRoutes.cs:28-52` map `/rides`, `/driver/...`, `/quotes` không prefix version. | Không thể chạy song song v1/v2; breaking change phải deploy đồng thời app. | Thêm `/v1` (hoặc header version) và alias cũ; deprecate có lịch. | Có route `/v1/rides`; test tương thích cả hai. | L |
| BE-21 | P2 | Pricing/Contract | `backend/src/Services/Trip/Application/CreateRideHandler.cs:86` để `quoteId` nullable; nhánh `:208-232` tự tính giá nếu thiếu quote. | Client có thể tạo chuyến không quote, giá server tính lại có thể khác preview; quote lock không bắt buộc. | Bắt buộc `quoteId` trong Production; chỉ giữ fallback có cờ dev. | Production trả 400 nếu thiếu quote; test giá khớp quote. | M |
| BE-22 | P2 | Performance/Read | `backend/src/Services/Trip/Api/DriverEarningsEndpoints.cs:182-198` load toàn bộ trip 365 ngày vào RAM; `RiderProductEndpoints.cs:331-334` load toàn bộ rating; `RedisNearbyDriverSource.cs:83-110` tới 200 HGETALL/request; không có index `trips(assigned_driver_id,...)` (`TripDbContext.cs:337-340`). | (đánh giá) Driver lâu năm/nhiều chuyến làm chậm endpoint, tốn RAM; nearby polling tạo tải Redis. | Aggregate bằng SQL/group by; phân trang; thêm index theo driver; pipeline HGETALL/MGET. | EXPLAIN dùng index; p95 earnings dưới 200ms với 10k trip; nearby dưới 50ms. | M |
| BE-23 | P2 | Time/Testability | `backend/src/Services/Trip/Application/TripWorkflow.cs:92`, `Trip/Api/CreateRideEndpoints.cs:79`, `IdentityEndpoints.cs:61`, `DriverOfferEndpoints.cs:102` dùng `DateTime.UtcNow` trực tiếp; Driver/Matching đã dùng `TimeProvider`. | Không thể test TTL/offer/refresh bằng clock giả; lệch clock giữa node ảnh hưởng quote/offer; test dễ flaky. | Inject `TimeProvider` vào Trip/Identity/Payment; thay toàn bộ call site. | Không còn `DateTime.UtcNow` trong application/domain; test TTL bằng FakeTimeProvider. | M |
| BE-24 | P2 | Realtime/Capacity | `backend/src/Services/Trip/Api/TripSnapshotStream.cs:30-31,79-83` poll DB 1s/lần/connection; `TripRealtimeEndpoints.cs:121` chạy vòng này; Gateway nhận `Last-Event-ID` nhưng Trip không dùng (`MobileAuthorityRoutes.cs:113`). | (đánh giá) N rider mở app là N query/giây vào Trip DB; reconnect không replay event, client có thể bỏ lỡ trạng thái. | Cache snapshot/version theo trip, chỉ query khi có notify; hỗ trợ `Last-Event-ID` hoặc trả full snapshot khi reconnect. | 100 SSE connection dưới 10 query/giây; reconnect nhận snapshot mới nhất. | M |
| BE-25 | P2 | Migration/Rollout | `backend/src/Services/Trip/Messaging/TripMessageWorker.cs:45` luôn `MigrateAsync` khi messaging bật; `deploy/prod/compose.yaml:218` bật `DatabaseMigrate__OnStartup`; `Identity/Program.cs:92-98` cũng migrate on startup. | Migration gắn vào startup; nhiều replica có thể tranh lock/rollout lâu; rollback app không rollback schema. | Tách job migrate một lần trước deploy; service chỉ verify schema version; blue/green. | Deploy 2 replica không deadlock; app không tự migrate khi cờ tắt. | M |
| BE-26 | P2 | Health/Notification | `backend/src/Workers/Notification/Program.cs:76` chỉ có `/health/live`; `compose.yaml:278-279` healthcheck dựa file `/tmp/notification-heartbeat`. | DB/broker/FCM chết vẫn healthy; container không restart; notification mất mà không ai biết. | Thêm `/health/ready` kiểm tra DB + consumer subscription; healthcheck dùng endpoint. | Dừng DB thì ready 503; consumer mất kết nối thì 503. | S |
| BE-27 | P2 | Test debt | `backend/tests/Identity.Tests/IdentityTestHost.cs:40` chạy `Development` dù bật production slice; `backend/tests/Gateway.Tests/HealthTests.cs:25-30` chỉ test ready 200; `backend/tests/Trip.Tests/Integration/CreateRideMigrationTests.cs:23-51` chỉ migrate DB trắng. | (đánh giá) Không có test boot đúng `Production` + config thật; không test upgrade schema có dữ liệu; lỗi như BE-01/BE-02 lọt. | Thêm smoke test `docker compose` prod config; test migration từ snapshot phiên bản trước có row; contract test liên service. | CI chạy 1 job boot prod config; migration upgrade test pass với dữ liệu mẫu. | L |
| BE-28 | P1 | Cash/Receipt truth | `backend/src/Services/Trip/Api/RiderProductEndpoints.cs:188-202` đặt `chargedMinor = total` cho mọi trip COMPLETED và `paymentStatus` CASH thành `NOT_AUTHORIZED`; `MembershipService.cs:78` coi CASH COMPLETED là đã trả. | (đánh giá) Receipt có thể hiển thị đã thu tiền trước khi tài xế xác nhận; membership/earnings tính chuyến chưa thu tiền là đã trả. | Thêm trạng thái `CASH_COLLECTED/CASH_NOT_CONFIRMED`, chỉ set `chargedMinor` khi có xác nhận; endpoint mark-paid có audit. | CASH COMPLETED hiển thị chưa thu; không lên hạng/earnings trước xác nhận; test CASH + terminal. | M |

### 5 việc phải làm trước prod

1. **Sửa BE-01 và boot đúng artifact prod trong CI/staging.** Vì `deploy/prod/compose.yaml` hiện không thể `up --wait`: Trip/Matching/Payment fail-closed vì Rabbit TLS false. Phải chứng minh bằng một job boot thật, không chỉ `docker compose config`.
2. **Làm migration Production cho Payment/Notification (BE-02, BE-25).** Vì first boot hiện hoặc 503 vĩnh viễn (Payment) hoặc chạy job trên bảng không tồn tại (Notification). Chuyển DDL sang migration versioned, chạy one-shot trước service.
3. **Thay readiness giả bằng readiness thật (BE-03, BE-26).** Vì healthcheck đang là cửa ngõ để Caddy/compose tin service còn sống; Gateway/Identity/Notification có thể xanh khi DB/broker đã chết.
4. **Đóng lỗ hổng rescue và state machine (BE-04, BE-05, BE-06).** Vì một thao tác rescue của Driver có thể đưa chuyến vào RECOVERING không lối ra; outbox Driver treo vĩnh viễn; Start conflict retry không giới hạn mà không có review.
5. **Dựng DLQ/redrive + retention + metric trước pilot (BE-12, BE-15, BE-16, BE-17).** Vì hiện không có cách thấy, replay hay dọn message lỗi; outbox/inbox tăng mãi và Payment outbox retry mỗi 5s vô hạn.

### Không kết luận được

- Throughput/latency thật của SSE 1s/connection, Matching một worker và Payment global lock: cần load test trên topology prod.
- Hành vi khi broker/DB partition hoặc commit-ack ambiguity: test hiện dùng fault point, chưa có chaos test trên container thật.
- Upgrade schema từ dữ liệu Production thật: test hiện chỉ migrate DB trắng hoặc DB test; không chứng minh được thời gian lock/backfill.
- TLS nội bộ, Caddy, certificate rotation và việc `Messaging__Tls` có được ops override ngoài compose hay không.
- FCM deliverability, rate limit của Google và hành vi token rotation ngoài process.
- Query plan/index thật trên dữ liệu lớn: không có `EXPLAIN` hay statistics của prod.
- Tính đầy đủ của secret hygiene trong `.env`/host deploy: file untracked, không đọc giá trị.

## 4. Nợ bảo mật & riêng tư
> Phương pháp: đọc code/config tĩnh, không quét mạng, không chạy gì. Mọi dòng có `file:line`.

### Tóm tắt
- **P0 chặn launch (4 mục):** admin API công khai, auth không rate limit, refresh token Android trong cloud backup, thiếu consent/retention/xoá dữ liệu. SEC-01 (SSRF) đã hạ xuống P1 sau test local — xem ghi chú đầu tài liệu.
- **P1:** MFA verify không bị giới hạn; refresh token không có phát hiện tái sử dụng; secret thật nằm trong worktree bàn giao; backup chứa PII + `.env.prod` nhưng mặc định không mã hoá; toạ độ gửi thẳng tới Nominatim; log edge ghi query chứa toạ độ; release APK còn demo password/URL mặc định; không chống mock GPS; tunnel hiện tại bỏ qua Caddy.
- **Đã đạt:** JWT kiểm tra đủ issuer/audience/lifetime/alg/signing key (`BearerBaseline.cs:31-40`); PBKDF2-HMAC-SHA512 210k (`IdentityPasswordHasher.cs:11-17`); MFA secret AES-256-GCM (`MfaSecretProtector.cs:46-64`); IDOR trip/receipt/chat đã chặn theo owner/assignment (`CreateRideEndpoints.cs:175-190`, `RiderProductEndpoints.cs:168-171`, `TripChatService.cs:417-437`); chat có flood guard 20 tin/phút (`TripChatRateLimiter.cs:13-33`); Caddy có HSTS/CSP/body cap (`Caddyfile:51-63`); prod chỉ mở 80/443 (`deploy/prod/compose.yaml:468-472`); manifest chỉ xin INTERNET/location/FGS/notification, không có background location, WebView hay service exported (`AndroidManifest.xml:6-14,35-45`).
- **Không thấy:** SQL injection (EF/Dapper parameterized, `TripRepository.cs:211-218`), deserialization nguy hiểm (chỉ `JsonElement`), file upload, prompt/LLM, hay secret production hard-code trong source; không có nghĩa là đã an toàn khi chạy thật.

### Bảng nợ

| ID | Mức | Khu vực | Phát hiện (file:line) | Rủi ro | Cách sửa | Nghiệm thu | CV |
|---|---|---|---|---|---|---|---|
| SEC-01 | P1 | Gateway / SSRF | `MobileAuthorityRoutes.cs:64-74` dựng `new Uri(address, Path+Query)` rồi chỉ kiểm tra `target.AbsolutePath`; `:81-83` forward `Authorization`, `Idempotency-Key`, `X-Identity-Admin-Key`; SSE tương tự `:105-114` | Path `//host/...` đổi host đích (.NET `Uri` đã xác nhận), allowlist vẫn qua vì chỉ so path; lộ bearer/admin key ra host ngoài, SSRF nội bộ (đánh giá: cần xác nhận Kestrel/Caddy chấp nhận `//`) | Từ chối path bắt đầu `//` trước khi tạo Uri; so `Scheme/Host/Port` với base; dựng URL bằng `UriBuilder` và allowlist trên `Request.Path` gốc | `curl --path-as-is 'https://host//attacker/rides'` trả 404, không có DNS/outbound tới attacker; unit test path `//`, `%2f%2f`, `\\` | S |
| SEC-02 | P0 | AuthN / rate limit | `IdentityEndpoints.cs:60,72-73,570-571` khoá lockout theo `RemoteIpAddress`; `Identity/Program.cs:62-84` chỉ có policy `auth-register`, không có cho login/refresh/MFA; không có `UseForwardedHeaders` (grep toàn backend = 0); `LoginAttemptLimiter.cs:5-10` state in-process | Sau Caddy mọi client cùng IP => 5 lần sai khoá **toàn bộ** tài khoản 15 phút (DoS tài khoản); credential stuffing không bị chặn; dictionary lockout phình theo identifier | Bật `UseForwardedHeaders` với KnownProxies/Networks + `trusted_proxies` của Caddy; limiter theo IP+account dùng Redis; thêm policy login/refresh/MFA; backoff + CAPTCHA khi rủi ro | 6 lần sai từ IP A chỉ khoá A; IP B vẫn login; flood login trả 429; không tăng RAM vô hạn | M |
| SEC-03 | P0 | Admin / AuthZ | `IdentityEndpoints.cs:312-511` (create/approve/enable/disable/MFA) chỉ kiểm tra `X-Identity-Admin-Key`; `:573-582` so key tĩnh; `Caddyfile:73-76` public `/auth/*`; `docs/09-status-roadmap-and-decisions.md:124` thừa nhận admin lộ ở edge | Key tĩnh dùng chung, không audit actor/time/reason, không RBAC/MFA/lockout/rate limit; lộ key = tạo/duyệt/khoá tài khoản, chiếm tài xế | Chặn `/auth/accounts*` ở Caddy theo mặc định; admin JWT role `Admin` + MFA + RBAC; audit append-only; rate limit + IP allowlist/VPN; rotation định kỳ | Request admin từ Internet trả 404; mọi thao tác có audit; rotate key không downtime; test leo quyền | M |
| SEC-04 | P0 | Android / token at rest | `AndroidManifest.xml:18` `allowBackup="true"`; `res/xml/backup_rules.xml:3` và `res/xml/data_extraction_rules.xml:4,7` chỉ loại `driver_lifecycle_session`; token nằm plaintext trong `auth_tokens` (`AuthTokenStore.kt:49-103,121-123`) | Refresh token 30 ngày + access token bị đưa vào cloud backup/device transfer; khôi phục sang máy khác = chiếm tài khoản, không cần root | `allowBackup=false` hoặc loại `datastore/auth_tokens.preferences_pb`; dùng Android Keystore/EncryptedSharedPreferences; rotate session khi restore | Cloud backup/`adb backup` không có token; restore máy 2 bắt đăng nhập lại; kiểm tra Android 12-16 | S |
| SEC-05 | P0 | Privacy / PII | `IdentityEndpoints.cs:44-47` không có route xoá/export; `TripChatService.cs:107-110` lưu nội dung chat vô hạn; `RiderProductEndpoints.cs:168-171` lưu toạ độ đón/trả; `AuthChrome.kt:442` chỉ có câu consent dạng text, không checkbox/log; `backup.sh:9-11,85` backup chứa PII + env | Không có consent record, privacy policy, DPIA/DPO, retention, xoá/anonymize; vi phạm quyền dữ liệu (Luật 91/2025 + NĐ 356/2025; xem `05-product-legal.md` LEG-04/05/06/07) | Privacy policy + checkbox consent versioned + consent log; `DELETE /auth/me` + export; retention TTL cho chat/trip/location; DPIA/DPO; xử lý ngoại lệ lưu trữ hợp đồng | Có consent record; xoá được trong app/web; job retention có báo cáo; DPIA được duyệt | M/L |
| SEC-06 | P1 | MFA | `IdentityEndpoints.cs:119-151` verify TOTP không limiter, không đếm failure; `Totp.cs:43-57` chấp nhận ±1 step, không chống replay; enroll trả secret (`:457-471`) | Brute force 6 số online không giới hạn; dùng lại code trong 30-90 giây; nếu admin bật MFA vẫn có thể bị chiếm | Rate limit theo account+IP, lockout, lưu step đã dùng, alert; yêu cầu MFA cho thao tác admin | 5 code sai trả 429/423; cùng code không dùng lại; log có audit | S |
| SEC-07 | P1 | Refresh token | `IdentityEndpoints.cs:153-191` token revoked chỉ trả 401, không revoke family/descendant; `IdentityProductionOptions.cs:189-197` refresh 32 byte, hash SHA-256 | Refresh token bị đánh cắp có thể dùng song song; reuse không bị phát hiện, không đăng xuất các thiết bị khác; thời hạn 30 ngày | Token family + reuse detection (reuse => revoke toàn family + alert); device binding; revoke khi đổi mật khẩu/disable; cân nhắc refresh 7-14 ngày | Reuse token đã rotate => toàn bộ family bị revoke; test 2 thiết bị | M |
| SEC-08 | P1 | Secrets / worktree | Có giá trị nhạy cảm tại `.env:5` và `.env:65-67`; `android/keystore.properties:3,5`; các file này đã được gitignore (`.gitignore:17-19,30`) nhưng đang nằm trong worktree bàn giao tạm | Worktree `%TEMP%`/bản copy/backup/ticket có thể lộ DB, signing key, admin key, MFA key, keystore password; không có secret manager/rotation tự động | Chuyển sang secret manager/CI secret; rotate toàn bộ; keystore + password tách offline; hạn chế ACL; quét worktree trước handoff | Không còn secret trong worktree; rotation có receipt; chỉ còn placeholder/reference | M |
| SEC-09 | P1 | Backup / data at rest | `scripts/deploy/backup.sh:9-11,43,85,131` đóng gói toàn bộ DB + `env.prod` + role passwords; GPG chỉ là tuỳ chọn (`deploy/prod/.env.prod.example:133-136`) | Archive plaintext chứa PII + signing/admin/FCM key; mất ổ/USB/backup = toàn bộ hệ thống; offsite mặc định tắt | Mã hoá mặc định (age/GPG), offsite, key ngoài host; retention; restore drill định kỳ; tách quyền đọc backup | Mọi archive được mã hoá; key không cùng host; restore drill đạt RPO | M |
| SEC-10 | P1 | Privacy / third party | `PlaceGeocoder.kt:128-169,193-200` gửi toạ độ chính xác tới `nominatim.openstreetmap.org`; dùng ở `RiderActiveTripScreen.kt:130`; tile `RideMapStyle.kt:19-20` gọi OpenFreeMap; không có proxy/DPA/consent | Rò rỉ vị trí người dùng + IP sang bên thứ ba nước ngoài trước khi có consent; không kiểm soát retention/vendor | Proxy geocode qua backend (cache, che IP), hoặc self-host; DPA + data map; consent + privacy policy; fallback không gửi toạ độ | App chỉ gọi domain của mình cho geocode; có DPA/DPIA; test không có request trực tiếp Nominatim | M |
| SEC-11 | P1 | Logging / PII | `Caddyfile:65-68` log toàn bộ URI; endpoint `NearbyDriversEndpoint.cs:14-22` nhận `lat/lon` qua query; `deploy/prod/compose.yaml:31-35` giữ 5×10 MB log | Toạ độ rider và query nhạy cảm nằm trong log edge/ops; truy cập log = xem lịch sử vị trí; không redaction/retention ngắn | Redact query của endpoint vị trí; log có cấu trúc chỉ giữ route/status; retention ngắn + ship log có kiểm soát; test grep `lat=` | Sau fix, grep log không còn toạ độ; log retention được cấu hình; audit truy cập log | S |
| SEC-12 | P1 | Android release config | `android/app/build.gradle.kts:58-62` nhúng giá trị mặc định `IDENTITY_DEMO_PASSWORD` vào mọi variant; `:67-76` mặc định URL `http://10.0.2.2`; `TransportConfig.kt:13-22`; demo chỉ dùng khi debug (`AppContainer.kt:94-105`) nhưng chuỗi vẫn nằm trong APK | Release build thiếu `-P...` sẽ trỏ loopback HTTP và fail login; demo password nằm trong APK (R8 tắt), bị quét/khai thác nếu môi trường demo bật | Chỉ định nghĩa demo field trong `debug` buildType; fail release nếu URL không HTTPS hoặc loopback; bỏ default; CI assert chuỗi cấm | APK release không còn demo password/`10.0.2.2`; build fail nếu URL http; test fresh install qua 4G | S |
| SEC-13 | P1 | Abuse / location | `AndroidLocationSource.kt:131-150` dùng `LocationManager`, không kiểm tra `isMock`; `LocationIngest.cs:21-32` chỉ validate cấu trúc; `DriverLocationIngressService.cs:20-46` chỉ freshness/sequence | Tài xế dùng mock GPS để nhận cuốc/hoàn tất mà không di chuyển; trip farming; gian lận cước/cash; không có device binding/velocity | Phát hiện mock/root/emulator, device fingerprint, server-side plausibility (tốc độ/khoảng cách), velocity + self-dealing checks, ban/audit | Mock location bị từ chối; chuyến bất thường bị cảnh báo; có audit/ban; test mock app | M |
| SEC-14 | P1 | Edge / tunnel | `docs/10-HANDOFF.md:71-80` quick Cloudflare Tunnel trỏ thẳng gateway `127.0.0.1:8090`; các header/body cap chỉ có ở Caddy (`Caddyfile:48-63`) | Endpoint pilot hiện tại bỏ qua HSTS/CSP/body cap/ACL của Caddy; admin API càng lộ; URL đổi mỗi restart | Tunnel tới Caddy, không tới gateway; Cloudflare Access/rate limit; khoá gateway chỉ nội bộ; named tunnel + domain | Public 443 chỉ vào Caddy; header kiểm tra đủ; gateway không truy cập trực tiếp được | S |
| SEC-15 | P2 | Service-to-service | `mint-service-tokens.sh:20` mặc định 90 ngày; `:112-128` HS256 cùng signing key; `BearerBaseline.cs:31-40`; token trong `deploy/prod/compose.yaml:205,261,313` | Token service tĩnh, dài hạn, không revoke/refresh; lộ token = giả mạo Trip/Driver/Matching; cùng key với user token | Token ngắn hạn + mTLS/client credential; key/audience riêng; rotation có kế hoạch; monitoring | Token service hết hạn ≤1h; rotate không cần restart toàn stack; token cũ bị từ chối | M |
| SEC-16 | P2 | Internal transport / DB | `deploy/prod/compose.yaml:25-27` Redis không AUTH; `:212,270,309,354` `Messaging__Tls: "false"`; Postgres volume không mã hoá (`:93-97`) | Container bị chiếm có thể đọc GEO cache, publish event giả, nghe message; ổ DB bị lấy = đọc PII; defense-in-depth yếu | Redis ACL + TLS; Rabbit TLS; network policy; mã hoá volume (LUKS) hoặc mã hoá cột PII; không dùng chung user `ride` | Redis từ chối lệnh không auth; Rabbit chỉ TLS; volume mã hoá; test publish/consume | M |
| SEC-17 | P2 | Android R8 / CI | `android/app/build.gradle.kts:93-106` tắt `isMinifyEnabled`/R8; `.github/workflows/android.yml:49-75` lại yêu cầu `minifyReleaseWithR8` + mapping | APK không obfuscate, lộ symbol/chuỗi/URL; CI release sẽ fail hoặc gate R8 không chạy; docs đã biết (`docs/09:124`) | Bật R8 full mode + proguard rules; giữ mapping offline; sửa CI khớp; verify APK | Task R8 chạy; mapping tồn tại; CI xanh; APK không còn demo string | S |
| SEC-18 | P2 | Supply chain | `deploy/prod/compose.yaml:444` `valhalla:latest`; `backend/Dockerfile:6,13` tag không digest; Actions dùng tag (`android.yml:14-31`); không thấy `packages.lock.json`/SBOM | Image/action mutable, dependency trôi; không có dependency scan/SBOM; khó truy vết supply-chain | Pin digest/SHA; lockfile; Dependabot/Renovate; `dotnet list package --vulnerable`; Syft SBOM trong CI | Toàn bộ image/action pin digest/SHA; SBOM artifact; 0 high vuln | M |
| SEC-19 | P2 | CI / governance | `docs/10-HANDOFF.md:349-357` xác nhận không branch protection/CI/Dependabot/secret scanning; workflow không đặt `permissions:`; `scan-secrets.sh:4-13` chỉ quét tracked + pattern hẹp | Push thẳng main, không review; secret scan bỏ sót password/DB URL; token GITHUB mặc định quyền rộng | Branch protection + required checks; `permissions: read-all`; gitleaks full history + push protection; Dependabot | PR bắt buộc; secret scan chặn; token read-only; CI xanh | M |
| SEC-20 | P2 | Android network | Main manifest không có `networkSecurityConfig` (`AndroidManifest.xml:16-25`); config cleartext chỉ ở debug (`network_security_config.xml:3-8`); `HttpClientFactory.kt:36-56` không có `CertificatePinner` | Không pin cert; CA giả trên Wi-Fi công cộng/rooted device có thể MITM; debug config chứa IP LAN | Pin SPKI (có backup pin), network config base chặn cleartext, bỏ IP LAN khỏi debug; quy trình rotate pin | Proxy với user CA fail; release chặn cleartext; pin rotate có runbook | M |
| SEC-21 | P2 | Abuse / account | `IdentityEndpoints.cs:247-310` register mở, không OTP/email/phone; `:259-263` mật khẩu tối thiểu 8; `:272-275` trả 409 => enumeration; `PromoCatalog.cs:36-49` promo tĩnh; `CreateRideEndpoints.cs:22` không velocity | Tạo tài khoản ảo, promo farm, trip farming, self-dealing; enumeration tài khoản; mật khẩu yếu | OTP/phone verification; password policy + breach check; response register generic; promo redemption theo user/trip + budget; velocity/device binding | Tài khoản chưa verify không đi được; promo 1 lần/user; register không lộ tồn tại; test velocity | M |
| SEC-22 | P2 | Session hygiene | `IdentityEndpoints.cs:193-212` logout chỉ revoke refresh; access token 15 phút (`IdentityProductionOptions.cs:25`); disable revoke refresh nhưng access còn hiệu lực; `RuntimeAuthentication.cs:66-92` fallback header cho Driver session | Token bị đánh cắp vẫn dùng được tới 15 phút sau logout/disable; header grant làm tăng bề mặt, khó audit | Kiểm tra account status/token version ở thao tác nhạy cảm; denylist `jti` ngắn hạn; đưa session claim vào token, bỏ header fallback khi có thể | Logout/disable => token cũ 401 trong <1 phút; bỏ header grant; test thiết bị 2 | M |
| SEC-23 | P2 | Notification abuse | `Workers/Notification/Program.cs:79-91` cho user tự chọn `installation` GUID; `NotificationPipeline.cs:12-24` không rate limit; `:93-100` FCM token plaintext | User đăng ký nhiều installation => phình DB/job/FCM; token thiết bị lộ nếu DB lộ; không cap | Rate limit theo account/IP; cap số installation; mã hoá token; prune inactive; audit | >N đăng ký/phút trả 429; cap; token mã hoá; job inactive được dọn | S |
| SEC-24 | P2 | Container hardening | `backend/Dockerfile:13-21` không `USER`, chạy root; `deploy/prod/compose.yaml:53-54` chỉ `no-new-privileges`, không drop cap/read-only | RCE trong container chạy root, dễ pivot; thiếu defense-in-depth | Non-root user, read-only rootfs, drop ALL caps, seccomp, resource limit; tách network theo service | `id` non-root; ghi ngoài `/tmp` fail; caps drop; test RCE giả lập | S |
| SEC-25 | P2 | Android / PIN privacy | `MainActivity.kt:20-26` không đặt `FLAG_SECURE`; màn hình PIN/chat có thể lộ qua screenshot/recents; `PickupPinPrivacy.cs:48-64` có guard nhưng không thấy caller production (chỉ test) | PIN pickup, nội dung chat, toạ độ hiện trên ảnh chụp/recents; guard PIN không được áp dụng thực tế | `FLAG_SECURE` cho màn hình PIN/chat/thanh toán; wire `PickupPinPrivacy` vào log/trace sink; che notification | Screenshot/recents trên màn hình PIN bị chặn; log/trace không có PIN; test TalkBack/screenshot | S |

### Chặn prod (P0)

> SEC-01 đã hạ xuống P1 sau test local; dòng dưới giữ lại để không quên test ở edge (Caddy + quick tunnel).
Chỉ các mục dưới đây phải xong trước khi mở cho người dùng công khai; các mục P1/P2 có thể theo sau nhưng phải có owner/ngày.

- **SEC-01 — Gateway SSRF/lộ token (P1 sau test local):** `//`, `%2F`, `/..//` đều bị Kestrel trả 404 trước handler trên gateway local, nên chưa khai thác được. Vẫn phải chặn path bắt đầu `//` + so host đích trước khi forward header auth, và test lại trên Caddy/quick tunnel trước khi đóng.
- **SEC-02 — Auth rate limit/IP:** phải có `ForwardedHeaders` tin cậy + limiter theo IP/account cho login/refresh/MFA; nếu không, attacker khoá được tài khoản tài xế hàng loạt và credential stuffing không bị chặn.
- **SEC-03 — Admin API:** phải đóng `/auth/accounts*` ở edge hoặc thay bằng admin JWT + MFA + RBAC + audit; không được để key tĩnh công khai là tuyến phòng thủ duy nhất.
- **SEC-04 — Android backup token:** phải loại `auth_tokens` khỏi backup/device transfer hoặc tắt `allowBackup`; refresh token 30 ngày không được rời app-private store.
- **SEC-05 — Privacy/PII:** phải có privacy policy/consent log, đường xoá/export, retention job và DPIA/DPO trước khi xử lý dữ liệu người dùng thật (chi tiết pháp lý tại `05-product-legal.md`).

### Checklist bảo mật tối thiểu trước prod
- [ ] Rotate toàn bộ secret từng nằm trong worktree `.env`/`keystore.properties` (DB, Rabbit, JWT signing, admin, MFA, FCM, keystore); lưu trong secret manager; xác nhận giá trị cũ bị từ chối.
- [ ] Fix và test SEC-01 bằng `curl --path-as-is`; thêm unit test cho `//`, `%2f%2f`, `\\`; đảm bảo `Authorization` không rời host tin cậy.
- [ ] Bật `ForwardedHeaders` với KnownProxies/Networks; rate limit login/refresh/MFA/admin; test 2 IP độc lập.
- [ ] Đóng admin API ở Caddy hoặc triển khai admin JWT + MFA + RBAC + audit append-only; test từ Internet trả 404.
- [ ] Android: `allowBackup=false` hoặc loại `auth_tokens`; dùng Keystore; verify cloud backup/device transfer không có token.
- [ ] Thêm lockout + replay protection cho MFA verify; test 5 code sai và dùng lại code.
- [ ] Triển khai refresh token family/reuse detection; test reuse làm revoke toàn family và đăng xuất thiết bị khác.
- [ ] Mã hoá backup mặc định + offsite; diễn tập restore trên máy khác; không để key giải mã cùng host.
- [ ] Publish privacy policy/ToS; checkbox consent + consent log; `DELETE /auth/me`/export; retention TTL cho chat/trip/location; DPIA/DPO.
- [ ] Android: pin cert (có backup pin) + network security config base; test MITM bằng proxy cài CA người dùng.
- [ ] Bật R8, sửa CI release khớp; quét APK không còn demo password/loopback/`ToiDemoActivity`; lưu mapping offline.
- [ ] Pin digest image + SHA cho Actions; thêm lockfile, Dependabot, dependency scan, SBOM.
- [ ] Chạy pentest trước launch: authz/IDOR, SSRF, rate limit, mobile (backup/pin/mock GPS), admin; fix toàn bộ critical/high.
- [ ] Redact toạ độ/PII khỏi log edge/service; cấu hình retention + ship log có kiểm soát.
- [ ] Container non-root + read-only rootfs + drop caps; Redis ACL/TLS, Rabbit TLS; test publish/consume sau thay đổi.

### Không kết luận được
- **SEC-01 trên edge thật:** test local (Kestrel, 27/11) không tái hiện; vẫn cần `curl --path-as-is` qua Caddy và quick tunnel vì hành vi chuẩn hoá path có thể khác nhau.
- **Hành vi rate limit/lockout thật** phụ thuộc số replica Identity, cấu hình proxy và việc Caddy có ghi/forward `X-Forwarded-For` đúng; cần test tải và 2 IP.
- **Backup cloud Android** phụ thuộc OEM/Android 12-16, tài khoản Google và cài đặt người dùng; cần `adb backup`/restore thật trên máy sạch.
- **Pin/cert và root/emulator** cần test trên thiết bị thật với proxy MITM, mock location app, Magisk; không thể kết luận chỉ từ manifest.
- **Admin key có từng lộ** qua log/CI/artifact lịch sử hay không cần rà git history, log cũ, ảnh chụp và phiên bản APK đã phát; không có bằng chứng trong cây hiện tại.
- **Mức độ lạm dụng promo/trip farming** cần dữ liệu vận hành thật; code hiện tại chưa có redemption/velocity nên chưa thể đánh giá thiệt hại.
- **Không có pentest động** cho SSRF, IDOR, race condition, JWT/replay, mobile; các kết luận trên là static review.

## 5. Nợ Android

> Phương pháp: đọc code tĩnh và artifact build có sẵn (APK/metadata/BuildConfig); không build, không chạy thiết bị, không adb. Mọi phát hiện có `file:line`; số đo APK là đọc trực tiếp file, không suy diễn.

### Tóm tắt

- **P0 sản phẩm:** Driver Home không có cơ chế phát hiện offer. Card "Chuyến mời hiện tại" là text tĩnh (`android/presentation/src/main/java/dev/ridehailing/mobile/presentation/driver/home/DriverHomeScreen.kt:680,1012-1018`), `DriverHomeViewModel` không có `DriverOfferRepository` (`DriverHomeViewModel.kt:56-64`), FCM bỏ data-only (`android/app/src/main/java/dev/ridehailing/mobile/notification/ToiFirebaseMessagingService.kt:52-53`). Tài xế phải tự bấm "Xem chuyến mời".
- **P0 phát hành:** APK v1.2.1 nhúng quick tunnel (`android/app/build/generated/source/buildConfig/release/dev/ridehailing/mobile/BuildConfig.java:13-15`); tunnel đổi là app chết, phải build lại (`docs/10-HANDOFF.md:79`). Bản release còn chứa mật khẩu demo (`BuildConfig.java:17`) và versionCode 2/versionName 1.1.0 (`BuildConfig.java:10-11`).
- **P1 vị trí:** chỉ chọn một provider, không fallback GPS→network (`android/data/src/main/java/dev/ridehailing/mobile/data/location/AndroidLocationSource.kt:164-170,273`; `presentation/.../rider/booking/location/RiderDeviceLocationProvider.kt:100-111`); rider dùng last-known không giới hạn tuổi (`RiderDeviceLocationProvider.kt:107-111`); không phát hiện mock/accuracy (`AndroidLocationSource.kt:246-259`).
- **P1 phiên/release:** token plaintext và nằm trong backup (`AndroidManifest.xml:18`; `res/xml/backup_rules.xml:3`; `data/.../auth/AuthTokenStore.kt:49-51,95-96`); 401 runtime không đưa về login; R8 tắt nhưng CI đòi R8/mapping (`.github/workflows/android.yml:56,69-84`; `android/app/build.gradle.kts:98-102`).
- **P2 chất lượng:** chuỗi hard-code, còn tiếng Anh trong UI (`app/src/main/res/values/strings.xml:3`; `DriverHomeViewModel.kt:1226,1241-1257`); chat poll 2s không backoff (`TripChatScreen.kt:101-112,814`); APK 57.830.902 byte với 4 ABI (`docs/RELEASE-NOTES-v1.2.1-pilot.md:60`). Đã kiểm và không thấy nợ ở FGS type/permission (`AndroidManifest.xml:35-38`), cleartext chỉ debug (`app/src/debug/AndroidManifest.xml:4-5`), refresh single-flight (`AuthSessionManager.kt:25,39-43`), polling lifecycle-aware (`AutoRefreshEffect.kt:66-81`).

### Bảng nợ

| ID | Mức | Khu vực | Phát hiện (file:line) | Tác động | Cách sửa | Nghiệm thu | CV |
|---|---|---|---|---|---|---|---|
| AND-01 | P0 | Offer discovery | `DriverHomeScreen.kt:680` luôn render card tĩnh `:1012-1018`; `DriverHomeViewModel.kt:56-64` không có offer repo, chỉ đọc `/driver/state` (`:306-318,395-410`); FCM bỏ message data-only (`ToiFirebaseMessagingService.kt:52-53`), notification không content intent (`:60-69`); router chưa nối (`NotificationRouteCoordinator.kt:24`). | Tài xế online ngồi Home không biết có offer, phải tự mở màn hình; matching foreground không chạy; FCM data-only càng làm mất tín hiệu. | Poll `/driver-offers/current` 2–5s khi AVAILABLE + foreground, backoff; banner + auto-open; FCM data + PendingIntent/deep link; nối `NotificationRouteCoordinator`. | Hai máy: rider tạo → Home driver hiện banner ≤5s không bấm; accept → PIN; app nền/killed nhận push mở đúng offer; tắt FCM vẫn thấy offer. | L |
| AND-02 | P0 | Endpoint/release | `android/app/build.gradle.kts:67-76` mặc định `http://10.0.2.2:8080/` và `:8081`; APK hiện tại nhúng `trycloudflare` (`BuildConfig.java:13-15`); `docs/10-HANDOFF.md:79` xác nhận đổi tunnel phải build lại. | Tunnel restart là mọi request fail; build thiếu `-P` rơi về HTTP loopback và bị cleartext chặn, nhưng build vẫn "thành công". | Domain/named tunnel cố định; release fail-fast nếu URL rỗng/http/loopback/trycloudflare; remote config hoặc màn hình nhập server URL; health check trước release. | `assembleRelease` fail khi thiếu URL HTTPS; restart edge không cần build lại; quét APK không còn `10.0.2.2`/`trycloudflare`. | M |
| AND-03 | P0 | Receipt/tiền | `RiderTripHistoryReceiptSheet.kt:336-339` luôn hiện "Đã thu" với `chargedMinor`; trạng thái có thể chỉ `AUTHORIZED` (`:741-749`). | Rider tin đã thu tiền khi mới uỷ quyền; tranh chấp, đối soát sai; trái cam kết CASH-only. | Nhãn theo `paymentStatus`: chỉ "Đã thu" khi CAPTURED/COLLECTED; AUTHORIZED là "Đã uỷ quyền"; thêm trạng thái cash chưa xác nhận. | CASH AUTHORIZED hiện "Chưa thu"; CAPTURED hiện "Đã thu"; unit test cả 2 trạng thái + screenshot. | S |
| AND-04 | P1 | Token at rest/backup | `AndroidManifest.xml:18` `allowBackup=true`; `res/xml/backup_rules.xml:3` và `data_extraction_rules.xml:3-7` chỉ loại `driver_lifecycle_session.preferences_pb`; token lưu plain DataStore (`AuthTokenStore.kt:49-51,95-96`). | Cloud backup/device transfer có thể khôi phục refresh token 30 ngày sang máy khác; root/adb backup đọc được; không có Keystore. | Loại `datastore/auth_tokens.preferences_pb` (và `driver_accept`/`recovery_preferences` nếu không cần) hoặc `allowBackup=false`; mã hoá token bằng Android Keystore (AES-GCM/Tink). | Restore sang máy sạch không có token; file token không đọc được nếu thiếu Keystore; logout xoá sạch. | M |
| AND-05 | P1 | Location provider | `AndroidLocationSource.kt:164-170` chọn đúng một provider; GPS được ưu tiên nếu enabled (`:356-368`); chỉ provider đó được đăng ký (`:273`). `RiderDeviceLocationProvider.kt:100-106` thử GPS trước trong một timeout; `:125-133` chỉ trả provider enabled. | Trong nhà/đô thị GPS bật nhưng không có fix → GoOnline timeout 10s (`RealDriverRepository.kt:93-101`) dù network fix sẵn có; rider không lấy được fix mới, rơi về last-known. | Đăng ký GPS + network song song, hoặc fallback sau 3–5s; timeout riêng từng provider; telemetry provider/accuracy. | Máy trong nhà GPS on/network on → GoOnline <10s; GPS off/airplane fail đúng; unit test fallback. | M |
| AND-06 | P1 | Stale fix (rider) | `RiderDeviceLocationProvider.kt:107-111` lấy last-known mới nhất, không giới hạn tuổi/accuracy; `:177-182` chỉ copy `time`. Driver có gate 110s (`AndroidLocationSource.kt:98`). | Pickup có thể cũ hàng giờ → điều tài xế sai điểm; UI vẫn gọi "vị trí hiện tại". | Max age 2 phút + ngưỡng accuracy; trạng thái "vị trí cũ" + retry/pin tay; hiển thị tuổi fix. | Fix cũ bị từ chối; UI hiện stale; fix mới được nhận; unit test biên tuổi. | S |
| AND-07 | P1 | Mock/accuracy | `AndroidLocationSource.kt:246-259` nhận mọi location, không kiểm `isMock`/accuracy; `RiderDeviceLocationProvider.kt:177-182` tương tự. | Mock GPS cho tài xế online/hoàn chuyến ảo; fix 1–2km làm matching/dispatch sai. | Từ chối/flag `Location.isMock` (API 31+) + mock settings; ngưỡng accuracy (GoOnline ≤100m, matching ≤50m); gửi risk signal; server-side flag. | Mock app bị chặn kèm thông báo; fix 500m không dùng GoOnline; fix thật pass; test máy. | M |
| AND-08 | P1 | SSE timeout | `HttpClientFactory.kt:37-39` readTimeout 10s; SSE dùng chung client (`DataModule.kt:174`; `TripEventClient.kt:43`); heartbeat 15s (`docs/06-architecture-and-technology.md:318`). | Stream idle 10s timeout → reconnect liên tục; SSE mất tác dụng, tốn pin/log; polling 5s che lỗi. | Client riêng cho stream readTimeout 0/30s > heartbeat; backoff có jitter; test idle 60s. | Stream sống >60s idle, không reconnect; mất mạng reconnect có backoff; log không timeout loop. | S |
| AND-09 | P1 | 401/runtime reauth | 401 map thành `AppError.Auth` (`ErrorEnvelopeMapper.kt:158-161`); chỉ startup resolve session (`MainActivity.kt:40-48`); runtime 401 chỉ hiện lỗi (`RiderActiveTripScreen.kt:354-363`) hoặc bảo user sign out (`DriverHomeViewModel.kt:1244-1245`). | Refresh token bị revoke → user kẹt màn hình, request 401 lặp; phải tự tìm logout/force-stop. | Session event stream từ authenticator/repository; 401 không refresh được → clear + navigate AuthGraph kèm message; phân biệt network vs auth. | Revoke refresh token giữa trip → về login sau một request, không loop; mất mạng không logout. | M |
| AND-10 | P1 | Offline cold start | `ProductionAuthRepository.kt:40-42`: access hết hạn + refresh lỗi mạng → trả `Unauthenticated`; token không bị xoá nhưng user bị đẩy về login. | Cold start offline sau 15 phút → login, mà login cần mạng → app không dùng được; user tưởng mất phiên. | Phân biệt network failure vs 401; giữ session "unverified" trong grace window; refresh khi có mạng. | Airplane mode cold start với refresh token hợp lệ → vào Home offline; refresh invalid → login. | M |
| AND-11 | P1 | R8/CI | `android/app/build.gradle.kts:98-102` tắt minify/shrink/optimization; CI đòi `minifyReleaseWithR8` + mapping (`android.yml:56,69-84`); keep rules `app/src/main/keepRules/leader-bridge.keep:1-7` không được tham chiếu bởi `proguardFiles`; không có `mapping.txt` trong output. | CI release đỏ nếu chạy; nếu bỏ qua, APK không obfuscate/shrink, chứa demo code; bật R8 thiếu keep rules dễ crash. | Bật R8 + `shrinkResources`, wire keep rules, thêm consumer rules; build/test release thật; sửa CI khớp. | Release tạo mapping/configuration; CI xanh; smoke login/goOnline/offer/chat trên release; APK giảm. | M |
| AND-12 | P1 | Version metadata | `android/app/build.gradle.kts:53-54` versionCode 2/versionName 1.1.0; artifact `app/build/outputs/apk/release/output-metadata.json:14-15` + `BuildConfig.java:10-11` xác nhận; tag v1.2.1 (`docs/10-HANDOFF.md:34`), chính sách tăng đơn điệu (`docs/09-status-roadmap-and-decisions.md:184-187`). | APK v1.2.1 không map được tag; versionCode không tăng; update/rollback khó truy vết. | Sinh versionCode từ CI/build number, versionName từ tag; fail nếu tag lệch; ghi BUILD-INFO. | Mỗi release tăng versionCode, versionName = tag, `aapt dump badging` khớp release notes. | S |
| AND-13 | P1 | FCM lifecycle/routing | `ToiFirebaseMessagingService.kt:48-50` onNewToken chỉ ghi store; `PushTokenRegistrationCoordinator.onTokenRefresh` (`:41-44`) không được gọi; notification không `setContentIntent` (`:60-69`); router deferred (`NotificationRouteCoordinator.kt:24`). | Token xoay không đăng ký lại; tap push mở launcher, không mở trip/offer; push nền vô dụng. | Gọi coordinator từ service với app scope; PendingIntent + extras; parse data; route sau session check; fallback poll. | Force refresh token → backend cập nhật; tap push mở đúng trip/offer; data-only handled; API 33+. | M |
| AND-14 | P1 | AVAILABLE without tracking | `DriverHomeViewModel.kt:934-964` commit AVAILABLE rồi start tracking; `started=false` chỉ báo lỗi, không goOffline. `RideHailingNavHost.kt:130-139` start FGS không kiểm lifecycle; `LocationForegroundService.kt:71` START_NOT_STICKY, không `onTaskRemoved`. | Background GoOnline hoặc swipe/kill → backend AVAILABLE nhưng không FGS/location; ghost driver (GEO còn tươi ≤60s nên rider vẫn có thể match); không tự offline. | Rollback goOffline nếu tracking/FGS fail; start FGS chỉ khi foreground; server lease/heartbeat auto-offline; onTaskRemoved best effort. | Bg GoOnline 20 lần → không AVAILABLE thiếu FGS; swipe khi online → backend offline ≤60s; rider không match. | M |
| AND-15 | P2 | ViewModel scoping | `DriverGraph.kt:99,118,129,139` gọi factory cho từng destination; `RiderGraph.kt:155-157` tạo `RiderHomeViewModel` riêng cho Account. `viewModel()` scoped theo NavBackStackEntry. | 4 instance DriverHome, mỗi cái đọc `/driver/state` và giữ permission/stale riêng; state lệch giữa tab; tăng request. (đánh giá) | Hoist một session VM theo graph scope hoặc shared flow; screen VM chỉ project. | Một read/resume cho cả 4 tab; state giống nhau; logout clear một lần. | M |
| AND-16 | P2 | Booking state | `RideHailingNavHost.kt:154-158` tab switch `popUpTo(RiderHome)` phá `RiderBooking`; `RiderGraph.kt:122-133` tạo VM theo destination; `RiderBookingViewModel.kt:61-70` không dùng `SavedStateHandle`. | Đang nhập điểm đến/promo, mở tab khác → mất draft/quote; phải nhập lại. (đánh giá) | Giữ nested back stack theo tab hoặc persist draft (SavedStateHandle/DataStore) + restore quote. | Nhập form → đổi tab → quay lại, dữ liệu/quote còn; process death khôi phục draft. | M |
| AND-17 | P2 | Offer lifecycle | `DriverOfferScreen.kt:142-146` `LaunchedEffect(deadline)` gọi expire không theo lifecycle; screen chỉ load một lần (`DriverOfferViewModel.kt:190-192`), không refresh on resume. | App nền → command expire chạy nền hoặc trễ; quay lại sau hạn vẫn thấy offer cũ; clock lệch gọi expire sớm. | Gate expire theo RESUMED; refresh khi resume; countdown theo server time; hiện "hết hạn, tìm chuyến mới". | Background quá TTL → resume hiện no-offer/offer mới; không gọi expire khi nền; test clock +10 phút. | S |
| AND-18 | P2 | Chat polling | `TripChatScreen.kt:101-112` loop cố định 2s; hằng số `:814`; lỗi poll chỉ hiện banner (`TripChatViewModel.kt:159-166`), loop vẫn 2s. | Offline chat đốt radio/pin và 30 request/phút mỗi chat; không backoff; vẫn trễ 2s. | Dùng `AutoRefreshController` 2s→30s; pause khi lỗi; giữ read receipt. | Airplane 5 phút → interval tăng tới 30s; có mạng reset 2s; log số request. | S |
| AND-19 | P2 | Chuỗi/i18n | `app/src/main/res/values/strings.xml:3` chỉ có `app_name`; chuỗi inline (`MapFirstBookingForm.kt:503`; `DriverOfferScreen.kt:1018`); còn tiếng Anh (`DriverHomeUiState.kt:55-56`; `DriverHomeViewModel.kt:1226,1241-1257`). | UI trộn Việt/Anh; không localize được; khó review copy; chất lượng store. | Đưa vào string resources với `vi` mặc định; quét sạch tiếng Anh; locale config nếu cần; screenshot test. | Lint HardcodedText = 0; không còn câu Anh trong UI Việt; đổi chữ không cần sửa code. | M |
| AND-20 | P2 | A11y/font scale | 129 `contentDescription = null` trên 209 khai báo (grep `presentation/src/main`), ví dụ `DriverOfferScreen.kt:556,764,836,983`; `MapFirstBookingForm.kt:511,626,653`; chiều cao cố định `DriverOfferScreen.kt:964,1149,1177`; ATF chỉ phủ fixture lõi (`CoreScreenAccessibilityTest.kt:60-120`). | Chưa audit được icon-only/trang trí; rủi ro icon thiếu nhãn và chữ tiếng Việt dài bị cắt ở font 200%; chat/history/account chưa được ATF kiểm. (đánh giá) | Audit semantics cho icon-only; thay `height` bằng `heightIn`; thêm ATF cho chat/history/account/offer; screenshot fontScale 1.3/2.0. | ATF 0 warning trên các màn chính; 200% font không cắt chữ; TalkBack thủ công pass. | M |
| AND-21 | P2 | APK/ABI/signing | `android/app/build.gradle.kts:40-124` không có `splits`/`abiFilters`; APK `app/build/outputs/apk/release/app-release.apk` 57.830.902 byte, chứa native lib cho arm64-v8a/armeabi-v7a/x86/x86_64; signing release tùy chọn (`:24-38,103-105`). | 57,8 MB tải/lưu; x86 vô dụng trên điện thoại; thiếu keystore vẫn build ra APK unsigned. | ABI splits hoặc AAB; giữ arm64 + armeabi-v7a (pilot có thể chỉ arm64); bật R8/resource shrink; bắt buộc signing cho release. | APK phone ≤30MB; cài trên arm64; `apksigner verify`; build fail nếu thiếu keystore. | M |
| AND-22 | P2 | Permission UX | `MainActivity.kt:30-34` xin POST_NOTIFICATIONS ngay cold start; DriverHome xin lại sau tracking (`DriverHomeScreen.kt:189-224`); rider sau khi từ chối vĩnh viễn không có settings (`RiderHomeScreen.kt:185-208`; `MapFirstBookingForm.kt:149-160`), chỉ driver có (`DriverHomeScreen.kt:244-260`); không có hướng dẫn battery optimization (`AndroidManifest.xml:6-14`). | User từ chối ngay lần đầu; FGS notification bị ẩn; rider bấm "Cấp quyền" không còn tác dụng; OEM kill tracking. | Xin quyền theo ngữ cảnh + rationale; xử lý permanently denied bằng App Settings; hướng dẫn battery cho driver. | Fresh install không prompt vô cớ; deny 2 lần có CTA settings; Xiaomi theo dõi 30 phút screen-off. | S |
| AND-23 | P2 | Dual-role | `RootDestinationResolver.kt:18-22` chỉ chọn graph theo role trong token; không có màn hình/route chuyển vai; đổi vai phải logout/login. | Một APK nhưng tài xế không đặt xe được và rider không chạy tài xế; dễ hiểu nhầm "một tài khoản hai vai". (đánh giá) | Chốt sản phẩm: nếu backend cho cùng account hai vai, thêm switch + refresh token; nếu không, ghi rõ hai tài khoản. | Có quyết định + test chuyển vai; không lộ quyền; back stack đúng. | M |
| AND-24 | P2 | Crash/observability | `android/app/build.gradle.kts:143-145` chỉ có FCM, không Crashlytics/Sentry; nhiều catch nuốt lỗi (`AuthSessionManager.kt:49-53`; `AndroidLocationSource.kt:107-112`). | Pilot không có crash/ANR telemetry; lỗi production do user phát hiện; khó điều tra. | Thêm Crashlytics/Sentry + PII scrubbing; structured log; alert; không log token/PIN. | Crash test hiện trên dashboard; log có correlation id; không có secret/PIN. | S |
| AND-25 | P2 | Test/CI thiết bị | `.github/workflows/android.yml:35-46` chỉ chạy JVM test/lint/assemble, không `connectedAndroidTest`; test Compose/FGS/map có trong `app/src/androidTest` và `presentation/src/androidTest` nhưng không chạy CI; 2-device vẫn NOT_RUN (`docs/09-status-roadmap-and-decisions.md:3`; `docs/10-HANDOFF.md:285`). | Regression navigation/FGS/permission/map chỉ phát hiện thủ công; không có cổng thiết bị trước release. | Emulator matrix API 26/33/36 chạy connected tests; device smoke checklist; ghi receipt. | PR chạy connected tests xanh; release có checklist 2 máy no-adb. | M |

**CV:** S ≤ 3 ngày; M 1–2 tuần; L > 2 tuần (ước lượng thô, chưa gồm chờ backend/thiết bị).

### 5 việc trước prod

1. [ ] **Offer đến tay tài xế mà không cần bấm** — poll `/driver-offers/current` khi AVAILABLE + foreground, banner/auto-open; FCM data + PendingIntent/deep link; nối `NotificationRouteCoordinator` (AND-01, AND-13). *Done khi:* hai máy, rider tạo → banner ≤5s → accept → PIN; app nền/killed vẫn mở đúng offer.
2. [ ] **Chốt danh tính bản phát hành** — endpoint HTTPS cố định, build fail-fast nếu thiếu/HTTP/loopback/quick tunnel; versionCode tăng, versionName = tag; bật R8 + keep rules + mapping (AND-02, AND-11, AND-12). *Done khi:* restart edge không cần build lại; APK quét sạch `trycloudflare`/`10.0.2.2`/demo password; CI release xanh.
3. [ ] **Sửa sự thật vị trí** — fallback GPS↔network, max age + accuracy, chặn mock, rollback AVAILABLE nếu FGS/tracking fail, server lease auto-offline (AND-05, AND-06, AND-07, AND-14). *Done khi:* test trong nhà, GPS off, mock app, swipe/kill đều cho trạng thái đúng; không còn ghost driver.
4. [ ] **Bảo vệ phiên** — loại token khỏi backup hoặc Keystore, 401 runtime đưa về login, cold start offline không bắt login (AND-04, AND-09, AND-10). *Done khi:* restore máy sạch không có token; revoke refresh token → login trong một request; airplane mode vẫn vào Home.
5. [ ] **Cổng kiểm chứng trước release** — 2-device no-adb E2E + connected tests trong CI + ATF/font 200% + permission flows (AND-19, AND-20, AND-22, AND-25). *Done khi:* có video/log/trip id; CI chạy instrumentation xanh; không còn P0/P1 mở.

### Không kết luận được

- **Offer latency/khi app nền trên máy thật:** chưa có biên bản 2 thiết bị no-adb (`docs/09-status-roadmap-and-decisions.md:3`; `docs/10-HANDOFF.md:224,285`); không đo được FCM/Doze/OEM kill trên Xiaomi/Samsung.
- **Pin/nhiệt/độ chính xác GPS:** không chạy thiết bị; không có log location/accuracy theo giờ. Không kết luận mức hao pin của poll 5s/10s hay FGS.
- **TalkBack và font 200%:** ATF chỉ chạy trên fixture Compose (`CoreScreenAccessibilityTest.kt:60-120`); chưa có buổi TalkBack thật cho chat/history/account/offer.
- **FGS background-start trên API 34/35/36:** probe debug có, nhưng chưa có receipt trên release; hành vi `ForegroundServiceStartNotAllowedException` theo OEM chưa đo.
- **SSE reconnect qua Wi-Fi↔4G và sau Doze:** chưa có test mạng thật; chỉ đọc code backoff 1→15s và timeout 10s.
- **Chữ ký/Play policy:** không chạy `apksigner`/Play Console; không kết luận chứng chỉ release, Data safety, hay khả năng publish store.
- **Backend có tự chặn mock/accuracy/ghost không:** chỉ audit client; cần đọc/kiểm thử Driver/Matching/Trip để biết mức enforce thực tế.
- **Kích thước từng ABI/tile cache:** chỉ đo tổng APK 57.830.902 byte và danh sách `lib/`; chưa đo đóng góp từng phần hay dung lượng tải thực tế.

## 6. Nợ vận hành & SRE
> Phương pháp: đọc config/script tĩnh, không chạy gì. Mọi dòng có `file:line`.

### Tóm tắt

- Bundle `deploy/prod/**` mới được **validate config**, chưa có biên bản first boot hay restore drill (`docs/08-operations-testing-and-release.md:7-10`, `docs/10-HANDOFF.md:268-269`). Đây là khoảng trống lớn nhất trước handoff.
- Đường cài đặt có mâu thuẫn: installer build rồi `up -d --wait` (`scripts/deploy/install-oracle-free.sh:417-428`) nhưng schema Payment/Notification phải áp tay trước (`docs/08-operations-testing-and-release.md:166-179`); Payment `/health/ready` trả 503 khi thiếu bảng (`backend/src/Services/Payment/Program.cs:61-79`).
- Lưới an toàn dữ liệu mỏng: backup logic hằng ngày nằm cùng đĩa với DB, offsite tắt mặc định, không PITR/WAL (`scripts/deploy/backup.sh:34-43,156-161`); drill chỉ đếm số bảng (`scripts/deploy/restore.sh:196-200`).
- Observability production đang tắt: `OTEL_EXPORTER_OTLP_ENDPOINT: ""` (`deploy/prod/compose.yaml:46`); Prometheus/Grafana/Jaeger chỉ có trong profile local (`compose.yaml:89-148`). Healthcheck một số service là hằng số `200` (`backend/src/Gateway/Program.cs:55`, `backend/src/Services/Identity/Program.cs:106`).
- Release thủ công trên chính VM prod, tag dùng chung `pilot`, không registry, không CI deploy, migration forward-only, không smoke/rollback tự động (`deploy/prod/README.md:117-131`, `docs/09-status-roadmap-and-decisions.md:41-42`).

### Bảng nợ

| ID | Mức | Khu vực | Phát hiện (file:line) | Tác động | Cách sửa | Nghiệm thu | CV |
|---|---|---|---|---|---|---|---|
| OPS-01 | P0 | First boot / bootstrap | Installer build và start ngay (`scripts/deploy/install-oracle-free.sh:417-428`) nhưng không áp `payment-schema.sql`/`notification-schema.sql`; tài liệu yêu cầu áp tay trước chuyến đầu (`docs/08-operations-testing-and-release.md:166-179`). Payment ready 503 khi thiếu bảng (`backend/src/Services/Payment/Program.cs:61-79`). | `systemctl restart` có thể fail vì `--wait`; nếu bỏ qua, Payment/Notification hỏng ngầm. First boot chưa từng chạy thật (`docs/09-status-roadmap-and-decisions.md:41`). | Thêm bước migration idempotent vào installer trước `up --wait`; preflight fail-closed; ghi lại thứ tự schema. | Cài trên VM trống → `healthcheck.sh` exit 0, Payment ready 200, một booking CASH chạy được; có receipt ngày/commit. | L |
| OPS-02 | P0 | Backup / DR | Offsite tắt mặc định, chỉ bật khi có `BACKUP_GPG_RECIPIENT`/`BACKUP_RCLONE_REMOTE` (`scripts/deploy/backup.sh:156-161`, `deploy/prod/.env.prod.example:133-136`); backup nằm cùng boot volume `/opt/toi/backups` (`scripts/deploy/install-oracle-free.sh:135`). Không có biên bản drill (`docs/09-status-roadmap-and-decisions.md:41`). | Mất VM/ổ = mất toàn bộ dữ liệu; archive chứa PII + `.env.prod` (`scripts/deploy/backup.sh:9,85`). | Bật offsite mã hóa (GPG + OCI Object Storage/rclone), kiểm tra tồn tại từ ngoài; lịch drill tháng có biên bản. | Có object offsite mã hóa; drill trên máy khác restore đủ 6 DB + app boot; ghi thời gian và số dòng. | M |
| OPS-03 | P0 | Alerting | Healthcheck chạy cron trên chính host bị giám sát, lỗi chỉ `logger` vào syslog (`scripts/deploy/install-oracle-free.sh:439-443`); Uptime Kuma chỉ là push URL tùy chọn, rỗng mặc định (`deploy/prod/.env.prod.example:137-138`, `scripts/deploy/healthcheck.sh:200-207`). | VM chết/DuckDNS sai/API down không ai biết; không có kênh báo ngoài host. | Dùng monitor ngoài (healthchecks.io/Uptime Kuma self-host khác host) + alert điện thoại/chat; alert riêng cho TLS, backup age, disk. | Tắt stack/VM → có alert <5 phút; khôi phục → có resolve; log alert lưu lại. | M |
| OPS-04 | P0 | Release / rollback | Build trên VM prod, tag mặc định `pilot` cho 7 image (`deploy/prod/compose.yaml:159,195,251,294,344,372,401`); không registry, không digest; rollback chỉ đổi tag (`deploy/prod/README.md:117-131`). Migration chạy on-startup, forward-only (`deploy/prod/compose.yaml:218,271,318,377`; `docs/08-operations-testing-and-release.md:691-693`); không blue/green, `up -d` recreate tuần tự trên một host. | Release xấu không rollback an toàn; image cũ có thể bị prune; schema mới chặn binary cũ; downtime/ngắt SSE mỗi lần update. | Registry nội bộ/ghcr private, tag = git SHA + digest; migration expand/contract; backup + smoke trước deploy; rollback runbook có quyết định DB. | Deploy bản lỗi rồi rollback <15 phút, dữ liệu nguyên vẹn; digest được ghi trong release notes. | L |
| OPS-05 | P1 | Topology / SPOF | Một VM, một PostgreSQL, Redis, Rabbit đơn node, Valhalla self-host (`deploy/prod/compose.yaml:66-149,443-462`); tài liệu xác nhận không HA (`docs/08-operations-testing-and-release.md:713-716`). Rabbit HA chỉ là profile thử (`compose.rabbit-ha.yaml:1-6`). | Một lỗi phần cứng/OS/VM là downtime toàn hệ; không có phương án chạy song song. | Chấp nhận rủi ro bằng văn bản + runbook dựng lại; ưu tiên backup/restore và rebuild nhanh hơn HA. | Có quyết định "single-host accepted", RTO/RPO ký; runbook rebuild được rehearsal. | M |
| OPS-06 | P1 | Observability | Prod đặt OTLP rỗng (`deploy/prod/compose.yaml:46`); không có Prometheus/Grafana/Jaeger trong prod; dashboard chỉ có panel payment/notification (`infra/grafana/dashboards/ride-hailing-observability.json:1`); Prometheus local giữ 6h (`compose.yaml:124`). | Không metrics/trace/business dashboard khi sự cố; không đo được p95, queue depth, lỗi theo route. | Bật OTLP tới collector ngoài hoặc self-host có retention ≥7 ngày; thêm dashboard RED/USE + queue; sampling có cấu hình. | Có dashboard gateway/trip/payment/queue; trace một booking xuyên service; retention ≥7 ngày. | M |
| OPS-07 | P1 | Healthcheck depth | Gateway và Identity trả ready cố định (`backend/src/Gateway/Program.cs:55`, `backend/src/Services/Identity/Program.cs:106`); Notification chỉ check live (`deploy/prod/compose.yaml:436-441`); Valhalla chỉ mở TCP 8002 (`deploy/prod/compose.yaml:454-461`); Trip chỉ check consumer messaging (`backend/src/Services/Trip/Program.cs:247`). | False green: DB/Rabbit/Valhalla hỏng vẫn healthy; `up --wait` và healthcheck cron không phát hiện. | Ready phải kiểm DB + broker + dependency thiết yếu; thêm synthetic login/quote/route; phân biệt live/ready. | Rút DB/Rabbit/Valhalla → ready 503 và có alert; khôi phục tự xanh. | M |
| OPS-08 | P1 | CI/CD | Workflow chỉ build/test local; path filter không có `deploy/**` (`.github/workflows/platform.yml:6-8`), nên `deploy/prod/compose.yaml` + Caddyfile không được CI validate. Docs ghi Actions billing-blocked, zero step (`docs/09-status-roadmap-and-decisions.md:42,123`); không có deploy job. | Regression/config drift lọt vào prod; không có cổng tự động trước release. | CI validate prod bundle + build/push image; deploy job thủ công có approval; required checks + branch protection. | PR đổi prod compose bị CI chặn nếu sai; deploy chỉ từ image đã build. | M |
| OPS-09 | P1 | Token rotation | Service token mặc định 90 ngày (`scripts/deploy/mint-service-tokens.sh:20`), đọc lúc startup, không refresh (`docs/08-operations-testing-and-release.md:196-225`); không có monitor hạn token. | Ngày 91 toàn bộ Trip↔Driver↔Matching 401/403, phát hiện bởi người dùng. | Thêm metric/alert `exp`; lịch rotation 60 ngày; hoặc chuyển service auth sang token ngắn hạn/JWKS. | Alert trước hạn 14 ngày; rotation rehearsal không downtime >2 phút. | S |
| OPS-10 | P1 | Internal TLS | Cert nội bộ 825 ngày, CA 3650 ngày, chỉ tạo khi thiếu (`scripts/deploy/install-oracle-free.sh:266-302`); healthcheck chỉ đọc cert public (`scripts/deploy/healthcheck.sh:131-150`). | Sau ~2,3 năm toàn bộ gọi nội bộ `https://tls:844x` fail; không có cảnh báo trước. | Cron renew cert nội bộ + reload Caddy; check expiry cả public và internal; ghi ngày hết hạn vào runbook. | Healthcheck báo hạn internal cert; renew thử thành công không cần recreate service. | S |
| OPS-11 | P1 | Secrets | Toàn bộ secret trong `.env.prod` plaintext 0600 (`scripts/deploy/install-oracle-free.sh:238`, `deploy/prod/.env.prod.example:9-13`); backup copy nguyên file (`scripts/deploy/backup.sh:85`); rotation DB/Rabbit/admin chỉ là bảng thủ công (`docs/08-operations-testing-and-release.md:936-945`). | Lộ host hoặc archive = lộ toàn bộ DB, JWT signing key, admin key, FCM. | age/SOPS hoặc OCI Vault; mã hóa backup mặc định; script rotate DB/Rabbit/admin; tách quyền đọc backup. | Không còn secret plaintext ngoài secret store; rotate một DB password có runbook và rollback. | M |
| OPS-12 | P1 | Broker/Redis security | Redis không AUTH, chỉ dựa network (`deploy/prod/compose.yaml:25-27,108-129`); Rabbit AMQP plaintext `Messaging__Tls: "false"` (`deploy/prod/compose.yaml:212,270,309,354`). | Service bị chiếm có thể đọc/ghi cache GEO, publish event giả, nghe message nội bộ. | Redis ACL + TLS; Rabbit TLS hoặc ít nhất network policy + credential riêng; không dùng chung user `ride`. | Redis từ chối lệnh không auth; Rabbit chỉ TLS; test publish/consume sau đổi. | M |
| OPS-13 | P1 | Host hardening | Container .NET chạy root, không `USER` (`backend/Dockerfile:12-22`); installer không cài fail2ban/unattended-upgrades, không sửa sshd (`scripts/deploy/install-oracle-free.sh:87-89`); firewall chỉ thêm ACCEPT 80/443, không đặt default DROP (`scripts/deploy/install-oracle-free.sh:345-355`); chỉ khuyến nghị SSH key-only (`docs/08-operations-testing-and-release.md:902`). | Chiếm container = root trong container; brute force SSH; CVE OS không được vá. | `USER` non-root + `cap_drop`/`read_only`; fail2ban; unattended-upgrades + lịch reboot; sshd `PasswordAuthentication no`. | `docker exec id` không phải root; port scan chỉ 80/443/22; có log patch tháng. | M |
| OPS-14 | P1 | Logs / audit | Docker `json-file` 10 MB × 5/container (`deploy/prod/compose.yaml:31-35`), log mất khi recreate container; không ship log, không audit admin (`docs/08-operations-testing-and-release.md:919-927`; `docs/09-status-roadmap-and-decisions.md:124`). | Không đủ dữ liệu điều tra sự cố; không chứng minh được ai duyệt/disable tài xế. | Ship log ra ngoài (Loki/OCI Logging), retention 30-90 ngày; audit bảng admin + correlation id; che PII. | Truy vết một request theo trace id; log còn sau khi recreate; có bản ghi admin audit. | M |
| OPS-15 | P1 | Incident response | Không có on-call, escalation, severity, status page, postmortem; tài liệu chỉ có troubleshooting (`docs/08-operations-testing-and-release.md:724-871`) và checklist bàn giao (`docs/10-HANDOFF.md:366-377`). | Sự cố ngoài giờ xử lý tùy hứng; khách không biết trạng thái; không học từ sự cố. | Viết runbook P0/P1, ma trận severity, kênh liên lạc, status page, mẫu postmortem; diễn tập một sự cố. | Có runbook được duyệt; diễn tập "DB down" đạt RTO; postmortem mẫu hoàn thành. | M |
| OPS-16 | P1 | Backup gaps / PITR | Chỉ `pg_dump` hằng ngày 03:15, không WAL/PITR (`scripts/deploy/install-oracle-free.sh:433-437`); không backup `redisdata`, message in-flight, `tripprotection`, Valhalla tiles (`scripts/deploy/backup.sh:61-116`, `deploy/prod/compose.yaml:499-505`). | RPO tới 24h, chưa có RPO/RTO chính thức; mất Redis GEO phải cho driver online lại; rebuild tile 10-30 phút; PIN challenge mất. | WAL archiving/pgBackRest; snapshot volume; backup Data Protection keys; ghi rõ RPO/RTO từng loại dữ liệu. | Restore PITR tới phút T; đo RPO thực; app boot với Redis rỗng có runbook. | L |
| OPS-17 | P1 | Capacity | Không có `mem_limit`/`cpus`/reservation cho bất kỳ service nào (`deploy/prod/compose.yaml:48-64,443-462`); 7 .NET + Postgres + Redis + Rabbit + Valhalla trên 12 GB, dùng workstation GC (`deploy/prod/compose.yaml:41-43`); build image trên chính VM (`scripts/deploy/install-oracle-free.sh:420-421`). | OOM killer có thể giết Postgres/Valhalla; build lúc update có thể làm sập stack đang chạy. | Đo RSS từng service, đặt limit/reservation; giới hạn Valhalla; build off-host hoặc maintenance window. | Load test đỉnh pilot 24h không OOM; RSS/limit có bảng; build không ảnh hưởng prod. | M |
| OPS-18 | P1 | Disk growth | Backup 14 daily + 8 weekly, weekly là bản copy đầy đủ (`scripts/deploy/backup.sh:36-39,150-154`); `pgdata`/`redisdata`/`rabbitdata` là named volume trên boot disk (`deploy/prod/compose.yaml:499-505`); image/build cache, tile 1,1 GB, PBF 319 MB không dọn (`scripts/deploy/install-oracle-free.sh:326-339`); chỉ cảnh báo 85%/95% (`scripts/deploy/healthcheck.sh:158-169`). | Đầy boot volume → Postgres/Docker/backup cùng chết. | Volume riêng cho backup; prune image/build cache theo lịch; alert 70/80%; tính dung lượng archive/tuần. | Dashboard/alert disk 70%; prune job chạy; dự báo thời điểm đầy. | S |
| OPS-19 | P1 | Tunnel / endpoint | Đường PC dùng Cloudflare Tunnel chỉ là block comment, phải sửa Caddyfile tay (`deploy/prod/Caddyfile:159-205`); APK hard-code URL quick tunnel, tunnel chết phải build lại APK (`docs/10-HANDOFF.md:71-80`). | Mất endpoint = mất app đã phát; home-PC fallback chưa được test như một cấu hình thật. | Named tunnel + systemd; domain cố định; màn hình nhập server URL hoặc remote config; test fallback. | Restart tunnel/VM không cần build lại APK; fallback PC chạy qua checklist. | M |
| OPS-20 | P1 | Environment parity | Prod khác local: schema Payment/Notification áp tay (`docs/08-operations-testing-and-release.md:166-179`), auth Production vs dev JWT (`compose.integration.yaml:22-30`), không có staging; DB name có thể override nhưng init hard-code (`infra/postgres/init/01-roles.sh:25-30` vs `deploy/prod/.env.prod.example:56-61`). | Lỗi chỉ xuất hiện ở prod; migration chưa được test trên dữ liệu giống prod. | Staging compose riêng + job migration; cấm override tên DB hoặc fail-fast; seed an toàn. | Staging chạy cùng image/schema; migration rehearsal trên bản copy backup. | M |
| OPS-21 | P2 | Oracle free tier | Giới hạn 2 OCPU/12 GB, 200 GB block, egress, idle reclaim được ghi nhận (`docs/08-operations-testing-and-release.md:713-720`; `scripts/deploy/install-oracle-free.sh:71-79`); không có budget/quota alert. | Bị thu hồi/khóa account ngoài dự kiến; hết egress/block ngoài dự kiến. | Theo dõi quota + budget alert; lưu offsite; kịch bản chuyển sang PC. | Có alert quota; diễn tập chuyển PC trong RTO. | S |
| OPS-22 | P2 | DB tuning | `max_connections=100`, `shared_buffers=256MB`, không pgbouncer (`deploy/prod/compose.yaml:83-92`); chưa có số pool của 6 service. | Cao điểm có thể cạn connection; healthcheck và app tranh nhau slot. | Đo pool, đặt `Maximum Pool Size`, cân nhắc pgbouncer; alert connection usage. | Load test không chạm trần; có metric connection. | M |
| OPS-23 | P2 | Access / compliance | Một SSH key, admin key dùng chung, không RBAC/audit (`docs/09-status-roadmap-and-decisions.md:78,124`); chọn region Singapore/Nhật (`docs/08-operations-testing-and-release.md:107`), chưa có chính sách data residency/lưu trữ PII. | Khó chứng minh kiểm soát truy cập; dữ liệu chuyến bay ra ngoài VN chưa được đánh giá. | Tách vai trò operator/admin, audit, key riêng; ghi data residency + retention; MFA cho OCI. | Có ma trận quyền; audit truy cập; quyết định residency được duyệt. | M |
| OPS-24 | P2 | Dependency / FCM fallback | `FCM_ACCESS_TOKEN_FILE` ghi "rotated by an external job" nhưng không có job nào (`deploy/prod/.env.prod.example:124-125`); phụ thuộc DuckDNS/Let's Encrypt/Cloudflare/FCM không SLA (`docs/08-operations-testing-and-release.md:720`). | Nếu dùng access-token fallback, push chết sau ~1h; hết hạn cert/DNS không có cảnh báo riêng. | Chỉ dùng service-account; monitor hạn cert/DNS/FCM; ghi dependency register + fallback polling. | Push sống 7 ngày; alert cert/DNS; có fallback khi FCM lỗi. | S |

### Trước prod phải có

1. [ ] **First boot trên VM trống** (Oracle A1 hoặc PC) có receipt: commit, thời gian, `healthcheck.sh` exit 0.
2. [ ] **Tự động áp schema Payment/Notification** trong installer, idempotent, fail-closed trước `up --wait`.
3. [ ] **Restore drill** từ bản offsite mã hóa trên máy khác; verify 6 DB + app boot + một booking CASH; ghi RTO thực.
4. [ ] **Offsite backup bật mặc định**, mã hóa, có kiểm tra object tồn tại từ ngoài; backup thành công được monitor ngoài host.
5. [ ] **Synthetic monitor ngoài host** cho `/health/ready`, TLS, login; alert tới điện thoại/chat.
6. [ ] **On-call + escalation + severity matrix**; kênh incident; người nhận bàn giao biết ai gọi.
7. [ ] **Status page** hoặc kênh trạng thái công khai cho pilot.
8. [ ] **Rollback drill**: deploy tag xấu → quay lại digest cũ; quyết định khi nào restore DB thay vì rollback.
9. [ ] **Registry + immutable tag** theo git SHA/digest; bỏ mặc định `pilot`; ghi digest vào release notes.
10. [ ] **Pre-deploy gate**: backup + `compose config` + smoke E2E tự động trước mỗi lần đổi prod.
11. [ ] **Đo và đặt resource limit**; pin Valhalla digest; build off-host hoặc có maintenance window.
12. [ ] **Disk headroom ≥30%** + prune job + alert 70/80%; backup ra volume riêng.
13. [ ] **Secret store** (age/SOPS/OCI Vault) + rotation DB/Rabbit/admin; backup mã hóa mặc định.
14. [ ] **Renew internal cert** tự động + alert hạn cert public/internal.
15. [ ] **Hardening host**: SSH key-only đã verify, fail2ban, unattended-upgrades, container non-root.
16. [ ] **Log shipping + retention 30-90 ngày** + audit admin (duyệt/disable tài xế).
17. [ ] **Capacity/load test** đỉnh pilot + soak 24h; có số RAM/CPU/disk thực.
18. [ ] **Named tunnel + systemd** cho PC fallback; URL không hard-code trong APK (hoặc có remote config).

### SLO đề xuất (pilot → prod)

> Đây là **đề xuất**, chưa có lịch sử uptime. Không dùng các số này như cam kết SLA.

| Chỉ số | Pilot (đề xuất) | Prod single-VM (đề xuất) | Ghi chú |
|---|---|---|---|
| Availability | 99,0%/tháng (~7,3h) | 99,5%/tháng (~3,6h) sau khi có DR drill | Chỉ khả thi nếu alert ngoài + rebuild <1h |
| Latency p95 | đọc/quote ≤400ms; tạo chuyến ≤1s; SSE event ≤2s | như pilot, thêm route Valhalla ≤1,5s | Đo tại edge, không tính mạng 4G |
| Error rate | 5xx <1% (trừ 4xx client) | 5xx <0,5%; payment UNKNOWN <0,1% | Tách theo route/service |
| RPO | ≤24h (dump ngày) | ≤1h sau WAL/PITR | Hiện tại chưa có PITR |
| RTO | ≤4h (chưa drill) | ≤1h sau runbook + ảnh VM/tile sẵn | Gồm DNS/TLS, không gồm build APK |

### Không kết luận được

- **RTO/RPO thật** của restore: chưa có biên bản drill, chưa đo thời gian restore + app boot.
- **First boot qua installer có fail thật vì schema Payment hay không**: suy ra từ `docs/08` + code ready, cần chạy trên VM trống.
- **RAM thực tế/RSS Valhalla** trên 12 GB và hành vi OOM khi build + load; chưa có số đo.
- **Tốc độ tăng đĩa** (backup, image, log) và thời điểm đầy boot volume 100 GB.
- **Hành vi Oracle idle reclaim/A1 capacity** với account cụ thể; chưa có receipt.
- **Thông lượng/thời gian sống của Cloudflare quick tunnel** ở mức tải pilot; chưa đo.
- **Connection pool saturation** của 7 .NET host với `max_connections=100`; chưa có metric.
- **Ngày hết hạn cert nội bộ** thực tế (phụ thuộc ngày cài) và tác động khi renew chưa được diễn tập.

## 7. Khoảng trống sản phẩm, pháp lý & vận hành kinh doanh

> **Phương pháp:** đọc code/tài liệu tĩnh trong worktree `leader-ui-v2-toi`; không chạy build, test, DB hay thiết bị. Các văn bản pháp lý nêu tên đã được đối chiếu nhanh ngày 27/11/2026 nhưng **hiệu lực, phạm vi và điều khoản áp dụng phải do luật sư/kế toán xác nhận**. Đây là **checklist tham khảo**, không phải tư vấn pháp lý.
>
> **Lưu ý pháp lý quan trọng:** Nghị định 13/2023/NĐ-CP về bảo vệ dữ liệu cá nhân **đã hết hiệu lực từ 01/01/2026**. Khung hiện hành là **Luật Bảo vệ dữ liệu cá nhân 91/2025/QH15** và **Nghị định 356/2025/NĐ-CP**. Về vận tải, **Nghị định 158/2024/NĐ-CP** thay Nghị định 10/2020/NĐ-CP và được sửa đổi bởi **Nghị định 218/2026/NĐ-CP**; nghị định này chủ yếu điều chỉnh **xe ô tô**, nên mô hình **xe máy/xe ôm công nghệ** phải được luật sư xác nhận theo khung riêng.

### Tóm tắt

- **Chưa thể mở bán hợp pháp:** thiếu tư cách đơn vị vận tải/giấy phép, hồ sơ tài xế–xe, hợp đồng điện tử theo chuyến và hóa đơn điện tử (LEG-01/02/03/08).
- **Chưa thể thu tiền đúng:** chưa xác nhận tiền mặt, chưa có công nợ/hoa hồng/quyết toán, promo không giới hạn, API vẫn nhận `CARD/WALLET` (PAY-01/02/05/06).
- **Chưa có lưới an toàn:** không SOS/chia sẻ hành trình, không hotline/SLA/sự cố, không chống fake GPS/trip farming/self-dealing (SAF-01/02/03).
- **Chưa đủ điều kiện dữ liệu:** không privacy/consent/DPIA/đường xoá/retention/audit; Nghị định 13/2023 đã hết hiệu lực (LEG-04/05/06/07, DAT-01).
- **Vẫn là pilot demo:** chưa có hồ sơ app store, admin console/audit, giá theo thành phố, analytics/experimentation (LEG-09, DAT-01, OPS-01/03).

### Bảng khoảng trống

| ID | Mức | Nhóm | Thiếu gì | Vì sao cần | Cách làm | Nghiệm thu | CV |
|---|---|---|---|---|---|---|---|
| LEG-01 | P0 | Pháp lý | Chưa có hồ sơ pháp nhân/giấy phép kinh doanh vận tải, hợp đồng với đơn vị vận tải/hợp tác xã, phù hiệu xe; repo chỉ có code (`docs/00` §3.4 xếp KYC/compliance ra P2). | Dịch vụ đặt xe theo hợp đồng điện tử phải dựa trên đơn vị vận tải đủ điều kiện; Nghị định 158/2024/NĐ-CP (thay Nghị định 10/2020/NĐ-CP; sửa đổi bởi 218/2026/NĐ-CP) quy định giấy phép, phù hiệu “XE HỢP ĐỒNG”. | Chốt mô hình nền tảng kết nối hay đơn vị vận tải; ký hợp đồng với đơn vị/hợp tác xã; lập hồ sơ giấy phép; gắn vehicle với operator. | Có giấy phép/hợp đồng; mỗi xe ô tô có phù hiệu, đăng kiểm, bảo hiểm còn hạn; xe máy theo quy định riêng; mapping operator–vehicle–driver. | L |
| LEG-02 | P0 | Pháp lý | Chỉ có `displayName`, `vehicleModel/color/plate` (`DriverRecord.cs`); chưa có CCCD, GPLX, đăng ký xe, đăng kiểm, bảo hiểm TNDS; phù hiệu (xe ô tô); không upload/lưu trữ/duyệt hồ sơ. | Điều kiện kinh doanh vận tải và kiểm tra trước khi cho tài xế online; hồ sơ phải có thời hạn và được bảo vệ. | Bảng `driver_documents` + storage riêng tư/mã hoá + OCR/expiry + admin review + audit; gate GoOnline theo hồ sơ hợp lệ. | Tài xế thiếu/sai hồ sơ không thể online; cảnh báo hết hạn; mọi lần xem/tải hồ sơ có audit. | L |
| LEG-03 | P0 | Pháp lý | Chưa có entity hợp đồng điện tử/danh sách hành khách; receipt hiện chỉ là bản tóm tắt cước/chuyến (`RiderProductEndpoints.cs`), thiếu trường hợp đồng; không lưu 3 năm, không gửi cho khách. | Nghị định 158/2024/NĐ-CP yêu cầu hợp đồng vận tải trước chuyến với nội dung tối thiểu (bên vận tải, CCCD/địa chỉ/điện thoại, điểm đón/trả, cự ly, giá, thuế, hotline) và lưu trữ tối thiểu 3 năm. | Tạo contract snapshot khi trip confirmed; ký/consent điện tử; PDF/HTML; lưu object storage; gửi email/SMS/app; API tra cứu; chuẩn bị kết nối dữ liệu với Bộ Công an từ 01/01/2028. | Mỗi trip có contractId và đủ trường; khách tải được; lưu 3 năm; không lộ PII; có test dữ liệu chia sẻ. | L |
| LEG-04 | P0 | Pháp lý | Chỉ có dòng chữ ở `AuthChrome.kt:442`; không link, không checkbox, không bản chính sách, không lưu consent. | Luật 91/2025/QH15 + Nghị định 356/2025/NĐ-CP yêu cầu consent trước xử lý, mục đích rõ, quyền rút; Luật BVQLNTD 2023 yêu cầu điều khoản rõ. | Viết ToS/privacy theo dữ liệu thực tế; version hoá; checkbox riêng cho dữ liệu nhạy cảm; lưu consent log; link trong app và store. | Người dùng thấy và đồng ý trước khi tạo tài khoản; consent record có version/thời gian; từ chối/rút được; link công khai. | M |
| LEG-05 | P0 | Pháp lý | Chưa có DPIA/hồ sơ đánh giá tác động, DPO/đầu mối, danh sách vendor và đánh giá chuyển dữ liệu xuyên biên giới (Nominatim, OpenFreeMap, FCM/Google, Cloudflare, Oracle). | Luật 91/2025 yêu cầu đánh giá tác động và kiểm soát chuyển dữ liệu; Nghị định 53/2022/NĐ-CP có thể áp dụng về lưu trữ dữ liệu tại Việt Nam. | Lập data map, DPIA, DPA với vendor, xác định region/backup, đầu mối DPO, quy trình breach. | DPIA được duyệt; vendor list/DPA đầy đủ; data flow diagram; diễn tập breach; biết dữ liệu đặt ở đâu. | M |
| LEG-06 | P0 | Pháp lý | Chưa có endpoint/màn hình xoá, sửa, tải dữ liệu; Identity chỉ có login/refresh/logout/register/admin/MFA (`IdentityEndpoints.cs`). | Luật 91/2025 cho quyền xem/chỉnh/xoá/rút consent; Google Play yêu cầu xoá tài khoản trong app và web. | Thêm `DELETE /auth/me`, export, anonymize/delete cascade, ngoại lệ lưu trữ (hợp đồng 3 năm), xác minh danh tính. | Xoá được trong app + web; PII xoá/anonymize; nếu phải giữ thì thông báo lý do/thời hạn; có audit. | M |
| LEG-07 | P0 | Pháp lý | Chưa có job retention/purge; `docs/06` §4.7 và §7.3 #12 ghi PII tăng vô hạn; backup chứa PII/secret. | Nguyên tắc tối thiểu hoá/lưu trữ có thời hạn; backup rò rỉ là rủi ro lớn; hợp đồng 3 năm là mức tối thiểu, không phải lý do giữ mãi. | Retention matrix theo loại dữ liệu; TTL job; anonymize; mã hoá backup; rotation; báo cáo purge. | Job chạy định kỳ; báo cáo số bản ghi purge; backup mã hoá; không còn PII quá hạn. | M |
| LEG-08 | P0 | Pháp lý | Chưa có entity/provider/request hóa đơn điện tử; receipt thiếu MST, ký hiệu, số hóa đơn, dòng VAT (`RiderTripHistoryReceiptSheet.kt`). | Nghị định 123/2020/NĐ-CP (sửa đổi bởi 70/2025/NĐ-CP) và Nghị định 158/2024/NĐ-CP yêu cầu hóa đơn điện tử cho chuyến, gửi khách và cơ quan thuế; vận tải hành khách thuộc nhóm hóa đơn từ máy tính tiền. | Chọn provider; mapping trip→invoice; phát hành sau complete/cash confirm; gửi email/app; lưu trạng thái; xử lý huỷ/điều chỉnh. | 100% chuyến completed có hóa đơn; tra cứu được; huỷ/điều chỉnh có workflow; đối soát doanh thu/thuế. | L |
| LEG-09 | P0 | Pháp lý | Chưa có privacy policy URL, Data safety, account deletion, khai báo background location, bộ hồ sơ store; manifest có FGS location nhưng chưa có listing. | Google Play/App Store sẽ reject hoặc gỡ app nếu thiếu; background location là vùng kiểm duyệt nghiêm. | Chuẩn bị listing, policy URL, data safety form, account deletion web, location disclosure, content rating. | App được duyệt; policy link sống; data safety khớp code; deletion path hoạt động. | M |
| PAY-01 | P0 | Tiền | Chưa có `CASH_COLLECTED`/mark PAID; receipt đặt `chargedMinor = total` khi completed dù payment mới `AUTHORIZED` (`RiderProductEndpoints.cs:188-202`); UI hiện “Đã thu” (`RiderTripHistoryReceiptSheet.kt:337`). | Tiền mặt thu ngoài app; receipt/earnings có thể sai; tranh chấp và thất thu. | Thêm trạng thái cash NOT_CONFIRMED/COLLECTED/DISPUTED; tài xế/admin xác nhận có OTP/audit; receipt chỉ “đã thu” khi confirmed; ledger. | Không trip nào “đã thu” khi chưa xác nhận; đối soát cuối ngày; audit ai xác nhận. | M |
| PAY-02 | P0 | Tiền | Hoa hồng 20% chỉ là số trong FareSnapshot; earnings là projection (`DriverEarningsEndpoints.cs:12`), UI nói không phải payout/hoa hồng/thuế (`DriverIncomeScreen.kt:482`); chưa có ledger/công nợ/hóa đơn/quyết toán. | Tài xế giữ tiền mặt; nền tảng phải thu 20%; không có công nợ sẽ thất thu; cần hóa đơn/đối soát. | Ledger kép theo trip (gross, commission, tax, tip, cash collected); kỳ quyết toán; công nợ; biên nhận; invoice; payout nếu chuyển khoản. | Mỗi trip có bút toán; số dư công nợ theo tài xế; thu/ghi nhận được; đối soát ngân hàng/tiền mặt. | L |
| PAY-03 | P1 | Tiền | Chưa có refund/chargeback state; `PaymentOperationState.cs` chỉ Authorize/Capture/Void; chưa có adjustment ledger; void chỉ dùng khi cancel trước start. | Hoàn tiền do overcharge/khiếu nại/dịch vụ lỗi; nếu thêm card phải chargeback; tiền mặt cần biên nhận. | Refund request + approval + reason + evidence; ledger adjustment; biên nhận tiền mặt; provider refund nếu có. | Refund có ticket/audit; biên nhận; báo cáo hoàn tiền; không sửa DB trực tiếp. | M |
| PAY-04 | P1 | Tiền | `CancellationFeePolicy` có nhưng cancel endpoint không áp (`CancellationFeePolicy.cs:10-14`; `docs/07` §4.9); thiếu timestamp/actor/reason bền vững. | Bảo vệ tài xế, giảm huỷ rác; phải minh bạch trước khi thu. | Lưu acceptedAt/arrivedAt/cancelledAt, actor, reason; tính phí; hiển thị trước xác nhận; thu tiền mặt/ledger; waiver. | Phí chỉ áp khi đủ điều kiện; user thấy trước; có audit/waiver; test race. | M |
| PAY-05 | P0 | Tiền | Promo là config tĩnh (`PromoCatalog.cs`); chưa có bảng redemption, giới hạn/user/ngày, ngân sách; một mã dùng vô hạn. | Thất thu, promo farm, gian lận self-dealing. | Bảng promo + redemption unique theo user/trip/device; global budget; velocity; admin pause; audit. | Mã chỉ dùng 1 lần/user; hết budget tự tắt; báo cáo usage; chặn self-dealing. | M |
| PAY-06 | P0 | Tiền | API nhận CARD/WALLET (`CreateRideHandler.cs:115`) dù không có provider; Payment là simulator (`Payment/README.md`); UI tắt nhưng API vẫn mở. | Không được bán phương thức không có thực; tránh tranh chấp/ảo giác thanh toán. | Fail-closed chỉ CASH ở API; tắt/xoá simulator khỏi production; nếu mở ví/thẻ phải có provider + pháp lý. | POST CARD/WALLET trả 400; production không route `/dev/payment`; receipt nói rõ cash. | S |
| PAY-07 | P1 | Tiền | `quoteId` vẫn optional (`CreateRideEndpoints.cs`; `docs/07` §9 P1-5); surge label “Surge” (`MapFirstBookingForm.kt:1192`) không giải thích; receipt không có dòng VAT/MST (`RiderTripHistoryReceiptSheet.kt`). | Price display/minh bạch giá; tránh re-price; consumer protection. | Bắt buộc quoteId; hiển thị tổng + breakdown + surge + VAT trước khi đặt; trang giải thích giá; receipt có VAT. | Không tạo được ride không quote; giá hiển thị = giá thu; test surge/time; receipt đủ VAT. | S/M |
| SAF-01 | P0 | An toàn | Chưa có SOS/emergency/share trip; `docs/07` §9 xếp P2-3; manifest không có CALL_PHONE/intent share. | An toàn hành khách/tài xế; sự cố ban đêm; yêu cầu vận hành tối thiểu. | Nút SOS gọi 113/115 + hotline; share link token hết hạn; vị trí/tài xế/lộ trình; audit; test. | SOS hoạt động; share link hết hạn; không lộ PII; có drill. | M |
| SAF-02 | P0 | An toàn | Chưa có hotline/SLA/ticket/incident/lost-item; chỉ chuỗi “liên hệ hỗ trợ” (`AuthViewModel.kt:264`). | Nghị định 158/2024/NĐ-CP yêu cầu hotline trong hợp đồng; vận hành cần xử lý sự cố/mất đồ/hoàn tiền. | Hotline + email/Zalo; ticket model; SLA; incident runbook; lost-item workflow; on-call. | Hotline công bố; ticket có SLA; incident drill; lost-item có biên bản. | M/L |
| SAF-03 | P0 | An toàn | Chưa kiểm tra mock GPS/root/emulator; chưa device binding; chưa velocity/trip-farming/self-dealing; register không OTP (`IdentityEndpoints.cs:247`). | Gian lận khuyến mãi, cuốc ảo, tự đặt tự chạy, chiếm promo. | Verify phone OTP; device fingerprint; mock-location flag; velocity rules; same-device/payment checks; risk score; ban. | Chặn mock GPS; cảnh báo self-dealing; promo farm giảm; có audit/ban. | M/L |
| SAF-04 | P1 | An toàn | Rating chỉ 1–5 + tip, không comment/moderate (`RiderProductEndpoints.cs:31`); ban chỉ `Disabled`, không lý do/appeal; chưa có complaint endpoint. | Chất lượng, lạm dụng, quyền khiếu nại; banned user cần appeal. | Rating comment + moderation queue; ban reason + appeal + evidence; complaint ticket; SLA. | Rating text được moderate; ban có lý do/appeal; complaint có trạng thái. | M |
| DAT-01 | P0 | Dữ liệu | Admin approve/disable không audit; static `X-Identity-Admin-Key` (`docs/06` §5.4); chưa log actor/time/reason; cash mark/refund/ban cũng chưa có audit. | Tranh chấp, gian lận nội bộ, kiểm toán; yêu cầu vận hành. | Admin role/RBAC; audit table append-only; actor/time/reason/before-after; UI/CLI; alert. | Mọi thao tác admin có audit; không dùng static key; review định kỳ. | M |
| PROD-01 | P1 | Sản phẩm | Chưa có masked calling; UI hiện nút gọi bị tắt “Chưa hỗ trợ gọi” (`ToiTripChrome.kt:427`). | Rider/driver cần liên lạc khi chat không đủ; giấu số. | Provider số ảo/token gọi hoặc VoIP; fallback hotline; consent/recording policy. | Gọi được hai chiều; số thật không lộ; log cuộc gọi; chi phí. | M/L |
| PROD-02 | P1 | Sản phẩm | Chưa có notification center; FCM data-only, backend-origin chưa chứng minh (`docs/07` §7.4; `docs/06` §7.3 #5). | Offer/chat/trip updates khi app nền; support. | Lưu notification, read state, deep link; FCM notification+data; test device. | Nhận push khi app kill; mở đúng trip; center đọc lại; không trùng. | M |
| PROD-03 | P1 | Sản phẩm | Chưa có scheduledAt/multi-stop; `docs/07` §9 P2-1/P2-2; pricing/route hash chỉ 2 điểm. | Nhu cầu thị trường, giữ chân; không chặn launch cơ bản. | Schedule state + matching window + reminder; waypoint model + route/pricing. | Đặt trước đúng giờ; nhiều điểm dừng giá/route đúng; huỷ/no-show. | L |
| PROD-04 | P2 | Sản phẩm | Chưa có saved places/receipt export/referral; `docs/07` §9 P1-4/P1-5; referral không có. | Conversion, retention, chia sẻ; không chặn launch. | Saved places CRUD; share receipt PDF/text; referral code + ledger + fraud. | Lưu nhà/cơ quan; share không lộ PII; referral thưởng đúng. | M |
| PROD-05 | P1 | Sản phẩm | Chuỗi hardcode trong Kotlin; `strings.xml` chỉ có app_name; không có values-en; a11y test có (`android/presentation/src/androidTest/kotlin/dev/ridehailing/mobile/presentation/a11y`) nhưng chưa phủ toàn bộ. | Accessibility, localization, store quality; tiếng Việt là chính nhưng cần chuẩn. | String resources; locale; font scale/TalkBack audit; contrast; test. | Không hardcode; TalkBack pass; font 200%; tiếng Anh/Việt nếu cần. | M |
| PROD-06 | P1 | Sản phẩm | Driver không có per-trip history; chỉ daily aggregate (`DriverTripsScreen.kt`; `docs/07` §3.8). | Tài xế đối soát thu nhập/commission; support tranh chấp. | Endpoint `GET /driver/trips` + receipt; filter/date; export. | Từng chuyến có fare/commission/tip/cash status; khớp earnings. | S/M |
| OPS-01 | P1 | Vận hành | `PricingOptions.Region` chỉ HANOI (`PricingOptions.cs:56-58`); pricing table hardcode Hà Nội; chưa config theo city. | Mở thành phố khác; giá/thuế khác. | City/region table, pricing version, config service, feature flag; route provider per city. | Thêm city không deploy code; giá đúng; báo cáo theo city. | L |
| OPS-02 | P1 | Vận hành | Chưa có incentive/bonus/heatmap/supply ops; onboarding chỉ approve ID (`docs/09` P0-6); chưa có support tài xế. | Giữ tài xế, phủ cung, chất lượng. | Onboarding checklist + KYC; bonus rules; heatmap; support; churn. | Driver active theo city; bonus chi đúng; support SLA. | L |
| OPS-03 | P1 | Vận hành | Chưa có product analytics/BI/dashboard/experiment; chỉ OTel counters (`docs/06` §7.3 #14). | Đo funnel, cancel, match rate, unit economics; thử nghiệm giá/promo. | Event taxonomy; warehouse; dashboard; A/B framework; guardrail. | Dashboard launch; experiment có assign/guardrail; số liệu tin cậy. | L |

**CV:** S ≤ 3 ngày; M 1–2 tuần; L > 2 tuần (ước lượng thô, chưa gồm thời gian chờ pháp lý/đối tác).

### Chặn launch (P0)

### Pháp lý

- **LEG-01/02:** chưa có tư cách đơn vị vận tải/giấy phép, phù hiệu xe ô tô; chưa kiểm tra CCCD, GPLX, đăng ký xe, đăng kiểm, bảo hiểm TNDS. Đây là điều kiện để xe và tài xế được chạy, không phải tính năng “nice-to-have”.
- **LEG-03/08:** chưa có hợp đồng điện tử trước chuyến, danh sách hành khách, lưu trữ 3 năm, hóa đơn điện tử gửi khách và cơ quan thuế. Nghị định 158/2024/NĐ-CP yêu cầu cả ba.
- **LEG-04/05/06/07:** chưa có privacy policy/ToS/consent, DPIA/DPO, đường xoá dữ liệu, retention/purge. Nghị định 13/2023 đã hết hiệu lực; áp dụng Luật 91/2025/QH15 + Nghị định 356/2025/NĐ-CP.
- **LEG-09:** chưa có hồ sơ Google Play/App Store, privacy URL, Data safety, account deletion, khai báo background location.

### Tiền

- **PAY-01:** “Đã thu” đang lấy `chargedMinor` kể cả khi chỉ `AUTHORIZED`; không có `CASH_COLLECTED`, không đối soát cuối ngày. Receipt/earnings không đáng tin.
- **PAY-02:** không có ledger công nợ/hoa hồng/hóa đơn/quyết toán. Với tiền mặt, tài xế giữ gross và nền tảng không có cơ chế thu 20%.
- **PAY-05:** promo là config tĩnh, không giới hạn redemption/ngân sách; một mã có thể dùng vô hạn.
- **PAY-06:** API vẫn nhận `CARD/WALLET` dù không có provider; Payment chỉ là simulator. Phải fail-closed chỉ `CASH`.

### An toàn

- **SAF-01:** không SOS, không chia sẻ hành trình. Tai nạn/sự cố ban đêm không có kênh phản ứng.
- **SAF-02:** không hotline, không ticket/SLA, không quy trình sự cố/mất đồ. Nghị định 158/2024/NĐ-CP còn yêu cầu hotline trong hợp đồng.
- **SAF-03:** không chống fake GPS/trip farming/self-dealing; đăng ký không OTP. Rủi ro gian lận promo và cuốc ảo trước khi có doanh thu thật.

### Dữ liệu

**Đang thu thập (theo code):**

- Identity: account identifier (email/E.164), password hash/salt, displayName, phone, role, approved, disabled, MFA secret, refresh token hash (`IdentityDbContext.cs`).
- Driver: displayName, vehicle model/color/plate, location samples, session/epoch (`DriverRecord.cs`).
- Trip: pickup/dropoff, fare snapshot, timestamps, assigned driver, payment method/status (`TripRecord.cs`).
- Chat/rating: nội dung tin nhắn, read cursor, stars/tip (`TripChatMessage.cs`, `TripChatRead.cs`, `TripRating.cs`).
- Device: FCM token (`DeviceTokenRegistrar.kt`, Notification service).
- **Chưa có:** CCCD/địa chỉ/DOB, giấy tờ tài xế/xe, consent record, audit actor.

**Retention/đường xoá:** không có job purge (`docs/06` §4.7, §7.3 #12); backup 14 daily + 8 weekly (`docs/06` §5.7, §6) và chứa PII; log host 14 ngày; hợp đồng 3 năm chưa được lưu. Không có endpoint xoá tài khoản (LEG-06). Hồ sơ tài xế chưa có storage (LEG-02). Audit admin chưa có (DAT-01).

### Checklist trước khi mở bán

- [ ] Có pháp nhân/giấy phép kinh doanh vận tải và hợp đồng với đơn vị vận tải/hợp tác xã; mapping operator–vehicle–driver rõ.
- [ ] Mỗi xe ô tô có phù hiệu “XE HỢP ĐỒNG”; xe máy theo quy định riêng; đăng kiểm, bảo hiểm TNDS, đăng ký xe còn hạn; hệ thống chặn online khi hết hạn.
- [ ] Mỗi tài xế có CCCD, GPLX, hợp đồng lao động/đối tác, tập huấn; hồ sơ được lưu riêng tư, mã hoá, có audit.
- [ ] Mỗi chuyến sinh hợp đồng điện tử đủ trường tối thiểu; khách tải được; lưu tối thiểu 3 năm.
- [ ] Hóa đơn điện tử được phát hành cho 100% chuyến completed; gửi khách và cơ quan thuế; có huỷ/điều chỉnh.
- [ ] Privacy policy/ToS đã publish, version hoá; checkbox consent và consent log hoạt động; rút consent được.
- [ ] DPIA/DPO/data map/vendor DPA/cross-border assessment hoàn tất; biết DB/backup đặt ở đâu.
- [ ] Account deletion + data export + retention/purge job chạy thật; backup mã hoá.
- [ ] Xác nhận tiền mặt (`CASH_COLLECTED`) + đối soát cuối ngày + ledger công nợ/hoa hồng.
- [ ] Refund/overcharge/cancellation SOP có ticket, audit, biên nhận; chính sách hiển thị trước khi đặt.
- [ ] Promo có redemption limit/budget; chặn dùng lại cùng user/device/trip.
- [ ] API fail-closed chỉ `CASH`; simulator/dev payment route tắt ở production.
- [ ] SOS 113/115 + share trip + hotline + incident/lost-item runbook đã diễn tập.
- [ ] OTP phone, mock-GPS flag, device binding, velocity/self-dealing checks bật.
- [ ] Admin RBAC + audit append-only + driver approval queue; không dùng static admin key.
- [ ] Store listing/Data safety/background location/account deletion URL được duyệt.
- [ ] TalkBack/font scale/contrast pass; chuỗi không hardcode; locale rõ.
- [ ] Giá theo thành phố cấu hình được không cần deploy; dashboard funnel/cancel/match/unit economics.
- [ ] Backup/restore drill có biên bản; legal/accountant sign-off trước go-live.

### Cần luật sư/kế toán xác nhận

1. **Mô hình pháp lý:** nền tảng kết nối hay đơn vị vận tải; ai ký hợp đồng, ai chịu trách nhiệm phù hiệu/đăng kiểm/bảo hiểm; xe thuê ngoài có được không.
2. **Hợp đồng điện tử:** nội dung tối thiểu, cách ký/consent, thu thập CCCD/địa chỉ, lưu 3 năm, chia sẻ dữ liệu với Bộ Công an từ 01/01/2028.
3. **Dữ liệu cá nhân:** phạm vi Luật 91/2025 + Nghị định 356/2025; DPIA/DPO; chuyển dữ liệu xuyên biên giới; Nghị định 53/2022/NĐ-CP; breach notification; dữ liệu nhạy cảm (CCCD/vị trí).
4. **Thuế:** VAT 8% hay 10% và thời hạn ưu đãi; hóa đơn điện tử từ máy tính tiền; hóa đơn hoa hồng; khấu trừ PIT cho tài xế; ghi nhận doanh thu tiền mặt.
5. **Payment licensing:** chỉ tiền mặt có bị coi là trung gian thanh toán không; nếu mở ví/thẻ; nền tảng có giữ tiền khách không.
6. **Consumer protection:** điều khoản huỷ/hoàn/surge/phạt; xử lý khiếu nại; ngôn ngữ hợp đồng; thời hạn phản hồi.
7. **Bảo hiểm:** bảo hiểm TNDS bắt buộc, bảo hiểm hành khách, trách nhiệm nền tảng khi tai nạn.
8. **App store:** account deletion, background location, Data safety, transport app policy tại thời điểm phát hành.
9. **Quan hệ lao động:** tài xế là nhân viên hay đối tác; BHXH/thuế; chấm dứt và xử lý công nợ.
10. **Nghị định 158/2024/NĐ-CP và 218/2026/NĐ-CP:** điều kiện thu tiền/hợp đồng từng chuyến, loại hình vận tải, hồ sơ đăng ký, mức xử phạt; phân biệt rõ **xe ô tô** và **xe máy/xe ôm công nghệ**.

> Các mục trên **không được chốt bằng engineering**. Cần văn bản xác nhận của luật sư/kế toán và lưu cùng hồ sơ tuân thủ trước khi mở bán.

## 8. Gate GO/NO-GO theo miền

> Chỉ **GO** khi tất cả điều kiện trong cột "Điều kiện GO" có nghiệm thu. Không
> dùng cảm nhận hoặc "đã đọc code".

| Miền | Điều kiện GO tối thiểu | Hiện tại | Kết luận |
|---|---|---|---|
| Backend | `up --wait` xanh với artifact prod; migration versioned; readiness thật; DLQ có redrive | BE-01/02/03/12 mở | **NO-GO** |
| Bảo mật | Admin đóng ở edge hoặc JWT+MFA+RBAC+audit; rate limit IP/account; token không rời app-private; consent/retention/xoá | SEC-02/03/04/05 mở | **NO-GO** |
| Android | Offer đến tay tài xế không cần bấm; receipt đúng trạng thái; endpoint cố định; token không backup; 2-device no-adb có receipt | AND-01/02/03/04 mở | **NO-GO** |
| Vận hành | Alert ngoài host; restore drill có biên bản; rollback < 15 phút; on-call/runbook | OPS-01/02/03/04 mở | **NO-GO** |
| Pháp lý | Tư cách vận tải/hợp đồng đơn vị; KYC tài xế-xe; hợp đồng điện tử; hóa đơn điện tử; privacy/consent/DPIA | LEG-01/02/03/04/05/08 mở | **NO-GO** |
| Tiền | Ledger tiền mặt/hoa hồng; mark PAID; promo có hạn mức; chỉ CASH | PAY-01/02/05/06 mở | **NO-GO** |
| An toàn | SOS + share trip + hotline + ticket/SLA; chống fake GPS/trip farming | SAF-01/02/03 mở | **NO-GO** |

**Kết luận:** pilot có thể tiếp tục để demo nội bộ, nhưng **không được mở cho
người dùng thật** cho đến khi nhóm A-D ở mục 2 đóng.

## 9. Lộ trình trả nợ

### 0-2 tuần: làm cho hệ thống đúng sự thật

- Sửa **BE-01** (Rabbit TLS) + boot thật artifact prod trong CI/staging.
- **BE-02** migration Payment/Notification; **BE-03/BE-26** readiness thật.
- **AND-03/BE-28** receipt theo `paymentStatus`; **AND-01** offer discovery.
- **AND-02/AND-12** endpoint cố định + versionCode/versionName khớp tag.
- Chốt "pilot demo" vs "pilot thật": demo nội bộ dùng bot, ghi rõ trong kịch bản.

### 2-4 tuần: không mất dữ liệu, không mất quyền

- **OPS-02/OPS-16/SEC-09** offsite backup mã hoá + restore drill có biên bản.
- **OPS-03** monitor ngoài host + alert điện thoại/chat.
- **SEC-03/BE-09** đóng admin ở edge hoặc admin JWT+MFA+RBAC+audit.
- **SEC-02/BE-08** ForwardedHeaders + rate limit IP/account.
- **SEC-04/AND-04** bỏ token khỏi backup, ưu tiên Keystore.
- **PAY-05/PAY-06** promo redemption + fail-closed CASH.

### 4-8 tuần: được phép thu tiền và mở cho người ngoài

- **PAY-01/PAY-02** `CASH_COLLECTED` + ledger công nợ/hoa hồng/quyết toán.
- **LEG-01/02/03/08** giấy phép/hợp đồng đơn vị vận tải, KYC, hợp đồng điện tử,
  hóa đơn điện tử (cần luật sư/kế toán).
- **LEG-04/05/06/07** privacy/consent/DPIA/retention/xoá dữ liệu.
- **SAF-01/02** SOS/share trip/hotline/ticket.
- **AND-11** R8 + keep rules; **AND-25** connected tests; pentest trước launch.

### 8-12 tuần: vận hành được ở quy mô nhỏ

- **OPS-04/OPS-08** registry + digest + rollback drill; deploy có approval.
- **OPS-06/OPS-07/OPS-14** metrics/trace/log shipping + dashboard RED/USE.
- **OPS-05/OPS-15/OPS-17/OPS-18** quyết định single-host, on-call/runbook,
  resource limit, disk headroom.
- **LEG-09** hồ sơ store; **OPS-01/02/03 (product)** city config, analytics,
  driver ops.

## 10. Cách dùng và cập nhật

- Đọc kèm `docs/10-HANDOFF.md` (môi trường, build, E2E, việc P0 tức thời) và
  `docs/09` (trạng thái, quyết định).
- Mỗi khi đóng một mục: thêm dòng vào bảng "Đã đóng" dưới đây với bằng chứng,
  không xoá khỏi bảng nợ gốc.
- Mỗi quý (hoặc trước mỗi release lớn): chạy lại 5 audit, cập nhật số P0/P1/P2.
- Nếu một mục P0 không thể đóng trước ngày dự kiến: ghi rõ người chấp nhận rủi ro,
  thời hạn, và biện pháp giảm thiểu. Không im lặng bỏ qua.

### Đã đóng

| ID | Ngày | Bằng chứng | Người xác nhận |
|---|---|---|---|
| _(chưa có)_ | | | |

## 11. Liên kết

- `docs/09-status-roadmap-and-decisions.md` - trạng thái đã xác minh, P0/P1/P2 gốc.
- `docs/10-HANDOFF.md` - bàn giao vận hành, môi trường, build, E2E.
- `docs/08-operations-testing-and-release.md` - runbook deploy/test/release.
- `docs/06-architecture-and-technology.md` - kiến trúc, tradeoff.
- `docs/07-product-features-and-flows.md` - tính năng, luồng, demo script.
