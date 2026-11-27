# TỚI — Kế hoạch dọn Git và tag pilot

> **Ngày:** 2026-11-27. **Chế độ:** chỉ đọc — tài liệu này **không** thực hiện
> commit, push, reset, clean hay tag. Một session khác đang build/test trong
> cùng worktree; mọi thao tác Git phải phối hợp, không chạy song song.

## 1. Ảnh chụp worktree

- Nhánh: `main`, HEAD `130acb9` (`chore(demo): allow a wider matching radius for
  real-GPS demos`).
- Worktree đang bẩn và **đang thay đổi trong lúc soạn tài liệu**. Lần chụp đầu
  (`git status --porcelain=v1 -uall`): **255 mục** (107 modified, 148
  untracked). Lần chụp lại ngay sau: **288 mục** (117 modified, 171 untracked),
  do session khác đang ghi thêm file Android. Không dùng con số nào như bất
  biến; phải chạy lại ngay trước khi stage.
- Phân bố lần chụp 288: Android 160, backend 102, docs 12 (11 tài liệu mới +
  `TRIP-REALTIME.md` sửa), scripts 6, deploy 5, root 3 (`.gitignore` và 2
  compose). Danh sách đầy đủ sinh bằng `git status --porcelain=v1 -uall`; mục 3
  là phân loại theo tính năng, không thay thế snapshot.
- Không có `pilot-2026-11-27` trong `git tag` (kiểm tra `git tag --list`).
- `.env`, `android/keystore.properties`, `android/app/google-services.json` và
  APK trong `android/app/build/` tồn tại trên máy nhưng **không** nằm trong
  `git ls-files`; đã kiểm `git check-ignore`. Chúng là file cục bộ.

**Nguyên tắc:** không `git add -A`, không `git add .`, không `git clean`, không
`git reset --hard` khi session khác đang chạy. Stage theo từng slice và kiểm tra
`git diff --cached` trước mỗi commit.

## 2. `.gitignore` hiện tại

Đã phủ:

| Nhóm | Pattern |
| --- | --- |
| Android build | `.gradle/`, `build/`, `.kotlin/`, `local.properties`, `*.apk`, `*.aab`, `*.ap_`, `*.dex` |
| Firebase client | `google-services.json` |
| IDE | `.idea/`, `*.iml` |
| Ký release | `*.jks`, `*.keystore`, `keystore.properties` |
| .NET | `bin/`, `obj/`, `TestResults/`, `*.user`, `*.suo`, `.vs/` |
| Env/secret | `.env`, `*.pfx` |
| Python/OS/log | `__pycache__/`, `*.pyc`, `.DS_Store`, `Thumbs.db`, `*.log`, `logs/` |

`deploy/prod/.gitignore` phủ thêm `.env.prod`, `*.crt`, `*.key`, `*.pem`,
`*.csr`, `*.srl`, `*.gz`, `*.dump`, `*.sql` **chỉ trong thư mục deploy**.

**Lỗ hổng cần bổ sung ở root trước khi stage:**

- `service-account*.json` (FCM service account)
- `access-token*` / `*-access-token*`
- `*.pem`, `*.key`, `*.crt` ngoài `deploy/prod`
- `cloudflared*.log`, `tunnel*.log` (đã phủ bởi `*.log`, nhưng nên có mục riêng
  để dễ audit)
- Ảnh/video chụp màn hình có token (không có pattern cố định; phải tự kiểm tra)

Không sửa `.gitignore` trong tài liệu này; đây là việc của một commit hygiene
riêng. Lưu ý: nhiều file `.log` trong `evidence/` **đã được track**; `*.log`
không làm chúng biến mất. Không `git rm` evidence nếu chưa có quyết định lưu
trữ.

## 3. Nhóm file theo tính năng

### 3.1. Auth

- Android data: `android/data/src/main/java/dev/ridehailing/mobile/data/auth/`
  (`AuthApi.kt`, `AuthSessionManager.kt`, `AuthTokenStore.kt`,
  `AuthorizationRefresher.kt`, `ProductionAuthRepository.kt`,
  `ProductionRequestCredentialProvider.kt`).
