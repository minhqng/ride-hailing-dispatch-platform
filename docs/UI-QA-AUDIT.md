# UI / visual consistency audit — TỚI v2 production screens

- **Mode:** read-only source audit. No edits, builds, Docker, adb or commits.
- **Snapshot:** worktree `main` at `130acb9` + uncommitted UI work, 2026-11-27 08:15.
  Sibling agents were still editing presentation files, so line numbers may shift;
  function names are given as anchors.
- **References:** `presentation/toi/**` (old TỚI demo, debug-only) and the target
  palette: sand/cream, navy ink, coral/orange, teal, rounded cards, map-first, no fake data.
- **Surfaces audited (15):** rider home, booking, rider active trip, rider history,
  promotions, rider account, login, register, chat, driver home, driver offer,
  driver trip, driver trips, driver income, driver account + the shared nav shell.
- **Limitation:** no device/emulator pass; contrast, touch-target and TalkBack findings
  are derived from source dimensions and semantics, not measured.

## Verdict: **NO-GO** for the demo until all P0 items are fixed.

**Counts: P0 = 5 · P1 = 12 · P2 = 10 (27 findings).**

## P0 — must fix before demo

| ID | Surface | File:line | Finding | Exact fix |
|---|---|---|---|---|
| P0-1 | Rider history | `rider/history/RiderTripHistoryViewModel.kt:124,129,494-495`; rendered `RiderTripHistoryScreen.kt:219-243` | Every successful load shows the English banner “Showing your most recent rides from the server…”. The Empty state is also English (“No rides are available…”), and error/pagination strings are English (`:114,142,168,194,259,383,444`). | Translate the notice, both Empty messages, all error fallbacks and `HISTORY_LIMIT_NOTICE`; keep server text only when it is user-safe. Add a copy test that rejects ASCII sentences in vi-VN screens. |
| P0-2 | Driver active trip | `driver/trip/DriverTripScreen.kt:633-635`; `driver/trip/DriverTripPresentation.kt:37-38,45,53,65,72,79`; `toi/ToiTripFormat.kt:28-30` | The live pill and both stop rows print six-decimal raw coordinates (`21.028511, 105.834160`) for pickup/dropoff. | Reverse-geocode trip points (same seam as `RiderActiveTripPlaceLabels`) and render a human label or “Đang cập nhật”. Never pass `coordinateLabel` to chrome. |
| P0-3 | Driver active trip | `driver/trip/DriverTripScreen.kt:223,229,235,306-323,413` | English loading and tracking copy (“Starting ride.”, “Tracking: Recovery Required”, “Starting foreground location tracking.”) plus a raw `Last confirmed Trip … (version N)` string. | Replace with Vietnamese: “Đang bắt đầu chuyến…”, “Đang hoàn thành…”, “Đang báo không thể đón…”, “Theo dõi: Đang bật/Đang khởi động/Đang dừng/Cần khôi phục/Lỗi”; hide `statusVersion`; use “Mã chuyến”. |
| P0-4 | Driver offer | `driver/offer/DriverOfferScreen.kt:855`; `navigation/DriverGraph.kt:144-154` | Detail screen has no back arrow and no `BackHandler`; after Accept it says “Quay lại Bảng điều khiển” but renders no control. The no-offer empty state also has no exit. | Add a visible back chip and `onNavigateBack`; auto-pop or show “Về trang chủ” after `Confirmed`/`Acknowledged`; add a home action to the empty state. |
| P0-5 | Rider booking | `rider/booking/MapFirstBookingForm.kt:165,168,760`; labels cleared at `rider/booking/RiderBookingViewModel.kt:493,510` | Normal map-tap booking shows raw coordinates in the route summary and pickup card, because tap selection sets `label=null` and the UI falls back to `MapCoordinates.formatPoint` (6 decimals). | Resolve a place label for every map tap before committing (or show “Đang xác định địa chỉ…” until resolved). Keep raw coordinates only inside the explicit manual-entry fields. |

## P1 — fix before pilot / high visual or UX impact

