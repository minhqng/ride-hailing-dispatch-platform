# TỚI v1.3.1-demo

Bản demo môn Mobile, bổ sung multi-stop, đặt lịch, offer khi app nền và các tiện ích rider.

## APK

- File: `TOI-1.3.1-demo.apk` (42.7 MB, đã ký)
- Package: `dev.ridehailing.mobile.qa`
- Version: `1.3.1-qa-local` (versionCode 4)
- Endpoint nhúng: `https://acquire-nat-highly-hoped.trycloudflare.com` (quick tunnel, sẽ chết khi restart)
- SHA-256: `46c9526b074e63c655fdbdbdcaec96805ba9e529a47a1db459ee0fad1950828d`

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
- Emulator 2026-12-08: **offer khi app nền** — tắt màn hình/Home, rider tạo chuyến, notification "Chuyến mới" hiện, bấm mở đúng màn nhận chuyến. Thu nhập hôm nay hiển thị **net 62.476đ**. Đặt lịch 15 phút hiện dialog "Đã lên lịch lúc 04:51" + mã lịch; promo card nhập mã hiển thị; chip "Gần đây" chọn lại Hồ Tây; card "Điểm dừng" + nút thêm; bản đồ + GPS OK; lỗi parse danh sách lịch đã sửa.

## Giới hạn

- Tunnel quick là tạm thời; đổi URL phải build lại.
- Gọi điện là hotline qua dialer, không phải VoIP che số.
- Chưa test 2 điện thoại thật; chưa có CI/connected test.
- Payment simulator; tiền mặt chưa có bước xác nhận thu.