- Android domain/UI: `domain/auth/AuthRepository.kt`, `presentation/auth/*`,
  `presentation/auth/RegisterScreen.kt`, `navigation/AuthGraph.kt`,
  `NavRoutes.kt`, `RiderGraph.kt`, `DriverGraph.kt`.
- Wiring: `app/.../MainActivity.kt`, `RideHailingNavHost.kt`,
  `di/AppContainer.kt`, `data/di/DataModule.kt`.
- Backend Identity: `IdentityEndpoints.cs`, `IdentityProductionOptions.cs`,
  `IdentityDbContext.cs`, model snapshot, `Program.cs`,
  `Migrations/20261127120000_AccountApprovalAndProfile.cs`,
  `LoginAttemptLimiter.cs`, `Identity.Tests/IdentityApiTests.cs`.
- Gateway: phần `/auth` trong `Gateway/MobileAuthorityRoutes.cs`.

### 3.2. Pricing + membership

- Backend Trip: `Api/RideQuoteEndpoints.cs`, `Api/CreateRideEndpoints.cs`,
  `Api/MembershipEndpoints.cs`, `Api/RiderProductEndpoints.cs`,
  `Api/DriverEarningsEndpoints.cs`, `Application/CreateRide*.cs`,
  `Application/P0FarePolicy.cs`, `Application/RideQuotePolicy.cs`,
  `Application/QuoteLockPolicy.cs`, `Application/PricingOptions.cs`,
  `Application/PromoCatalog.cs`, `Application/TripPricingService.cs`,
  `Application/RouteMetrics*.cs`, `Application/ValhallaRouteClient.cs`,
  `Application/Membership*.cs`, `Domain/Pricing/*`, `Domain/Membership/*`,
  `Domain/FareSnapshot.cs`, persistence + migrations `AddPricingEngine`,
  `AddMembership`, `appsettings.json`, test pricing/membership.
- Android quote: `data/quote/*`, `domain/trip/RideQuote.kt`,
  `rider/booking/RiderBooking*`, `MapFirstBookingForm.kt`,
  `RiderPromotionsScreen.kt`.
- Android membership: `data/membership/*`, `domain/membership/*`,
  `presentation/rider/membership/*`.
- Receipt/history/earnings UI: `RiderTripHistory*`, `DriverHome*` (phần
  earnings), `DriverIncomeScreen` (đã track; chỉ stage nếu có sửa).
- Env: `compose.yaml`, `compose.integration.yaml` (phần `Pricing__*`,
  `Membership__*`), `Trip/Program.cs`, `TripDbContext*`.

### 3.3. Real location + UI truthful

- `presentation/rider/booking/location/RiderDeviceLocationProvider.kt`
- `presentation/rider/booking/search/NominatimRiderPlaceSearch.kt`
- `data/routing/*`, `domain/trip/TripRoute.kt`
- Booking/map/home/account/active-trip/history UI và test liên quan:
  `MapFirstBookingForm.kt`, `RiderBooking*`, `RideMap*`, `RiderHome*`,
  `RiderAccountScreen.kt`, `DriverAccountScreen.kt`, `DriverTrip*`,
  `DriverOfferFormatting.kt`, `DriverOfferTripDetails.kt`,
  `DriverIncomePresentation.kt`, `DriverTripPresentation.kt`,
  `ConflictStateView.kt`, `RiderActiveTrip*`, `RiderTripHistory*`,
  `RiderReceiptLabelsTest.kt`, `RiderBookingRealLocationTest.kt`,
  `NominatimRiderPlaceSearchTest.kt`.
- `presentation/toi/*` mới (`ToiTripChrome`, `ToiTripFormat`, ...): UI demo/toi;
  không nối vào graph release nếu không cần. Cân nhắc chuyển `src/debug` ở P2.
- Không có backend mới riêng cho slice này; dùng quote/route đã có.

### 3.4. Chat

