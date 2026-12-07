# TỚI v1.3.1-demo

Bản demo môn Mobile, bổ sung multi-stop, đặt lịch, offer khi app nền và các tiện ích rider.

## APK

- File: `TOI-1.3.1-demo.apk` (42.7 MB, đã ký)
- Package: `dev.ridehailing.mobile.qa`
- Version: `1.3.1-qa-local` (versionCode 4)
- Endpoint nhúng: `https://vids-thing-micro-returns.trycloudflare.com` (quick tunnel, sẽ chết khi restart)
- SHA-256: `1a9f1f565f2fa065ec75787d2aa222ccb986958fa5e9cad77c8978eeeb7e0427`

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
- Emulator: kiểm tra sau khi cài (xem checklist trong runbook).

## Giới hạn

- Tunnel quick là tạm thời; đổi URL phải build lại.
- Gọi điện là hotline qua dialer, không phải VoIP che số.
- Chưa test 2 điện thoại thật; chưa có CI/connected test.
- Payment simulator; tiền mặt chưa có bước xác nhận thu.
