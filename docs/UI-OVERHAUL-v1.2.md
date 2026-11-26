# UI overhaul v1.2 - navy/teal product shell

> **SUPERSEDED (2026-11-27).** This document describes the rejected navy/teal
> v1 shell and its in-progress restyle. The delivered TỚI v2 direction is
> coral/ink/cream with 16 rider+driver demo screens, a Dynamic Island-style
> trip pill, and a backend demo mode. Keep this file for history; do not use it
> as the current design source. See `DEMO-READINESS-2026-11-26.md`,
> `TOI-BACKEND-MODE.md` and `AUDIT-2026-11-27.md`.

Status: historical - replaced by TỚI v2.

This branch changes presentation only. Domain/data/backend contracts, navigation
graphs and business state machines stay untouched.

## Direction

Modern Vietnamese ride-hailing product: deep navy for trust and authority,
teal for motion and confirmation, generous 24dp cards, a compact but confident
type scale, and a map-first hierarchy. Rider and driver surfaces share the same
tokens and components.

## Tokens (implemented)

- `designsystem/theme/Color.kt` - full light/dark M3 roles plus semantic
  `StatusSuccess/Warning/Error/Neutral/Info` and their containers. Brand:
  `BrandNavy #0B3B66`, `BrandTeal #0E8F82`, `BrandSand #F4F7FB`.
- `designsystem/theme/Typography.kt` - display/headline/title/body/label scale;
  headings bold with negative tracking, body 14sp for dense trip facts.
- `designsystem/theme/Shapes.kt` - `AppShapes` (8/12/16/24/32), `PillShape`,
  `CardShape` (24dp), `ActionShape` (18dp).
- `designsystem/tokens/Spacing.kt` - 4/8/16/24/32/48 plus
  `screenHorizontal=20`, `cardPadding=20`, `actionBar=96`.
- `RideHailingTheme` wires color + type + shapes.

## Shared components (implemented)

`ScreenHeader`, `SectionCard`, `InfoRow`, `RouteStops`, `ActionBar`,
`MetricTile`, `InitialsAvatar`, `StateBadge`, restyled `PrimaryButton` (56dp),
`SecondaryButton` (tonal outline, 56dp), `StatusChip` (pill + dot),
`ErrorState`, `EmptyState`, `ConflictStateView`, `LoadingState`,
`OfflineBanner`, `CheckingStatusIndicator`, `AppScaffold` (product background).

Use these instead of raw `Card`, `OutlinedTextField` headers and ad-hoc
`Text` blocks. Raw Material3 is allowed only for fields, dialogs and the map.

## Copy rules

- All user-facing copy is Vietnamese. Identifiers become `Mã chuyến`,
  `Mã tài xế`, `Giá cước`; do not show raw enum names or English dev-shell
  labels (`Auth Shell`, `Rider Shell`, `Rider Home`, `Driver Dashboard`,
  `Driver Authority`, `Telemetry Upload Health`, `Upload Seam`).
- Technical diagnostics remain available but move into a subdued
  `SectionCard(title = "Chi tiết kỹ thuật")`; keep the facts.
- Keep money formatting `185000 VND` unless the screen already localizes it.
- Status language:
  - MATCHING -> "Đang tìm tài xế"; ASSIGNED -> "Đã tìm thấy tài xế";
    ACCEPTED -> "Tài xế đã nhận chuyến"; READY/READY_TO_START -> "Sẵn sàng khởi hành";
    IN_PROGRESS -> "Đang di chuyển"; COMPLETED -> "Đã hoàn thành";
    CANCELLED -> "Đã huỷ"; RECOVERING -> "Đang khôi phục";
    UNKNOWN -> "Chưa rõ kết quả"; EXPIRED -> "Đã hết hạn";
    SUPERSEDED/RELEASED -> "Chuyến đã được chuyển cho tài xế khác".
  - Driver status: AVAILABLE -> "Đang trực tuyến"; OFFLINE -> "Đang ngoại tuyến";
    RESERVED -> "Đã giữ chuyến"; ON_TRIP -> "Đang chở khách".
- Common actions: "Đặt xe", "Xem chuyến đi", "Huỷ chuyến", "Giữ chuyến",
  "Làm mới", "Thử lại", "Đăng xuất", "Nhận chuyến", "Từ chối",
  "Bắt đầu chuyến", "Hoàn thành chuyến", "Xác nhận", "Huỷ".
- Error/loading copy stays honest: "Đang tải…", "Không có kết nối mạng.",
  "Không thể tải…", "Thử lại".

## Layout rules per surface

- Auth: brand lockup, eyebrow "Ride Hailing", title "Đăng nhập", card form,
  sticky IME-aware submit.
- Rider home: greeting header, active-trip hero card or empty-state card,
  primary "Đặt xe", secondary "Lịch sử chuyến đi", subdued "Đăng xuất".
- Booking: full-bleed map, floating route card, sheet with pickup/dropoff,
  fare/summary, sticky "Đặt xe". Keep the manual coordinate fallback.
- Active trip: status hero (teal/navy gradient), route card, driver card with
  initials, progress stepper, sticky cancel/refresh actions.
- History: title + refresh, timeline cards with status pill and fare.
- Driver home: online/offline hero with large toggle, status chips, current
  offer/trip cards, permissions card, diagnostics behind a card, sign out.
- Driver offer: full-screen offer card (route, fare, countdown), accept primary,
  reject/expire secondary.
- Driver trip: status hero, route + rider card, PIN card, tracking notice,
  sticky start/complete/unable actions.

## Hard constraints

- Preserve every `testTag`, 48dp touch target, heading/contentDescription
  semantics, live-region announcement, IME/back behavior, compact (320x480,
  640x240) and landscape layouts, map height clamp and retry paths.
- Do not edit ViewModels, UiState/UiAction, repositories, navigation graphs or
  backend code.
- Update only the test assertions in your own screen scope when copy changes.
  Cross-cutting tests (`PlatformNavigationBehaviorTest`,
  `W14VisualBaselineTest`) are owned by the integrator.

## Verification status (2026-11-26)

- `:presentation:compileDebugKotlin` and `:presentation:compileDebugAndroidTestKotlin` pass.
- Presentation JVM suite passes (466 tests), including contrast, spacing, mapper and
  pickup-verification unit tests.
- Full presentation connected suite reached **197/197** before the final copy
  sweep; after the sweep, every touched connected class passes (Booking, Driver
  Home, Driver Trip/Pickup PIN, Platform navigation, Login, Rider Home, Active
  Trip, History).
- App instrumentation passes **6/6** via `am instrument` (FGS/tracking).
- Remaining known flake: the two `RiderHomeWindowResizeTest` cases can fail when
  the full connected suite leaves a display-size override; they pass after a
  reboot or when run alone. This is an emulator test-isolation issue, not a
  product-code regression.
- Branch is not merged; v1.1.0 release remains unaffected.

## Ownership

- Integrator: theme, shared components, navigation/app shell, cross-cutting
  tests, connected verification.
- Rider worker: `auth/`, `rider/home`, `rider/booking`, `rider/activetrip`,
  `rider/history` and their tests.
- Driver worker: `driver/home`, `driver/offer`, `driver/trip`,
  `foundation` and their tests.
