# 09 — Trạng thái, roadmap và quyết định (post-05D)

> **Cập nhật 2026-11-27 18:00:** API E2E `scripts/e2e/toi_pilot_e2e.py` đã **PASS 56/56** trên stack thật (local gateway); bot E2E normal mode **PASS** nhiều lần (offer → accept → arrive → PIN → start → movement → complete → receipt) và rider active-trip hiển thị driver card/stepper/receipt. Hai dòng `CHUA XAC MINH` cho API/bot trong bảng dưới là trạng thái trước các lần rerun này. **Full two-device no-adb E2E vẫn NOT_RUN**, rescue transport vẫn chưa bật.


> **Ngày:** 2026-11-27. **Phạm vi:** worktree `leader-ui-v2-toi`, nhánh `main`,
> sau khi hoàn tất bộ playbook 05A–05D. **Tính chất:** bản tổng hợp trạng thái
> và quyết định, không phải biên bản kiểm thử.
>
> **Quy tắc bằng chứng:** chỉ ghi `CÓ BIÊN BẢN` khi có receipt/log/ảnh trong
> worktree; `BASELINE` là kết quả đã chạy ở head cũ, không phải rerun của cây
> hiện tại; `CHƯA XÁC MINH` là có code nhưng không có biên bản chạy. Không có
> mục nào trong tài liệu này tự tạo ra một kết luận PASS. Phiên tổng hợp này
> **không chạy** build, test, Docker hay adb.

---

## 1. Trạng thái xác minh hiện tại

### 1.1 Cách đọc trạng thái

| Nhãn | Nghĩa | Dùng cho |
|---|---|---|
| **CÓ BIÊN BẢN** | Có receipt/log/XML/ảnh trong repo, ghi rõ head và thời điểm | Kết quả đã thực thi |
| **BASELINE** | Có biên bản nhưng ở head/baseline cũ (v1.1.0 hoặc worktree D) | Tham chiếu, không phải trạng thái cây hiện tại |
| **CHƯA XÁC MINH** | Đọc thấy code/test, không thấy biên bản chạy tương ứng | Việc còn phải chứng minh |
| **KHÔNG CÓ** | Không thấy triển khai trong phạm vi đã đọc | Ngoài phạm vi pilot |
| **CHẶN** | Phụ thuộc bên ngoài đang chặn | CI, tài khoản, hạ tầng |

### 1.2 Bảng tổng hợp

| Hạng mục | Bằng chứng hiện có | Trạng thái | Chứng minh được | Không chứng minh |
|---|---|---|---|---|
| **API E2E** (`scripts/e2e/toi_pilot_e2e.py`) | Script phủ login/refresh/logout, admin approve, go-online, quote/promo, create → offer → accept → arrive → PIN → start → chat → complete → receipt → earnings → membership; wrong-rider 404; terminal chat 409 | **CHƯA XÁC MINH** | Kịch bản và hợp đồng HTTP đã được viết | Chưa có receipt chạy qua Gateway; README ghi chỉ syntax-check. Script cần `E2E_DRIVER_TOKEN` có claim phiên Driver; chưa dùng header grant |
| **Bot E2E** (`scripts/demo/driver_bot.py`) | Bot API thật: login, session recovery, go-online, nhận offer, accept, đọc/verify PIN, start, stream vị trí, complete, offline; có nhánh rescue | **CHƯA XÁC MINH** | Có thể thay tài xế thật ở tầng API; có dry-run/compile | Chưa thấy biên bản chạy live; chưa chứng minh cùng lúc với app Driver |
| **API-level lifecycle cũ** | Bảng bằng chứng trong `docs/DEMO-PRESENTATION.md` ghi create → reserve → accept → PIN verify → start → complete, `isPaymentAuthorized=true` | **BASELINE** | Từng có đường đi API-level | Không phải device E2E; nguồn dẫn `DEMO-READINESS` không có trong worktree này |
| **Android JVM** | v1.1.0: **802/802** (app 28, data 246, domain 62, presentation 466). Artifact XML hiện có: **1.274 test, 0 failure** (data 359, domain 62, presentation 850, app 3) | **BASELINE / một phần** | Logic domain/data/presentation có receipt cục bộ | App module chỉ có 3 test trong artifact; không phải full-suite receipt của cây hiện tại |
| **Backend unit/integration** | v1.1.0 Build Release **0 lỗi**; Testcontainers **1.168/1.177**, 9 lỗi `/bin/sh` trên Windows | **BASELINE / một phần** | Build và phần lớn test service chạy được | 9 lỗi môi trường; chưa có rerun đầy đủ cây post-merge |
| **UI connected** | v1.1.0: presentation **197/197**, app **6/6**, head `e9a0d7a`, emulator API 36. D-W13: presentation **109/109** trên phone và **109/109** trên tablet (worktree D) | **BASELINE** | Compose/navigation/permission/FGS/recreation chạy trên emulator | Không phải điện thoại thật; không phải backend thật; chưa rerun cây hiện tại |
| **Device / hai thiết bị** | `REAL_TWO_DEVICE: NOT_RUN`; checklist E2E chưa có biên bản | **CHƯA XÁC MINH** | Checklist 0–6 đã có | Không có bằng chứng rider + driver trên hai máy, no-adb, 4G |
| **Deploy zero-cost** | `docker compose config` + `caddy validate`; bundle 12 service | **CHƯA XÁC MINH** | Cấu hình parse/validate | Chưa start stack, chưa có receipt Oracle instance, chưa restore drill, chưa có URL public ổn định |
| **GitHub/CI** | Actions fail ~2 giây, zero step, do billing; `main` không protected | **CHẶN** | Biết nguyên nhân và cách sửa | Không có CI xanh; không có required check |