- Backend: `Trip/Api/TripChatEndpoints.cs`, `Application/TripChatService.cs`,
  `Application/TripChatRateLimiter.cs`, `Domain/TripChat.cs`,
  `Infrastructure/Persistence/TripChatMessage.cs`, `TripChatRead.cs`,
  migrations `20261127140000_AddTripChat*`,
  `20261127150000_AddTripChatReceipts*`, test `Chat/*`,
  `Integration/TripChat*Tests.cs`.
- Android: `data/chat/*`, `domain/chat/*`, `presentation/chat/*`,
  test `data/chat/*`, `presentation/chat/*`.
- Nối UI: `RiderActiveTrip*`, `DriverTrip*`, `RiderGraph.kt`, `DriverGraph.kt`,
  `NavRoutes.kt`, `AppContainer.kt`, `DataModule.kt`.

### 3.5. Deploy

- `deploy/prod/compose.yaml`, `Caddyfile`, `.env.prod.example`, `.gitignore`,
  `README.md`.
- `scripts/deploy/install-oracle-free.sh`, `backup.sh`, `restore.sh`,
  `healthcheck.sh`, `mint-service-tokens.sh`.
- `scripts/demo/seed-driver-profile.ps1` (bootstrap demo; không chứa secret).
- `docs/DEPLOY-ZERO-COST.md`.

### 3.6. Release + docs

- `android/app/build.gradle.kts`, `android/keystore.properties.example`.
- `docs/RELEASE-BUILD.md`, `docs/E2E-PILOT-CHECKLIST.md`,
  `docs/PRICING-ENGINE.md`, `docs/MEMBERSHIP.md`, `docs/TRIP-CHAT.md`,
  `docs/SECURITY-AUDIT-2026-11-27.md`, `docs/DEPLOY-ZERO-COST.md`,
  `docs/TRIP-REALTIME.md`, `docs/SYSTEM-OVERVIEW.md`, `docs/PILOT-BACKLOG.md`,
  `docs/GITHUB-CLEANUP-PLAN.md`, `docs/PRE-DEMO-AUDIT.md`.
- Lưu ý: `SECURITY-AUDIT` đã lạc hậu ở mục lockout; `MEMBERSHIP`/`TRIP-EARNINGS`/
  `TRIP-QUOTE` ghi "Android chưa nối" trong khi code đã nối. Không sửa trong
  slice này nếu chưa có người review; ghi follow-up.
- `.gitignore` (commit hygiene; xem mục 2).
- `compose*.yaml` nếu thay đổi chỉ phục vụ release/demo, không phải pricing.

### 3.7. File dùng chung — phải stage theo hunk

Các file sau chứa thay đổi của nhiều slice; **không** stage nguyên file nếu muốn
commit sạch:

- `android/app/src/main/java/dev/ridehailing/mobile/di/AppContainer.kt`
- `android/data/src/main/java/dev/ridehailing/mobile/data/di/DataModule.kt`
- `android/app/src/main/java/dev/ridehailing/mobile/MainActivity.kt`
- `android/app/src/main/java/dev/ridehailing/mobile/navigation/RideHailingNavHost.kt`
- `backend/src/Services/Trip/Program.cs`
- `backend/src/Services/Identity/Program.cs`
- `backend/src/Gateway/MobileAuthorityRoutes.cs`
- `backend/src/Services/Trip/Infrastructure/Persistence/TripDbContext.cs`
  + model snapshot
- `compose.yaml`, `compose.integration.yaml`, `Trip/appsettings.json`

Dùng `git add -p <file>` và đọc từng hunk. Nếu không muốn chia hunk, gộp shared
wiring vào slice đầu tiên và chấp nhận commit lớn hơn — nhưng **không** stage
file còn tham chiếu class chưa commit làm vỡ build.

## 4. File TUYỆT ĐỐI không commit

