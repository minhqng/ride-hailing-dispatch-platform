# TỚI v1.3.1-demo

Bản demo môn Mobile, bổ sung multi-stop, đặt lịch, offer khi app nền và các tiện ích rider.

## APK

- File: `TOI-1.3.1-demo.apk` (42.7 MB, đã ký)
- Package: `dev.ridehailing.mobile.qa`
- Version: `1.3.1-qa-local` (versionCode 4)
- Endpoint nhúng: `https://studio-tag-procedure-firewire.trycloudflare.com` (quick tunnel, sẽ chết khi restart)
- SHA-256: `40a65fddf06b59a996d251d84a89f2b5e4ebb092bf8f0bbbde5d46640d225a0f`

## Mới trong bản này

- **Nhiều điểm dừng**: thêm 1 điểm dừng khi đặt xe; quote/create gửi `stops`; giá tính theo toàn tuyến; active trip hiển thị điểm dừng.
- **Đặt lịch**: chọn Bây giờ / 15 / 30 / 60 phút; lưu server-side `POST /rides/scheduled`; worker đến giờ tự tạo chuyến + matching; danh sách "Chuyến đã lên lịch" + huỷ.
- **Offer khi app nền**: notification độ ưu tiên cao, bấm mở đúng chuyến, chống trùng theo trip id; poll 5s khi AVAILABLE/RESERVED.
- **Mã ưu đãi** trong đặt xe (TOI20, XEMAY15) kèm dòng giảm giá.
- **Điểm đến gần đây** (5 điểm, lưu local).
- **Gọi tổng đài TỚI** qua dialer (`ACTION_DIAL`), không lộ số hai bên.
- **Màn "Về TỚI"** trong tài khoản rider/driver.
- **Driver home redesign**: map full-screen, header avatar/tên/biển số, pill Trực tuyến, card thu nhập hôm nay, nút Bắt đầu/Tạm dừng nhận chuyến, quick actions.

## Đã xác minh

- Backend: quote 1 điểm dừng **8.283 km / 152.994 đ** (không dừng 3.278 km / 70.286 đ); create + active trả `stops`.
- Backend: `POST /rides/scheduled` 201 → worker chuyển `DISPATCHED` → tạo trip `MATCHING`.
- Android: `assembleQaRelease` OK; `:app:testDebugUnitTest` + `:presentation:testDebugUnitTest` **PASS**.
- **Sandbox nội bộ 1.3.4:** cổng thanh toán giả lập trong Trip service (`POST/GET /rides/{id}/sandbox-payment`, trang checkout HTML, `POST /sandbox/ipn` ký HMAC-SHA256, idempotent, chữ ký sai 400). Hoá đơn hiển thị **Đã thanh toán online** / **Trực tuyến (Sandbox)**; tài xế không còn nút “Đã thu tiền mặt” trên chuyến đã trả online. Gateway mở `/sandbox/*` và forward Host gốc. Đã kiểm chứng: API E2E + ảnh hoá đơn trên tablet (`sb-receipt.png`).
- **Polish 1.3.3:** backend tự dựng lại GEO `driver:candidates` từ PostgreSQL sau khi Redis mất dữ liệu (đã kiểm chứng 2 lần: xoá key + restart container, app tắt vẫn hồi phục); driver Home tự mở chuyến đang giữ (không còn kẹt ở màn hình chính sau khi accept); offer hiện địa chỉ đón/trả thật; hạn ưu đãi/PIN hiển thị giờ máy. E2E lại trên 2 tablet: đặt → nhận → PIN → hoàn thành → **Đã thu tiền mặt** → hoá đơn rider "Đã thu tiền mặt".
- **Polish 1.3.2:** header tài xế hiện tên/biển số (`GET /driver/profile`), xác nhận **Đã thu tiền mặt**, rider ETA "Tài xế còn ~N phút", CTA khôi phục phiên chia sẻ vị trí, offer/pickup UI polish. Unit test data/presentation/app pass; backend 295 test pass.
- **2 tablet thật 2026-12-08 (vòng 2):** màn chờ **Đang tìm tài xế 00:03 → 00:09** rồi driver nhận offer; driver thấy banner **"Sau 330 m, rẽ phải · Còn 11,8 km · 32 phút"** + nút loa; heartbeat giữ vị trí tài xế tươi (age 8s).
- **2 tablet thật (Galaxy Tab A9 Wi-Fi) 2026-12-08:** rider đặt Hồ Tây → driver nhận offer trên máy 2 → Nhận chuyến → PIN `269 969` → hoàn thành; rider thấy lịch sử **Đã hoàn thành 127.654đ**, driver thấy **94.558đ net / 1 chuyến**. Tablet Wi-Fi không GPS nên dùng test provider qua adb; máy có GPS thật không cần bước này.
- Emulator 2026-12-08: **offer khi app nền** — tắt màn hình/Home, rider tạo chuyến, notification "Chuyến mới" hiện, bấm mở đúng màn nhận chuyến. Thu nhập hôm nay hiển thị **net 62.476đ**. Đặt lịch 15 phút hiện dialog "Đã lên lịch lúc 04:51" + mã lịch; promo card nhập mã hiển thị; chip "Gần đây" chọn lại Hồ Tây; card "Điểm dừng" + nút thêm; bản đồ + GPS OK; lỗi parse danh sách lịch đã sửa.

## Giới hạn

- Tunnel quick là tạm thời; đổi URL phải build lại.
- Gọi điện là hotline qua dialer, không phải VoIP che số.
- Chưa test 2 điện thoại thật; chưa có CI/connected test.
- Payment simulator; tiền mặt chưa có bước xác nhận thu.