### 1.3 Kết luận trạng thái

- **05D có phần triển khai Android/Driver:** FGS vị trí, permission/recovery, Driver
  Home/Offer/PIN/Start/Complete, session grant bootstrap, process-kill probe.
  Biên bản D-W13/W14 nằm trong `evidence/member-d`; chưa phải rerun cây post-05D
  và chưa phải hai thiết bị.
- **M0 / Core Gate chưa đạt.** `ORIGINAL_G1: NOT_PROVEN`; `REAL_TWO_DEVICE: NOT_RUN`
  vẫn giữ nguyên theo `DEC-W10-G1` và `DEC-W10-ANDROID-EVIDENCE`.
- **Demo gate hiện là NO-GO.** Có code cho gần đủ luồng, nhưng thiếu biên bản
  release auth, admin duyệt/audit, E2E no-adb và release APK đúng URL.
- **Không được gọi “production-ready”, “E2E pass” hay “FCM backend-origin pass”**
  nếu chưa có receipt mới tương ứng.

---

## 2. Backlog P0/P1/P2

### 2.1 Quy ước

- **Owner:** `A` = Rider/Trip; `B` = Driver/Matching; `C` = Platform/Identity/
  Payment/Notification/Deploy; `D` = Android; `L` = Leader/QA.
- **Ước lượng:** người-ngày thô, chưa gồm thời gian chờ duyệt, thiết bị, tunnel.
- **P0** = điều kiện trước demo; **P1** = sau demo, trước pilot vận hành;
  **P2** = sau pilot, trước thương mại.

### 2.2 P0 — Trước demo

| ID | Việc | Owner | Phụ thuộc | Ước lượng | Tiêu chí xong |
|---|---|---|---|---|---|
| **P0-1** | Auth release | D + C | Identity production, URL HTTPS, keystore, claim `driverApproved`, grant phiên Driver | 0,5–2 ngày | Cài release sạch, đăng ký/login, kill/relaunch giữ phiên; refresh một lần không loop; logout xoá token/không back; Driver chờ duyệt bị 403 `DRIVER_NOT_APPROVED`; sau duyệt refresh/re-login, recover grant và gọi được accept/start; log/ảnh không có token/mật khẩu/demo password |
| **P0-2** | E2E no-adb hai thiết bị | L + A/B/C/D | Stack healthy, migration đủ, driver seed AVAILABLE, tunnel ổn định, 2 điện thoại 4G, release APK đúng URL | 1–2 ngày | Checklist 0–6 có ảnh/video/log: login, GPS/OSM, quote/promo, create, offer/accept, PIN, start, chat, complete, receipt/rating, membership, earnings; không adb/USB; SSE reconnect; không P0/P1 mở |
| **P0-3** | Release APK đúng URL | D + C | DNS/HTTPS ổn định, Caddy/tunnel, keystore ngoài repo | 0,5 ngày | Build bằng hai URL HTTPS; ghi commit + URL + SHA-256; `apksigner verify`; quét APK không có `10.0.2.2`, `127.0.0.1`, `localhost`, `trycloudflare.com`, demo password, `ToiDemoActivity`; cài máy sạch login qua 4G |
| **P0-4** | Receipt cash trung thực | A + D | Receipt API, quy ước trạng thái cash | 0,5–1 ngày | Chuyến CASH hiện cước/tip/tổng/phương thức; **không** hiện “Đã thu” nếu chưa có xác nhận; receipt Rider và earnings Driver khớp; test CASH và terminal |
| **P0-5** | Chat basic E2E | A + D | Gateway `/rides`, Trip chat, Android chat/VM, trạng thái chuyến | 1 ngày | Hai chiều ≤3 giây khi mở màn hình; badge tăng/giảm đúng; retry cùng `clientMessageId` không tạo tin thứ hai; terminal không gửi được; người ngoài 404 |
| **P0-6** | Admin duyệt tài xế | C + A | Admin key, danh sách account, audit, thông báo trạng thái | 1–2 ngày CLI/HTTP + audit; 3–5 ngày nếu làm UI | Duyệt/disable idempotent; audit ai/khi nào; key ngoài repo; danh sách chờ xem được không query DB; token chưa duyệt gọi API tài xế bị 403; Driver thấy đúng trạng thái |