| File/pattern | Lý do | Cách xử lý |
| --- | --- | --- |
| `.env`, `.env.*` (trừ `.env.example`) | DB password, signing key, service token | Để local; chỉ commit `.env.example` |
| `deploy/prod/.env.prod`, `.env.prod.*` | Secret production | Để trên VM, mode 0600; chỉ commit `.env.prod.example` |
| `android/keystore.properties` | Mật khẩu keystore | Để local; đã ignore |
| `*.jks`, `*.keystore`, `*.p12` | Khoá ký app | Để ngoài repo, backup offline |
| `android/app/google-services.json` | Firebase client config | Để local; đã ignore |
| `service-account*.json`, `access-token*` | FCM service account/token | Mount read-only trên server; bổ sung ignore |
| `*.pem`, `*.key`, `*.crt`, `*.pfx` | Private key/cert | Không commit; deploy dùng `/opt/toi` |
| `*.apk`, `*.aab`, `*.ap_`, `*.dex` | Binary build | Build lại; không commit |
| `android/**/build/`, `android/.gradle/`, `android/.kotlin/` | Build cache | Đã ignore; không force-add |
| `backend/**/bin/`, `backend/**/obj/`, `backend/TestResults/` | Build/test output | Đã ignore |
| `local.properties` | SDK path máy | Đã ignore |
| `*.log`, `logs/`, `cloudflared*.log` | Log có thể chứa token/PII | Không commit; evidence đã track thì giữ nguyên |
| `.idea/`, `*.iml` | IDE cá nhân | Đã ignore |
| Ảnh/video có token, QR, số điện thoại | PII/secret | Che hoặc không commit |

**Được commit:** `android/keystore.properties.example` (placeholder
`CHANGE_ME_*`), `.env.example`, `deploy/prod/.env.prod.example` — nhưng phải
kiểm tra không ai điền giá trị thật vào file example.

## 5. Đề xuất commit slices

Thứ tự mong muốn: **auth → pricing+membership → real location/UI → chat →
deploy → docs**. Thực tế nên stage **chat trước location** nếu không tách hunk,
vì `RiderActiveTrip*`/`DriverTrip*`/navigation chứa cả hai thay đổi; muốn đúng
thứ tự location trước chat thì phải `git add -p` các file dùng chung. Mỗi slice
nên build/test được ở mức tối thiểu; shared file stage theo hunk.

### Slice 1 — `feat(auth): production identity and driver approval`

```text
android/data/.../auth/*
android/data/src/test/.../auth/*
android/domain/.../auth/AuthRepository.kt
android/presentation/.../auth/*
android/presentation/.../navigation/AuthGraph.kt
android/presentation/.../navigation/NavRoutes.kt
android/app/.../MainActivity.kt
android/app/.../RideHailingNavHost.kt
android/app/.../di/AppContainer.kt      (hunk auth)
android/data/.../di/DataModule.kt       (hunk auth)
backend/src/Services/Identity/*
backend/tests/Identity.Tests/*
backend/tests/Driver.Tests/Integration/*Approval* (hoặc test gate mới)
backend/src/Services/Driver/Program.cs        (hunk policy `driverApproved`)
backend/src/Gateway/MobileAuthorityRoutes.cs (hunk /auth)
```

**Trước khi commit auth:** bổ sung policy/assertion `driverApproved=true` cho
role `Driver` ở Driver service (và Gateway nếu cần) + test token chưa duyệt bị
403. Đây là defect P0 đã xác nhận theo code, không phải hạng mục "đã xong".

### Slice 2 — `feat(pricing): add p1 quote lock, promo and membership`

```text
backend/src/Services/Trip/Api/{RideQuote,CreateRide,Membership,RiderProduct,DriverEarnings}Endpoints.cs
backend/src/Services/Trip/Application/{CreateRide*,P0FarePolicy,RideQuotePolicy,QuoteLockPolicy,PricingOptions,PromoCatalog,TripPricingService,RouteMetrics*,ValhallaRouteClient,Membership*}*
backend/src/Services/Trip/Domain/{Pricing,Membership}/*
backend/src/Services/Trip/Domain/FareSnapshot.cs
backend/src/Services/Trip/Infrastructure/Persistence/{TripQuote,TripRecord,TripMapper,TripDbContext}.cs
backend/src/Services/Trip/Infrastructure/Persistence/Migrations/*Pricing*/*Membership*
backend/tests/Trip.Tests/{Domain,Integration}/*Pricing*/*Membership*/*Quote*
android/data/.../quote/*
android/data/.../membership/*
android/domain/.../RideQuote.kt
android/domain/.../membership/*
android/presentation/.../rider/booking/*
android/presentation/.../rider/membership/*
android/presentation/.../rider/history/*
android/presentation/.../rider/promotions/*
```

