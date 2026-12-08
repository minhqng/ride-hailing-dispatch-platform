# 13 - Slide & thuyết trình demo (môn Mobile)

> Dàn ý 8-10 slide, nói trong 7-8 phút + 3 phút Q&A. Ảnh dùng trong
> `C:\Users\leanh\toi-demo\*.png`. Xuất sang PowerPoint/Google Slides theo cấu
> trúc này; mỗi slide 4-6 bullet, không nhồi chữ.

## Slide 1 - Giới thiệu

**TỚI - ứng dụng gọi xe hai chiều cho Hà Nội**

- Một APK cho Rider và Driver.
- Android Compose + .NET 10 microservices.
- Pilot zero-cost: chạy trên một máy, thanh toán tiền mặt.
- Thành viên nhóm / môn học / ngày bảo vệ.

Ảnh: `phone1-home.png` hoặc `rider-new-12.png`.

## Slide 2 - Bài toán & mục tiêu

- Rider: đặt xe nhanh, thấy giá trước, theo dõi tài xế.
- Driver: nhận chuyến, chỉ đường, thu nhập rõ ràng.
- Ràng buộc môn học: demo được trên thiết bị thật, không dịch vụ trả phí.
- Phạm vi: Hà Nội, xe máy/ô tô, tiền mặt.

## Slide 3 - Kiến trúc

- Android: `:app` → `:presentation` → `:data` → `:domain`.
- Backend: Gateway, Identity, Driver, Trip, Matching, Payment, Notification.
- PostgreSQL mỗi service, Redis GEO, RabbitMQ outbox, Valhalla route.
- App chỉ gửi lệnh và hiển thị state; server giữ quyền quyết định.

Ảnh: sơ đồ trong `docs/06-architecture-and-technology.md`.

## Slide 4 - Luồng Rider

1. Đăng nhập → GPS/OSM.
2. Tìm điểm đến, chọn dịch vụ, mã ưu đãi.
3. Quote khoá giá 5 phút (Valhalla), tạo chuyến.
4. Theo dõi tài xế, PIN, chat.
5. Hoàn thành → hoá đơn, đánh giá, lịch sử.

Ảnh: `rider-new-08.png`, `wait-9s.png`, `e2e-rider-3.png`, `e2e-rider-4.png`.

## Slide 5 - Luồng Driver

1. Đăng nhập, được duyệt, bật nhận chuyến.
2. Offer tự hiện (kể cả app nền) + đếm ngược.
3. Chỉ đường tới điểm đón → PIN → bắt đầu.
4. Chỉ đường tới điểm trả, ETA/km còn lại, giọng nói.
5. Hoàn thành → thu nhập net.

Ảnh: `driver-new-05.png`, `driver-bg-03.png`, `guide-banner.png`, `e2e-driver-3.png`.

## Slide 6 - Điểm kỹ thuật nổi bật

- **Quote lock**: giá không đổi giữa preview và tạo chuyến.
- **Matching progressive**: 3 vòng bán kính, offer TTL, rescue.
- **PIN 6 số**: server-authoritative challenge.
- **Chat**: idempotent `clientMessageId`, read/unread.
- **Realtime**: SSE + polling fallback.
- **Heartbeat vị trí 20s**: tài xế đứng yên vẫn match được.

## Slide 7 - Demo live (5 phút)

| Bước | Ai | Thao tác |
|---|---|---|
| 1 | Rider | Đặt Hồ Tây, áp TOI20 |
| 2 | Rider | Chỉ màn "Đang tìm tài xế" + đồng hồ chờ |
| 3 | Driver | Offer hiện, nhận chuyến |
| 4 | Driver | Nghe "Sau 330 m, rẽ phải", xem ETA |
| 5 | Driver | PIN → bắt đầu → hoàn thành |
| 6 | Rider | Hoá đơn "Chờ thu tiền mặt" |

Fallback: video quay sẵn + driver bot.

## Slide 8 - Kết quả & kiểm thử

- 1.056 unit test presentation pass; backend Trip 267+ test.
- API E2E 56/56; bot E2E nhiều lần.
- E2E 2 tablet thật: rider đặt 127.654đ, driver nhận, PIN, hoàn thành.
- APK release + tag trên GitHub.

## Slide 9 - Hạn chế

- Chưa thanh toán thật, chưa KYC/payout.
- Chưa turn-by-turn đầy đủ như Grab (chưa reroute).
- FCM chưa hoàn chỉnh, phụ thuộc tunnel cho demo.
- Chưa có CI/connected test.

## Slide 10 - Hướng phát triển & Q&A

- Thanh toán ví/thẻ + đối soát.
- KYC, hợp đồng điện tử, hoá đơn.
- Named tunnel/domain, CI/CD.
- Mở rộng thành phố, heatmap, dispatch thông minh.

## Phụ lục - Câu hỏi thường gặp

| Câu hỏi | Trả lời ngắn |
|---|---|
| Vì sao chọn microservices? | Học cách tách quyền: Trip giữ state, Matching chọn tài xế, Driver giữ phiên |
| Offline thì sao? | App hiển thị cache + banner offline; lệnh cần mạng, timeout là UNKNOWN |
| Bảo mật thế nào? | JWT, refresh rotation, PIN server, rate limit; chi tiết `docs/11` |
| Khác gì đồ án thường? | Có matching thật, quote lock, state machine, E2E 2 thiết bị |