**Thứ tự đề xuất:** P0-3 → P0-1 → P0-6 → P0-2; P0-4 và P0-5 chạy song song
trong lúc chuẩn bị E2E. Bot E2E không phải gate demo; chỉ dùng làm công cụ trình
diễn/fallback và phải có receipt riêng nếu muốn tính là bằng chứng.

### 2.3 P1 — Sau demo

| ID | Việc | Owner | Phụ thuộc | Ước lượng | Tiêu chí xong |
|---|---|---|---|---|---|
| **P1-1** | Cash/manual mark PAID | A + C | Endpoint Trip xác nhận cash, audit, quyền Driver/admin | 2–4 ngày | Mark PAID idempotent; chỉ chuyến `COMPLETED`; receipt đổi trạng thái; earnings đúng; audit ai/khi nào; không thể mark chuyến chưa hoàn tất |
| **P1-2** | Profile edit | C + D | `PATCH /auth/me`, validate phone/email, session claim | 1–2 ngày | Sửa tên/số điện thoại; trùng số bị từ chối; không đổi role/approval; session cũ không phá login |
| **P1-3** | Call/chat push | C + D | Số che/token gọi, FCM data + deep link, quyền gọi | 3–5 ngày | Rider gọi được tài xế; push chat/offer khi app nền; deep link mở đúng chuyến; không lộ số/PII; fallback polling |
| **P1-4** | Saved places | A + D | Bảng `rider_places`, CRUD, giới hạn, validate toạ độ | 2–3 ngày | Thêm/xoá/đổi tên nhà/cơ quan; giới hạn số lượng; toạ độ hợp lệ; không lộ địa điểm cho người khác |
| **P1-5** | Receipt share | D | Share intent, che PII/token | 1–2 ngày | Chia sẻ text/ảnh receipt; không có token/số điện thoại/địa chỉ đầy đủ; nội dung khớp receipt gốc |
| **P1-6** | Earnings breakdown | A + D | `taxMinor`, `commissionMinor`, `driverNetMinor`, `netTotalMinor` | 1–2 ngày | Bảng gross → commission → tax → net theo ngày/hạng; nhãn “projection”, không phải payout; cash status rõ |
| **P1-7** | SSE timeout | D | OkHttp read timeout riêng cho stream | 0,5 ngày | Timeout > heartbeat 15 giây; reconnect có backoff; không reconnect loop khi stream idle |

### 2.4 P2 — Sau pilot