Kèm `Trip/Program.cs`, `Trip/appsettings.json`, `compose*.yaml` hunk pricing/
membership.

### Slice 3 — `feat(chat): add trip chat, receipts and unread state`

```text
backend/src/Services/Trip/Api/TripChatEndpoints.cs
backend/src/Services/Trip/Application/{TripChatService,TripChatRateLimiter}.cs
backend/src/Services/Trip/Domain/TripChat.cs
backend/src/Services/Trip/Infrastructure/Persistence/{TripChatMessage,TripChatRead}.cs
backend/src/Services/Trip/Infrastructure/Persistence/Migrations/*TripChat*
backend/tests/Trip.Tests/Chat/*
backend/tests/Trip.Tests/Integration/TripChat*
android/data/.../chat/*
android/data/src/test/.../chat/*
android/domain/.../chat/*
android/presentation/.../chat/*
android/presentation/src/test/.../chat/*
```

Nối UI: `RiderActiveTrip*`, `DriverTrip*`, navigation, `AppContainer/DataModule`
hunk chat.

### Slice 4 — `feat(location): use real GPS and OSM destinations`

```text
android/presentation/.../rider/booking/location/*
android/presentation/.../rider/booking/search/*
android/data/.../routing/*
android/domain/.../TripRoute.kt
android/presentation/.../map/*
android/presentation/.../rider/booking/*
android/presentation/.../rider/home/*
android/presentation/.../rider/account/*
android/presentation/.../driver/account/*
android/presentation/.../driver/trip/*
android/presentation/.../designsystem/components/ConflictStateView.kt
android/presentation/src/test/.../RiderBookingRealLocationTest.kt
android/presentation/src/test/.../NominatimRiderPlaceSearchTest.kt
android/presentation/src/test/.../RiderReceiptLabelsTest.kt
```

Không stage `RiderBooking*` lần hai nếu đã stage ở slice pricing; kiểm tra
`git diff --cached` để tránh trùng.

### Slice 5 — `chore(deploy): add zero-cost pilot bundle`

```text
deploy/prod/*
scripts/deploy/*
docs/DEPLOY-ZERO-COST.md
```

Không stage `.env.prod` thật; chỉ `.env.prod.example`.

### Slice 6 — `docs(release): document pilot, E2E and signing`

```text
android/app/build.gradle.kts
android/keystore.properties.example
docs/RELEASE-BUILD.md
docs/E2E-PILOT-CHECKLIST.md
docs/PRICING-ENGINE.md
docs/MEMBERSHIP.md
docs/TRIP-CHAT.md
docs/SECURITY-AUDIT-2026-11-27.md
docs/TRIP-REALTIME.md
docs/SYSTEM-OVERVIEW.md
docs/PILOT-BACKLOG.md
docs/GITHUB-CLEANUP-PLAN.md
docs/PRE-DEMO-AUDIT.md
```

`.gitignore` nên là commit hygiene riêng **trước** slice 1 (hoặc gộp slice 6
nếu chưa stage secret nào). Thêm pattern còn thiếu rồi mới `git add`.

## 6. Thứ tự test trước commit

Không chạy test/build khi session khác đang build; dừng hoặc chuyển sang
worktree riêng. Trình tự đề xuất:

1. **Chụp lại trạng thái:** `git status --porcelain -uall`, `git diff --check`.
2. **Audit secret/ignore:** kiểm tra file sắp stage bằng `git diff --cached`
   và pattern `PRIVATE KEY`, `eyJ...`, `service_account`, `password`,
   `access_token`; kiểm tra `git status --ignored --short` có `.env`,
   keystore, `google-services.json`, APK, service-account.
3. **Backend:** `dotnet build backend/RideHailing.Backend.slnx -c Release`;
   chạy targeted test Identity (gồm gate `driverApproved`), Trip pricing/quote/
   membership/chat, Driver profile/location.