| ID | Surface | File:line | Finding | Exact fix |
|---|---|---|---|---|
| P1-1 | Driver home, offer, booking | `driver/home/DriverHomeViewModel.kt:883,888,1144-1158`; rendered `DriverHomeScreen.kt:601-602`; `driver/offer/DriverOfferViewModel.kt:247`; `rider/booking/RiderBookingViewModel.kt:580` | Error cards and fallbacks are English (“Online dispatch confirmed…”, “Failed to load driver offer.”, “Device returned an invalid fix.”). | Translate every user-visible ViewModel message; keep raw diagnostics in logs only. |
| P1-2 | Booking success | `rider/booking/RiderBookingScreen.kt:326,331` | Created screen prints the raw server enum (`MATCHING`) and unformatted money (`45000 VND`). | Map the state through the shared status label and render money with `formatQuoteMoney`/`ToiTripFormat.fare`. |
| P1-3 | 9 files | 44 hits of “máy chủ”, e.g. `MapFirstBookingForm.kt:876,1069`; `DriverOfferScreen.kt:310,690,811`; `DriverTripsScreen.kt:371,382`; `DriverIncomeScreen.kt:432,540`; `RiderPromotionsScreen.kt:104`; `RiderAccountScreen.kt:510`; `RiderMembershipSection.kt:50` | Internal “server” wording is user-facing and appears on almost every tab. | Replace with “TỚI”/“hệ thống”, or drop the clause (“Giá và thời gian đón sẽ được cập nhật”). |
| P1-4 | Palette | `designsystem/theme/Color.kt:13,32`; `auth/AuthChrome.kt:79`; `rider/booking/RiderBookingScreen.kt:506`; `driver/income/DriverIncomeScreen.kt:95`; `toi/ToiBrand.kt:36` | Three oranges (`#FF5A36`, `#C63C1B`, `#C2410C`), two teals (`#0B7A6F`, `#0E8F82`); `ToiBrand.Teal` is an alias for coral, so “teal” accents on promotions/account/history/offer/trip render coral. | One coral fill + `BrandCoralInk` for small text, one `BrandTeal`, one amber; delete the screen-local oranges/teals. Re-run `ProductionToiPaletteTest`. |
| P1-5 | Rider + driver account | `navigation/RiderGraph.kt:155`; `navigation/DriverGraph.kt:138`; `rider/account/RiderAccountFormatting.kt:10`; `driver/account/DriverAccountScreen.kt:205-218,664` | Both account tabs always show “Tài khoản TỚI”/“Đang cập nhật” and the “T” avatar; vehicle, plate, documents and payout account are hardcoded placeholders even though the session/profile API now exists. | Pass the real display name from the auth session; pass the existing `DriverProfileSnapshot` into the driver hero and vehicle/plate rows; show “Đang cập nhật” only for genuinely missing fields. |
| P1-6 | Rider account | `rider/account/RiderAccountScreen.kt:160,357,406` | When `RiderHomeUiState` is Loading/Error the screen still asserts “Phiên đang mở”. | Add Loading/Error branches; never claim an open session without `Content`. |
| P1-7 | Driver income | `driver/income/DriverIncomeScreen.kt:320,689,704,707` | Header promises “rút tiền” and the hero renders a permanently disabled “Rút tiền” button (“sắp hỗ trợ”). This is a dead primary CTA in a production tab. | Implement the payout flow or remove the button and “và rút tiền” from the header until supported. |
| P1-8 | Driver home | `driver/home/DriverHomeScreen.kt:612,910-968` | “Chuyến mời hiện tại” + “Xem chuyến mời” are always shown even when no offer exists; the button opens an empty offer screen. | Gate the card on a real current-offer state; otherwise render a non-clickable “Chưa có chuyến mời” card. |
| P1-9 | Shared chrome | `toi/ToiTripChrome.kt:63,441`; `driver/home/DriverHomeScreen.kt:381`; `driver/offer/DriverOfferScreen.kt:632`; `rider/home/RiderHomeScreen.kt:1067-1094` | Touch targets below 48dp: trip back 44dp, contact pill 38dp, driver recenter 46dp, offer refresh 42dp, home sheet actions ~38dp. | Enforce `heightIn(min = 48.dp)`/`size(48.dp)` on every clickable surface and verify with the existing spacing tests. |
| P1-10 | Rider home / booking / offer | `rider/home/RiderHomeScreen.kt:500-522`; `app/.../RideHailingNavHost.kt:223-225`; `driver/offer/DriverOfferScreen.kt:984-999` | Duplicate actions: home sheet repeats Trips/Account plus a manual refresh; Booking→Trip pushes without popping the terminal Created screen; offer has near-duplicate “Từ chối”/“Hết hạn ngay”. | Keep one path per destination (remove the home sheet row or the duplicated tabs), `popUpTo(RiderBooking)` when entering the active trip, and merge reject/expire into one action with a reason menu. |
| P1-11 | Booking | `rider/booking/MapFirstBookingForm.kt:1288,1324,1389` | “Nhập tọa độ thủ công” is a prominent consumer affordance; a production rider is invited to type latitude/longitude. | Keep manual entry only for map-unavailable/debug builds, behind a “Không chọn được trên bản đồ?” disclosure. |
| P1-12 | Driver income | `driver/income/DriverIncomeScreen.kt:289-305` | This root tab renders a Back arrow; the other four tabs do not. | Hide Back for root tabs; keep it only for detail destinations. |