| ID | Việc | Owner | Phụ thuộc | Ước lượng | Tiêu chí xong |
|---|---|---|---|---|---|
| **P2-1** | Schedule ride | A + B + D | `scheduledAt`/state, matching theo cửa sổ, nhắc giờ, huỷ/no-show | 1–2 tuần | Đặt trước; matching đúng cửa sổ; nhắc trước giờ; chính sách huỷ/no-show; giá và múi giờ rõ |
| **P2-2** | Multi-stop | A + B + D | Waypoint model/FSM, Valhalla nhiều điểm, pricing, receipt | 2–4 tuần | Thêm/xoá điểm; tính lại giá/ETA; route hash; receipt khớp; không mất điểm |
| **P2-3** | SOS/share trip | A + C + D | Share token read-only, Notification/SMS, chính sách dữ liệu | 1 tuần | Chia sẻ hành trình; SOS đến liên hệ; link hết hạn; không lộ vị trí ngoài phạm vi |
| **P2-4** | KYC upload | C + D | Storage mã hoá, antivirus, admin review, audit | 2–4 tuần | Upload giấy tờ; admin duyệt/từ chối; lưu trữ có kiểm soát; audit; không lộ PII |
| **P2-5** | Payout | C + A | Provider/bank, ledger, KYC, thuế, đối soát | 3–6 tuần | Chuyển tiền theo kỳ; đối soát commission/tax; sao kê; xử lý hoàn/chargeback; không còn zero-cost |
| **P2-6** | Notification center | C + D | Persistence/read state, FCM, deep link | 1 tuần | Danh sách thông báo; đã đọc; deep link ổn định; không trùng; PII che |
| **P2-7** | Animation overhaul | D | Design system, không backend | 1–2 tuần | Animation mới; giữ hiệu năng; TalkBack; không regression màn hình |

---

## 3. Blockers và giới hạn đã biết

| # | Khu vực | Hiện trạng | Tác động | Điều kiện gỡ |
|---|---|---|---|---|
| **B-1** | **Driver session/grant** | Token Identity không mang claim phiên Driver; grant đi qua header `X-Driver-Session-Epoch`/`X-Driver-Session-Id`; E2E vẫn cần token mint riêng | Bot/app cùng account vô hiệu phiên nhau; login một mình không đủ, cần grant hiện tại; release chưa xác minh | Một grant/account; không chạy bot + app cùng account; test header grant trên release |
| **B-2** | **Location freshness/GEO** | Go-online nhận fix ≤2 phút; Matching (Redis GEO) freshness 60 giây, radius 2 km, budget 20; nearby cell 250 m, mỗi cell cần ≥3 tài xế | Tài xế stale không matchable; demo một tài xế sẽ không thấy nearby; GPS/clock lệch bị loại | Heartbeat đều; đồng bộ clock; test GPS deny/off/timeout; không demo nearby một tài xế |
| **B-3** | **Replacement transport** | Rescue cần cờ Trip `ReplacementTransport` + `DriverReplacementEvidence`, cờ Matching `ReplacementAuthority` + service token; compose production chưa bật; một rescue/chuyến | Rescue được nhận nhưng không mở round/offer mới nếu thiếu worker | Bật đúng thứ tự (Matching trước), mint token, test rescue; nếu không thì bỏ demo rescue |
| **B-4** | **Cash/manual payment** | Receipt có dòng “Đã thu” lấy `chargedMinor`; status có thể chỉ `AUTHORIZED`; chưa có `CASH_COLLECTED`/`CASH_NOT_CONFIRMED` hay mark PAID | UI có thể ngụ ý đã thu; membership dựa trên “completed + paid”; earnings là projection | Sửa nhãn/trạng thái cash, thêm xác nhận có audit; test CASH và terminal |
| **B-5** | **Call/chat push** | Không có gọi/masked number; chat polling 2 giây; FCM backend-origin/deep link chưa xong | Bỏ lỡ offer/chat khi nền; không có kênh gọi | P1-3: số che/token gọi, FCM data + deep link, fallback; test máy thật |
| **B-6** | **Schedule** | Không có `scheduledAt`, state, cửa sổ matching hay nhắc giờ | Chưa đặt xe hẹn giờ | P2-1; không mô tả như đã có |
| **B-7** | **KYC/payout** | Không có upload/OCR/review, ledger, provider, thuế/đối soát | Không vận hành tài xế thật ở quy mô thương mại; payout phá zero-cost | P2-4/P2-5; cần quyết định pháp lý/compliance và ngân sách |
| **B-8** | **FCM/HyperIsland** | Client FCM + topic smoke (debug) trên Xiaomi 2211133C và Samsung SM-X110; backend-origin/deep link pending; HyperIsland Focus chưa có biên bản | Push chỉ là hint; offer khi nền có thể không đến | Provision Firebase project/service account, bật `compose.notification.yaml`, test backend-origin; ghi rõ HyperIsland chưa xác minh |
| **B-9** | **Oracle rejection** | Chưa có receipt instance Oracle; account/card verification hoặc “Out of host capacity” có thể từ chối | Không có compute public ổn định; demo phụ thuộc PC/tunnel | Thử A1 ở AD khác hoặc dùng PC + Cloudflare Tunnel; lưu receipt instance/health |
| **B-10** | **GitHub/CI** | Actions billing-blocked: fail ~2 giây, zero step; `main` không protected | Không có remote green; merge dựa local evidence; rủi ro regression | Nạp billing/spending limit; draft PR kiểm tra step chạy; sau đó bật required checks |
| **B-11** | **Khác** | Payment/Notification schema production; SSE client timeout 10 giây < heartbeat 15 giây; admin endpoint lộ ở edge; R8 tắt | First boot production có thể thiếu bảng; SSE reconnect sớm; admin key là phòng thủ chính; APK lớn | Migration production rõ; P1-7; chặn admin ở edge + audit; bật R8 sau test |

