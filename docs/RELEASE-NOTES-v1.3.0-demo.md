# TỚI v1.3.0-demo

Bản demo hoàn chỉnh cho môn Mobile: một APK Rider + Driver, backend .NET thật,
chạy end-to-end trên emulator Android 36 qua Cloudflare tunnel.

## APK

- File: `TOI-1.3.0-demo.apk` (42.7 MB, đã ký)
- Package: `dev.ridehailing.mobile.qa` (bản QA, cài song song bản release)
- Version: `1.3.0-qa-local` (versionCode 3)
- Biến thể: `qaRelease` - R8 bật, không debug, không chứa demo password
- Signing: key demo `CN=TOI Demo, OU=Mobile Course` (giữ ngoài repo)
- SHA-256: `d4185dea798dc4fdd83b65682bc5d9a4712898def45115f8cd9e07c57f8df169`

## Có gì trong bản này

- **Core ride flow**: đặt xe → matching → offer → nhận → đến → PIN → bắt đầu →
  hoàn thành → receipt/earnings.
- **Offer discovery**: tài xế online tự thấy chuyến mới (banner + tự mở màn hình
  offer, đếm ngược), không cần bấm "Xem chuyến mời".
- **Chat trong chuyến** + account/profile + design system polish.
- **Reliability**: refresh token, phục hồi phiên tài xế, location, trip recovery.
- **Receipt trung thực**: chuyến tiền mặt hiện "Chờ thu tiền mặt", không còn
  "Đã thu" khi chưa xác nhận.
- **R8/optimization** bật cho qaRelease.

## Đã xác minh trên emulator (2026-12-07)

- Đăng nhập thật qua tunnel (gateway → identity), token production slice.
- Rider home: map OpenFreeMap, GPS, địa chỉ Hoàn Kiếm.
- Tìm điểm đến Nominatim ("Ho Tay" → Hồ Tây), quote Valhalla
  3.278 km / 84.343 đ (CAR, surge 1.2).
- Tạo chuyến: `169a5fcb-f3f1-4e99-bad1-bc1c8ce724ad`.
- Driver online → offer tự hiện → nhận chuyến → PIN 6 số → bắt đầu → hoàn thành.
- Màn hình kết thúc: "Chuyến đã hoàn tất", "Thanh toán: Chờ thu tiền mặt",
  cước 84.343 đ.
- Tab Thu nhập: 62.476 đ, 1 chuyến hoàn thành (đã trừ VAT + hoa hồng).

Ảnh chụp: `C:\Users\leanh\toi-demo\screen-01..30.png`.

## Giới hạn (nói khi bảo vệ)

- Payment là simulator; tiền mặt chưa có bước xác nhận thu.
- Endpoint nằm cứng trong APK (quick tunnel); tunnel đổi phải build lại.
- Chưa test 2 điện thoại thật; mới test 1 emulator + API driver bot.
- Chưa có CI/connected test; JVM unit test pass.
- Không phải sản phẩm thương mại: thiếu KYC, giấy phép, hóa đơn, payout.

## Chạy lại

Xem `docs/12-DEMO-RUNBOOK.md`.