## P2 — polish / consistency debt

| ID | File:line | Finding | Fix |
|---|---|---|---|
| P2-1 | `designsystem/components/PrimaryButton.kt:41` | Screen readers hear English `"In progress"`. | `stateDescription = "Đang xử lý"`. |
| P2-2 | `navigation/production/ProductionBottomBar.kt:117,157` | Icon contentDescription duplicates the visible label for every tab/center action. | `contentDescription = null` on decorative icons; let the text label speak. |
| P2-3 | `rider/history/RiderTripHistoryFormatting.kt:31,39`; `rider/home/RiderHomeScreen.kt:1150`; `rider/activetrip/RiderActiveTripMapper.kt:91-92` | Unknown enums leak verbatim (`state`, `serviceTier`, `Đang cập nhật (MATCHING)`, `"${snapshot.state}"`). | Always map to a Vietnamese label; unknown → “Đang cập nhật”. |
| P2-4 | `rider/booking/MapFirstBookingForm.kt:1083,1165` | Fare breakdown shows “Surge” and “Mã lỗi: PROMO_INVALID”. | “Phụ phí cao điểm” and hide the raw code from riders. |
| P2-5 | `rider/membership/RiderMembershipFormatting.kt:13` | “Ưu đãi thử nghiệm” exposes an experiment label in the account tab. | “Ưu đãi đặc biệt” or hide for non-demo builds. |
| P2-6 | `navigation/RiderGraph.kt:184`; `navigation/DriverGraph.kt:151,166,184,195` | Dev placeholders remain composed (`Trip Chat: <id>`, `Driver Offer: <id>`, `Trip Detail: <id>`). | Remove or route to a branded “Không tìm thấy” screen; delete the unused `TripDetail`. |
| P2-7 | `driver/income/DriverIncomeScreen.kt:331-352`; `driver/home/DriverHomeScreen.kt:625-630` | Income rating chip is permanently “—”; “Khôi phục phiên” can be disabled with no inline reason. | Hide the rating chip until a real rating exists; add the blocker reason next to the disabled button. |
| P2-8 | `driver/trips/DriverTripsScreen.kt:371-383,1106-1110`; `rider/promotions/RiderPromotionsScreen.kt:55-109` | Trips tab is only a daily aggregate (no per-trip rows); Promotions is only an explainer with no offer list. Both are honest but visibly thin versus the old TỚI reference. | Add an explicit “Chưa có danh sách chuyến” empty state with the backend limitation; treat promotions as an empty state, not a full-height explainer. |
| P2-9 | `driver/offer/DriverOfferScreen.kt:680,1034,1107,1133`; `rider/booking/RiderBookingScreen.kt:405-449`; `rider/booking/MapFirstBookingForm.kt:1537-1570` | Literal type sizes (34sp/13sp) bypass the type scale; the wordmark is re-implemented three ways (navy “t” square vs `ToiLogoMark`). | Use `MaterialTheme.typography` and one `ToiWordmark`/`ToiLogoMark` everywhere. |
| P2-10 | `driver/home/DriverHomeScreen.kt` (sheet) vs old `toi/ToiDriverHomeScreen.kt:253-271` | Driver home lost the old “Thu nhập hôm nay / Chuyến đã chạy / Đánh giá” metrics. | Add a compact 3-metric row fed by the existing earnings state. |