---

## 4. Decision register — bản tổng hợp

### 4.1 Quyết định kiến trúc chính thức (DECISION-LOG)

| ID | Quyết định | Trạng thái | Hệ quả cho pilot |
|---|---|---|---|
| **DEC-W10-G1** | Durable-core là checkpoint riêng; G1 lifecycle mở; Start fail-closed `412` | `APPROVED_BY_TECHNICAL_LEADER` | Không gọi G1/M0 GREEN; W12 sở hữu lifecycle/PIN |
| **DEC-W10-DRIVER-RELEASE** | Guarded HTTP là đường release duy nhất; không consumer Rabbit release | `APPROVED_BY_TECHNICAL_LEADER` | Release đúng Trip/Driver/reservation, idempotent, fail-closed |
| **DEC-W10-PAYMENT-VOID** | RabbitMQ là transport production cho Void; HTTP chỉ Development | `APPROVED_BY_TECHNICAL_LEADER` | Không dùng HTTP Void làm bằng chứng production |
| **DEC-W11-RESCUE-PAYMENT** | Cùng Trip/FareSnapshot/charge; tối đa một rescue | `APPROVED_DESIGN_DIRECTION` | Không tạo authorization/charge thứ hai khi đổi tài xế |
| **DEC-W11-REPLACEMENT-TRANSPORT** | Trip admission bền + Matching intake + precheck auth; default deny | `APPROVED_DESIGN_DIRECTION` | Rescue chỉ chạy khi bật đủ cờ |
| **DEC-W12-ORDINARY-MATCHING-TRANSPORT** | CreateRide phát `RideRequested` round 0; Matching intake/execution | `APPROVED_BY_TECHNICAL_LEADER` | Matching thường có đường production |
| **DEC-W12-MATCHING-FOLLOWUPS** | Cancel evidence; release trước accept mở round; progress chỉ là fact | `APPROVED_BY_TECHNICAL_LEADER` | Không mất reservation; không dùng progress làm assignment truth |
| **DEC-W10-ANDROID-EVIDENCE** | Single-JVM không phải two-device | `APPROVED_BY_TECHNICAL_LEADER` | `TWO_DEVICE_EXECUTED: NO` |
| **DEC-W10-CI-GOVERNANCE** | Khôi phục CI trước, branch protection sau | `APPROVED_BY_TECHNICAL_LEADER` (proposal) | Chưa áp dụng; CI vẫn billing-blocked |

> `APPROVED_DESIGN_DIRECTION` là hướng thiết kế cho contract tương lai, **không**
> phải xác nhận code đã chạy hoặc gate đã GREEN. Trạng thái chính xác của từng
> entry nằm trong `docs/DECISION-LOG.md`.

### 4.2 Quyết định pilot (code + tài liệu, không phải DEC ID)