4. **Android JVM:** `cd android; ./gradlew test`.
5. **Android debug build:** `:app:assembleDebug` (không cần backend).
6. **Compose config:** `docker compose config` (không start container).
7. **Release build:** `:app:assembleRelease -PgatewayBaseUrl=... -PidentityBaseUrl=...`;
   `apksigner verify`; quét APK không có `10.0.2.2`, `127.0.0.1`, `localhost`,
   `trycloudflare.com`, demo activity/demo password.
8. **E2E no-adb:** chạy `docs/E2E-PILOT-CHECKLIST.md` trên hai điện thoại.
9. **Lưu bằng chứng:** log, ảnh, video, trip id, commit hash, URL tunnel,
   SHA-256 APK; không lưu token.

Không có test nào được chạy trong phiên soạn tài liệu này; các bước trên là
trình tự bắt buộc, không phải biên bản pass. Chỉ commit sau bước 3–7. Chỉ tag
sau bước 8. Không ghi "pass" nếu chưa lưu receipt.

## 7. Tag `pilot-2026-11-27`

Đề xuất:

```bash
# Sau khi commit cuối và E2E no-adb đã có biên bản
git tag -a pilot-2026-11-27 -m "TOI zero-cost pilot 2026-11-27"
git show --stat --oneline pilot-2026-11-27
```

- Tag phải trỏ đúng commit đã test, không phải commit sau đó.
- Nếu còn P0 mở, dùng tag tạm `pilot-2026-11-27-rc1`; chỉ đổi thành
  `pilot-2026-11-27` khi checklist P0 pass.
- Không tag APK/BuildConfig đang dùng quick tunnel. Rebuild bằng URL ổn định,
  ghi lại URL + SHA-256 trong release notes.
- Push tag chỉ sau khi có xác nhận của người phụ trách; tài liệu này không push.

## 8. Xử lý file demo/debug

- `ToiDemoActivity` và các probe nằm trong `android/app/src/debug/`; debug
  manifest còn có `ToiDemoLauncherAlias` (launcher thứ hai). Release manifest
  không có các activity/alias này. Vẫn phải kiểm tra APK thực tế trước khi phát.
- `ToiBackendClient`/`ToiDemoState` nằm trong `presentation/.../toi` (main
  source set). Chúng phục vụ demo/debug; không nối vào navigation release.
  Nếu muốn sạch hơn, chuyển sang `src/debug` trong P2 — không làm trong commit
  auth/pricing để tránh phình diff.
- `IDENTITY_DEMO_PASSWORD` là `buildConfigField` ở `defaultConfig`, nên **có
  mặt trong cả APK release** dù chỉ dùng ở debug. Trước khi phát: chuyển field
  sang `debug` buildType (hoặc set rỗng cho release), rebuild, rồi quét APK
  không còn giá trị mặc định.
- `scripts/demo/*` được track và có ích cho bootstrap/API E2E; giữ lại, nhưng
  đảm bảo token truyền qua tham số/env, không hardcode.
- Không commit `ToiDemoActivity` vào main manifest, không thêm launcher alias
  vào release, không đưa token qua Intent trong bản phát.
- File demo rác (APK, log, ảnh chụp có token) xoá/để ngoài repo; không
  `git clean -fdx` vì sẽ xoá `.env`/keystore cục bộ và build của session khác.

## 9. Mẫu commit message

```text
feat(auth): wire production identity and driver approval
fix(auth): enforce driverApproved on driver operations
feat(pricing): add p1 quote lock, promo and membership
feat(chat): add trip chat with read receipts
feat(location): use real GPS and OSM destinations
chore(deploy): add zero-cost pilot bundle
chore(git): ignore FCM service accounts and key material
docs(release): document pilot, E2E and signing
```

Mỗi commit nên có phần "Tests" ghi rõ đã chạy gì và để trống nếu chưa chạy —
không ghi "all pass" khi chưa có receipt.

## 10. Việc không làm trong tài liệu này

- Không commit/push/tag.
- Không sửa `.gitignore`, source, compose hay manifest.
- Không xoá file demo/debug, không dọn build cache, không đụng stack Docker.
- Không in token/secret/password; khi audit chỉ dùng pattern, không echo giá trị.