## Functional UX regressions visible in code

- **Stale active-trip card on rider home:** the `RESUMED` effect only re-reads the device
  location (`RiderHomeScreen.kt:151-153` → `RefreshLocation`), not the trip snapshot. Only
  the manual “Làm mới” row reloads rider state (`RiderHomeScreen.kt:501-507`), so a rider
  sitting on Home can see an outdated trip status. Poll the active-trip snapshot or refresh
  it on resume; keep the manual row only as a fallback. Driver trips has only a manual
  `Refresh` (`DriverTripsScreen.kt:275,468`); active trip (3s), chat (2s), income (15s) and
  membership (30s) are already automatic.
- **Back stack:** Booking → Created → Trip leaves Created underneath; Back returns to a
  terminal “Đã tạo chuyến” screen instead of Home.
- **Primary action gating:** Driver Trip correctly disables Start until PIN/payment, with a
  reason; Driver Income’s disabled withdraw and Driver Home’s disabled recover do not meet
  the same bar.
- **No fake data found in production screens:** fares/ETA only from quotes; home uses
  “Chọn/Tính giá sau”; driver offer/income/trips render explicit placeholders; no fake
  plate, rating, promo or driver count. The fake names/plates in `toi/**` are debug-only and
  correctly isolated behind `ToiDemoActivity`.

## Old-UI parity gaps

1. Driver home lost the daily metrics and greeting from the old TỚI demo.
2. Driver income lost its working (demo) withdraw action but kept the CTA.
3. Promotions tab no longer shows an offer card; it is an explainer.
4. Driver trips tab cannot show individual trips (backend only exposes daily aggregates).
5. Call is disabled on both rider and driver trip cards (“Chưa hỗ trợ gọi”); the old card
   offered call. Acceptable only while the label and disabled state are explicit.

## What already meets the target

- Map-first layout on home, booking, rider trip, driver home, offer and driver trip; map
  attribution preserved; no fake nearby-driver pins in production.
- Structural palette is consistent: sand page, white rounded cards (16–28dp), navy ink,
  coral action; no dark mode claim.
- Loading/error/empty states exist on all data screens except rider account (P1-6).
- Auth/Register are complete: IME-safe, password reveal, pending-approval state, legal copy.
- Chat has loading/error/empty/closed states, read receipts, composer limit and IME padding.

## GO / NO-GO checklist

| Gate | Status |
|---|---|
| No English user-facing copy | **NO** — P0-1, P0-3, P1-1 |
| No raw coordinates or raw enums | **NO** — P0-2, P0-5, P1-2 |
| Every detail screen has a visible exit | **NO** — P0-4 |
| No dead primary CTA | **NO** — P1-7 |
| One coral + one teal token | **NO** — P1-4 |
| Identity/profile wired in both accounts | **NO** — P1-5 |
| Touch targets ≥48dp | **NO** — P1-9 |
| No “máy chủ/backend/authority” copy | **NO** — P1-3 |
| No fake fare/ETA/rating/plate/promo | **YES** |
| Loading/error/empty on data screens | **NO** — P1-6 |
| Auto-refresh for live trip/chat/income/membership | **YES** |

**Decision:** NO-GO. Re-audit after P0-1…P0-5 and P1-1…P1-5; P1-6…P1-12 and P2 may ship
with an explicit backlog entry.