| Quyết định | Nội dung chốt | Hệ quả / giới hạn |
|---|---|---|
| **Quote lock** | `POST /quotes` tạo `quote-v2`, TTL 5 phút, lưu snapshot + route hash; CreateRide kiểm tra chủ sở hữu/hạn/điểm/hạng/payment/promo/route hash rồi đóng băng đúng snapshot, không tính lại | Giá do server chốt; `quoteId` vẫn optional cho tương thích nên API có thể tạo chuyến không quote; UI production chặn submit khi hết hạn |
| **Membership authority** | Trip sở hữu hạng/benefit; cửa sổ 30 ngày trượt; chỉ chuyến `COMPLETED` + đã trả; tier theo số chuyến **hoặc** chi tiêu; discount áp sau promo, trước VAT/minimum; override là config deployment | Không có admin HTTP/điểm/expiry; discount được freeze vào quote; membership UI chỉ đọc |
| **Driver approval** | Identity admin approve + claim `driverApproved`; Gateway/Driver/Trip đều trả 403 `DRIVER_NOT_APPROVED`; UI chỉ là lớp chặn phụ | Không dựa vào UI; nhưng chưa có danh sách chờ/audit/UI admin; admin key là tuyến phòng thủ chính |
| **Polling vs SSE** | Trip status dùng SSE (`/rides/{id}/events`) + polling/refetch fallback; SSE phát khi `statusVersion` đổi, heartbeat 15 giây, đóng terminal/10 phút; chat vẫn polling 2 giây | SSE là hint, không phải authority; không replay/`Last-Event-ID`; client timeout 10 giây đang ngắn hơn heartbeat |
| **Chat idempotency** | `clientMessageId` sender-scoped + partial unique index `(trip_id, sender_id, client_message_id)`; replay cùng body trả 200, khác body 409 `CHAT_DUPLICATE_KEY`; read cursor monotonic; 20 tin/phút/người/chuyến | Chống trùng khi retry; rate limit in-process, không cross-instance; chat đóng sau terminal |
| **Zero-cost deployment** | Một host Oracle A1 2 OCPU/12 GB hoặc PC; Caddy + DuckDNS/Cloudflare Tunnel; PostgreSQL/Redis/RabbitMQ/Valhalla tự host; chỉ Caddy mở 80/443; không HA/SLA | Bundle đã validate config, **chưa chạy stack**; Oracle idle reclaim/capacity/card là rủi ro; backup/restore là đường sống |
| **ACB/Tingee dropped** | Tích hợp chuyển khoản/QR ngân hàng (ACB/Tingee) **bị loại** khỏi phạm vi pilot; không thấy code/cấu hình/tài liệu trong worktree | Pilot chỉ CASH; muốn quay lại cần hợp đồng merchant, webhook xác nhận, đối soát, hoàn tiền, audit |
| **Payment simulator** | Payment chỉ authorize/capture/void giả lập; không có tiền thật, refund/chargeback | Receipt/earnings là projection; không dùng làm sao kê/payout |
| **Replacement transport** | Rescue dùng admission bền + Matching intake + precheck auth; bật bằng cờ, default deny; một rescue/chuyến | Production compose chưa bật; thiếu worker thì rescue không có offer mới |

> ACB/Tingee không có entry riêng trong `DECISION-LOG.md`; đây là bản ghi trạng
> thái “dropped” theo chỉ đạo tổng hợp, không phải một DEC ID.

### 4.3 Quyết định còn mở

| Chủ đề | Câu hỏi cần chốt | Owner |
|---|---|---|
| Cash status | Ai xác nhận đã thu? Dùng `CASH_COLLECTED` hay `CASH_NOT_CONFIRMED`? Có cần admin mark PAID? | A + C + L |
| Quote bắt buộc | Có bắt buộc `quoteId` trên `POST /rides` để đóng đường re-price legacy? | A + L |
| Admin | CLI hay UI? Audit lưu ở đâu, ai được duyệt/disable? | C + L |
| Push/call | Firebase project nào? Có masked number hay token gọi? HyperIsland có nằm trong cam kết? | C + D + L |
| Commercial | Payment/payout/KYC provider nào? Có chấp nhận phá zero-cost? | L |

---

## 5. Chính sách release/tag và mốc tiếp theo

### 5.1 Chính sách tag/release

1. **Chỉ tag từ cây sạch**, tại commit đã ghi, sau khi P0 tương ứng có biên bản
   và không còn S0/S1 mở. Không tag một cây “gần xong” để lấy số. Chính sách này
   áp dụng từ 2026-11-27; các tag cũ (`v1.0.0`, `v1.1.0`) giữ nguyên lịch sử.
2. **Tag bất biến** dạng `vMAJOR.MINOR.PATCH`; `versionCode` tăng đơn điệu cho
   mọi APK phát ra; `versionName` khớp tag/release notes.
