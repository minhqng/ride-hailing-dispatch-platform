# TỚI v1.2.1-pilot

Bản này **giống hệt** v1.2.0-pilot về code. Khác duy nhất: APK được build lại
với endpoint gateway/identity mới, vì tunnel cũ (`eau-member-inbox-jeans`)
đã chết.

## Endpoint trong APK

- Gateway + Identity: `https://yea-fighter-follows-newest.trycloudflare.com`

Đây là **quick tunnel** của Cloudflare: URL sẽ đổi mỗi lần khởi động lại
`cloudflared`, không có uptime guarantee. Nếu app báo lỗi mạng, kiểm tra tunnel
trước rồi build lại APK:

```powershell
./gradlew :app:assembleRelease `
  -PgatewayBaseUrl=https://<tunnel-moi>/ `
  -PidentityBaseUrl=https://<tunnel-moi>/
```

Muốn hết phụ thuộc tunnel: dùng named Cloudflare Tunnel + domain riêng, hoặc
Tailscale Funnel, hoặc thêm màn hình nhập server URL trong app.

## Nội dung (kế thừa từ v1.2.0-pilot)

- Auth production: register/login/refresh rotation/logout, driver approval gate,
  lockout, token storage.
- Pricing P1/P2 `p1-v1`: route Valhalla, quote-v2 lock, promo, surge, VAT,
  commission, receipt/earnings breakdown.
- Membership BRONZE/SILVER/GOLD/PLATINUM, rolling 30 ngày, giảm 3/5/8%, progress.
- Trip chat cơ bản + read receipt/unread + idempotent client message id.
- Bản đồ thật: GPS pickup, Nominatim search, OpenFreeMap, Valhalla route,
  driver dot, auto-refresh, UI overhaul theo phong cách TỚI cũ.
- Driver profile/location endpoint, approval enforcement, Redis GEO re-projection.
- E2E tooling: `scripts/e2e/toi_pilot_e2e.py`,
  `scripts/demo/driver_bot.py` (normal + rescue).

## Đã xác minh trong chu kỳ này

- API E2E: **56/56 PASS** trên integration stack thật (local gateway).
- Driver bot normal mode: **PASS** nhiều lần (offer → accept → arrive → PIN →
  start → movement → complete → receipt).
- Rider active trip UI: driver card, stepper, route/stops, payment, receipt.
- APK release: signed; BuildConfig release xác nhận đúng base URL mới.
- Tunnel: `/health/live` và `/health/ready` trả 200 qua tunnel mới.

## Giới hạn đã biết

- **Chưa chạy full two-device no-adb E2E** trên APK này.
- Rescue/replacement transport vẫn default-deny, chưa bật trong stack đang chạy.
- Cash/manual payment confirm và admin mark-PAID chưa có.
- Call driver, đặt xe hẹn giờ, multi-stop, saved places, KYC upload, payout,
  notification center, push/HyperIsland đầy đủ: post-pilot.
- Payment là simulator; không có acquiring/refund/KYC thật.
- Driver app GoOnline cần GPS tươi hoặc mock location; chỉ một client Driver
  online tại một thời điểm (bot và app không chạy song song).

## APK

- Asset: `toi-v1.2.1-pilot.apk` (signed release, 57.8 MB)
- SHA-256: `7fc9245292481254ea2cf635cd2339f4d2d085fbdf40e112a2d59d534f4197ea`
- Keystore giữ ngoài repo.

## Docs

`docs/06-architecture-and-technology.md`,
`docs/07-product-features-and-flows.md`,
`docs/08-operations-testing-and-release.md`,
`docs/09-status-roadmap-and-decisions.md`.