3. **Bộ asset tối thiểu:** debug APK (nếu phát), release APK, R8 mapping (nếu
   bật), `SHA256.txt`, `BUILD-INFO.txt`; ghi rõ APK test-signed hay production-signed.
4. **Không có production key trong repo.** Keystore ngoài repo, backup tối thiểu
   hai bản; APK test-signed phải được dán nhãn “Test Only”.
5. **Release notes phải có mục “Not claimed”** liệt kê gate chưa đạt; không dùng
   ngôn ngữ “production-ready” cho pilot.
6. **Mỗi tag gắn với evidence:** head, ngày, lệnh chạy, receipt id, thiết bị/
   emulator, URL public (không kèm secret). Thiếu evidence thì chỉ là build, không
   phải release.
7. **Rollback:** ghi tag + image/digest trước deploy; hotfix tạo tag patch mới,
   không di chuyển tag cũ; không force-push tag.

### 5.2 Trạng thái release hiện tại

| Mục | Trạng thái | Ghi chú |
|---|---|---|
| `v1.0.0` | Superseded | Giữ lịch sử |
| `v1.1.0` | Release of record tại `e9a0d7a` | Test-signed; versionCode 2; 802/802 JVM, 197/197 + 6/6 connected baseline; không phải production |
| `main` post-merge | Chưa tag | Có demo/TỚI v2, FCM client, login redesign; chưa có consolidated receipt |
| APK release hiện có | **Không phát** | Theo audit, trỏ Quick Tunnel tạm; cần rebuild URL ổn định và quét DEX |
| Production signing | **Không có** | Không có keystore/Play credential trong repo |

### 5.3 Mốc tiếp theo

| Mốc | Phạm vi | Điều kiện exit | Ước lượng |
|---|---|---|---|
| **D1 — Demo-ready** | P0-1…P0-6; release APK; admin duyệt; E2E no-adb; receipt cash; chat | Checklist E2E 0–6 có biên bản; không S0/S1; rehearsal hai lần từ clean reset; fallback video/API | 4,5–8,5 ngày người + 1–2 ngày rehearsal |
| **D2 — Pilot vận hành** | P1-1…P1-7; mark PAID; earnings; profile; push/call; saved places; share | D1 xong; cash đối soát được; push/chat có fallback; không P0 defect; có audit/admin | 2–4 tuần |
| **D3 — Thương mại** | P2 + KYC/payout + HA/backup/CI/security/legal | D2 xong; CI xanh + branch protection; production signing/store; KYC/payout/ledger; load/security/privacy review; SLA/support | 12–24 tuần (không cam kết) |

> `D1–D3` là mốc nội bộ của tài liệu này; **không thay** các mốc canonical
> `M0–M3` trong `docs/03-verification-demo.md`. `M0` vẫn là One Ride và chưa đạt.

---

## 6. Rủi ro và go/no-go

### 6.1 Risk register

| # | Rủi ro | Xác suất | Tác động | Giảm thiểu |
|---|---|---|---|---|
| R-1 | E2E hai máy thất bại sát demo | Cao | Cao | Freeze sớm, rehearsal 2 lần, video/API fallback, điện thoại dự phòng |
| R-2 | Tunnel/URL đổi hoặc hết hạn | Cao | Cao | Dùng DuckDNS/Caddy hoặc named Cloudflare Tunnel ổn định, không Quick Tunnel; kiểm tra DNS/HTTPS trước giờ |
| R-3 | Bot/app Driver vô hiệu phiên của nhau | Trung bình | Cao | Một grant/account; không chạy bot + app cùng account; recover một lần; test header grant |
| R-4 | Vị trí stale >60 giây hoặc GPS deny | Trung bình | Cao | Heartbeat đều; permission UX; test GPS off/timeout; không demo nearby một tài xế |
| R-5 | Receipt cash ngụ ý đã thu | Cao | Trung bình | P0-4: bỏ “Đã thu”/thêm trạng thái; test CASH; đào tạo demo không nói “đã thu” |
| R-6 | Admin key lộ/không audit | Trung bình | Cao | Chặn admin ở edge, rotate key, audit, không dùng chung key |
| R-7 | FCM backend-origin không giao | Trung bình | Cao | Không hứa push; polling/refetch fallback; test trước demo nếu muốn trình diễn |
| R-8 | Oracle từ chối/capacity | Trung bình | Cao | Phương án PC + Cloudflare Tunnel; không chặn demo vào Oracle |
| R-9 | CI không xanh, merge không kiểm | Cao | Trung bình | Local receipt + review thủ công; sửa billing trước D3 |
| R-10 | Single host mất dữ liệu | Thấp | Cao | Backup/restore drill trước pilot; không HA/SLA phải nói rõ |

> **S0/S1** theo `docs/03-verification-demo.md`: S0 là lỗi an toàn/invariant
> (double reservation, stale release, Start không phép); S1 là lỗi luồng P0/
> recovery. Cả hai đều chặn release.

### 6.2 Demo go/no-go

**Chỉ GO khi tất cả đều đúng:**

- [ ] Release APK build bằng hai URL HTTPS ổn định; `apksigner` + SHA-256; không
      loopback/Quick Tunnel/demo password/`ToiDemoActivity`.
- [ ] Fresh install: register/login/refresh/logout; pending Driver bị 403.
- [ ] Admin duyệt/disable có danh sách + audit, không query DB thủ công.
- [ ] Hai điện thoại, không USB/adb: login → GPS/OSM → quote/promo → create →
      offer/accept → arrive → PIN → start → chat → complete → receipt/rating →
      membership → earnings.
- [ ] SSE reconnect sau tắt/mở mạng; chat không trùng; receipt cash không nói
      “đã thu” khi chưa xác nhận.
- [ ] Không còn P0/P1 defect mở; có video/log/URL/trip id; fallback video/API sẵn.
- [ ] Rehearsal hai lần từ clean reset; offer TTL 300 giây; driver seed AVAILABLE.

**Kết luận hiện tại: NO-GO.** Thiếu P0-2, P0-3, P0-1 release receipt, P0-6
danh sách/audit, P0-4 nhãn cash.

### 6.3 Commercial go/no-go

**Chỉ GO khi tất cả đều đúng:**

- [ ] Production Identity/credential, key rotation/JWKS, MFA, admin RBAC/audit.
- [ ] Payment thật **hoặc** chính sách cash-only rõ với mark PAID/đối soát/refund.
- [ ] KYC, payout, ledger, thuế, chargeback; quyết định provider và chi phí.
- [ ] Push/call production: FCM backend-origin, deep link, masked number, fallback.
- [ ] Schedule/multi-stop/SOS nếu nằm trong cam kết sản phẩm.
- [ ] CI xanh + branch protection; production signing/Play; release rollback.
- [ ] HA/backup/restore drill/load test/security review/privacy/legal; SLA/support.
- [ ] Không còn S0/S1; incident runbook và người trực.

**Kết luận hiện tại: NO-GO cho thương mại.** Đây là pilot demo, chưa phải sản
phẩm vận hành; thiếu payment thật/KYC/payout/HA/CI.

---

## 7. Nguồn và ghi chú hợp nhất

| Nguồn | Dùng cho | Ghi chú |
|---|---|---|
| Mục 2 của tài liệu này | P0/P1/P2, estimate, acceptance | `PILOT-BACKLOG.md` cũ đã gộp vào đây; bản gốc còn trong Git history |
| `docs/DECISION-LOG.md` | DEC chính thức | Không thay thế evidence |
| GitHub Release `v1.1.0` + Git history | Baseline v1.1.0; reservation/OCC/replay | File cũ đã xóa khỏi repo, vẫn còn trên GitHub Releases và Git history |
| `docs/06-architecture-and-technology.md`, `docs/07-product-features-and-flows.md` | Kiến trúc, trạng thái code, gap, quote/membership/chat/SSE | Ưu tiên code khi lệch |
| `scripts/e2e/README.md`, `scripts/demo/README-driver-bot.md`, `docs/08-operations-testing-and-release.md` | Điều kiện chạy E2E/bot, exit demo, deploy/release | Chưa có receipt deploy; deploy mới validate config |

**Ghi chú cuối:** các con số 802/802, 197/197, 6/6, 1.168/1.177, 109/109 và
1.274 test là **baseline/artifact đã ghi nhận**, không phải rerun của cây
post-05D. Muốn đổi trạng thái bất kỳ mục nào trong tài liệu này, phải bổ sung receipt
mới tại đúng head và đúng tầng kiểm thử; không suy diễn từ test file hoặc từ
việc “đọc thấy code”.
