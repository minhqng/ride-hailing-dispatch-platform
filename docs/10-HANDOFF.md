# 10 - HANDOFF: bàn giao pilot TỚI

> **Ngày bàn giao:** 2026-11-27 (cuối ngày). **Người nhận:** đọc mục 0 trước,
> sau đó mục 2 để xác nhận môi trường còn sống.
>
> **Tính chất:** tài liệu bàn giao vận hành. Nó **không** thay thế 06-09:
> 06 = kiến trúc, 07 = tính năng/luồng, 08 = vận hành/test/release,
> 09 = trạng thái/quyết định. File này trả lời: *"máy đang chạy gì, tôi phải
> làm gì tiếp, chỗ nào dễ vỡ"*.

---

## 0. Đọc gì trước (10 phút)

| Thứ tự | File | Vì sao |
|---|---|---|
| 1 | `docs/09-status-roadmap-and-decisions.md` | Cái gì đã xác minh, cái gì chưa, P0/P1/P2 |
| 2 | `docs/07-product-features-and-flows.md` | Luồng rider/driver, pricing, membership, demo script |
| 3 | `docs/08-operations-testing-and-release.md` | Lệnh chạy, token, E2E, deploy, troubleshooting |
| 4 | `docs/06-architecture-and-technology.md` | Kiến trúc service, data, Android |
| 5 | file này | Trạng thái thực tế lúc bàn giao |

---

## 1. Trạng thái một dòng

Pilot **chạy được trên stack local + tunnel**, APK **v1.2.1-pilot** đã phát
hành. **Chưa** chạy full hai thiết bị no-adb trên APK này. Rescue/replacement
transport **chưa bật**. Còn **một trip IN_PROGRESS** cần dọn trước lần demo tới.

**Điểm bàn giao kỹ thuật:**

- Commit: `8632965` (`main`, đã push, working tree sạch)
- Tag: `v1.2.1-pilot`
- Release: https://github.com/minhqng/ride-hailing-dispatch-platform/releases/tag/v1.2.1-pilot
- Worktree đang dùng: `C:\Users\leanh\AppData\Local\Temp\opencode\leader-ui-v2-toi`
- Repo **private**, chỉ còn branch `main` (local + remote)

---

## 2. Môi trường đang chạy (kiểm tra lúc bàn giao)

Stack Docker đang up, compose project `ride-hailing-mobile-integration`:

```
compose.yaml + compose.integration.yaml   (worktree leader-ui-v2-toi)
```

| Container | Port host | Vai trò |
|---|---|---|
| `...-gateway-1` | `8090` | Entry duy nhất cho app: auth, pricing, trip, chat, membership |
| `...-identity-1` | `8081` | Account, token, refresh, driver approval |
| `...-driver-1` | `8082` | Driver state, session, location, offer command |
| `...-trip-1` | `8083` | Trip state machine, quote, receipt, chat |
| `...-matching-1` | `8084` | Matching rounds, GEO, offer dispatch |
| `...-payment-1` | `8085` | Payment simulator |
| `...-notification-1` | `8086` | Notification/outbox |
| `...-postgres-1` | `5432` | DB per service |
| `...-redis-1` | `6379` | GEO/projection/cache |
| `...-rabbitmq-1` | `5672`, `15672` | Outbox/event bus |
| `toi-valhalla` | `8002` | Route/matrix/map-matching |

### Kiểm tra nhanh (chạy trước khi demo)

```powershell
docker ps --format "{{.Names}} | {{.Status}}"
(Invoke-WebRequest "http://127.0.0.1:8090/health/ready").StatusCode
(Invoke-WebRequest "https://<tunnel-hien-tai>/health/ready").StatusCode
```

### Tunnel

- Hiện tại: `https://yea-fighter-follows-newest.trycloudflare.com`
- Đây là **quick tunnel**: đổi URL mỗi lần restart `cloudflared`, **không** có
  uptime guarantee.
- Process: `cloudflared.exe tunnel --url http://127.0.0.1:8090 --no-autoupdate`
  (binary ở `C:\Users\leanh\AppData\Local\Temp\opencode\cloudflared.exe`,
  log `cloudflared-new.log.err`)
- **URL nằm cứng trong APK.** Tunnel chết ⇒ phải build lại APK. Đây là P0 cần
  xử lý (xem mục 9).

---

## 3. Tài khoản & secret (KHÔNG nằm trong git)

| Thứ | Ở đâu |
|---|---|
| Env stack (DB, Rabbit, service token, admin key) | `.env` ở root worktree (untracked) |
| Mẫu env | `.env.example` |
| Keystore sign APK | `android/keystore.properties` (untracked) + file keystore ngoài repo |
| Mẫu | `android/keystore.properties.example` |
| Admin key Identity | `X-Identity-Admin-Key`, giá trị trong `.env` / `docs/08` |
| Service token | 24h cho demo, 90d cho pilot; mint bằng `scripts/local-integration/mint-token.py` |

**Tài khoản demo** (chi tiết + mật khẩu: `docs/08`, mục first boot):

| Vai | Identifier |
|---|---|
| Rider | `rider-ui-1795732585@toi.local` (membership GOLD override) |
| Driver | `driver-e2e@toi.local` (đã approve) |

**Quy tắc:** không commit `.env`, `keystore.properties`, keystore, APK, log.
Nếu nghi ngờ lộ: rotate, đừng chỉ xoá file.

---

## 4. Build & phát hành APK

```powershell
$w = "C:\Users\leanh\AppData\Local\Temp\opencode\leader-ui-v2-toi\android"
Set-Location $w
$env:ANDROID_HOME = "C:\Users\leanh\Android\Sdk"
.\gradlew.bat :app:assembleRelease `
  -PgatewayBaseUrl=https://<tunnel>/ `
  -PidentityBaseUrl=https://<tunnel>/ `
  -x :app:lintVitalAnalyzeRelease --no-daemon
```

- Output: `android/app/build/outputs/apk/release/app-release.apk`
- Kiểm tra URL đã nhúng (đừng đoán):
  `android/app/build/generated/source/buildConfig/release/dev/ridehailing/mobile/BuildConfig.java`
- Verify chữ ký:
  `apksigner verify --print-certs app-release.apk` → `CN=TOI Sideload Pilot`
- Phát hành:

```powershell
gh release create vX.Y.Z-pilot <apk> --title "TỚI vX.Y.Z-pilot" --notes-file docs/RELEASE-NOTES-*.md
```

**Bài học v1.2.0:** đã phát hành APK trỏ tunnel chết. Trước khi release, luôn
`Invoke-WebRequest <tunnel>/health/ready` **và** login thật qua tunnel.

---

## 5. Chạy E2E

### 5.1 API E2E (không cần thiết bị)

```powershell
python scripts/e2e/toi_pilot_e2e.py
```

Env bắt buộc: `E2E_BASE_URL`, `E2E_RIDER_IDENTIFIER`, `E2E_RIDER_PASSWORD`,
`E2E_DRIVER_IDENTIFIER`, `E2E_DRIVER_PASSWORD`, `E2E_ADMIN_KEY`,
`E2E_DRIVER_TOKEN` (kèm claim `driver_session_epoch`/`driver_session_id` khớp
`GET /driver/state`). Chi tiết đầy đủ: `scripts/e2e/README.md`.

Script tự dọn: cancel/complete trip của nó, đưa Driver về OFFLINE.
**Kết quả chuẩn:** 56/56 PASS.

### 5.2 Driver bot (demo live)

```powershell
python scripts/demo/driver_bot.py --dry-run     # chỉ validate env
python scripts/demo/driver_bot.py               # chạy thật
python scripts/demo/driver_bot.py --rescue      # đường rescue (xem 5.3)
```

Env: `DEMO_BASE_URL`, `DEMO_DRIVER_IDENTIFIER`, `DEMO_DRIVER_PASSWORD`,
`DEMO_RIDER_IDENTIFIER`, `DEMO_RIDER_PASSWORD`, optional
`DEMO_PICKUP_LAT/LON`, `DEMO_PACE_SECONDS`.

**Luật vàng:** chỉ **một** client Driver online tại một thời điểm. Bot và app
trên điện thoại dùng cùng account ⇒ sẽ tranh session/GEO. Muốn điện thoại làm
chat observer thì bot phải giữ assignment; app vào chế độ read-only trip.

### 5.3 Rescue

`--rescue` gửi `unable-to-pickup` và đạt `RECOVERING`, nhưng **không tạo được
offer thay thế** vì `ReplacementTransport:Enabled` và
`Matching:ReplacementAuthority:Enabled` đang tắt. Muốn demo rescue phải bật cả
hai + cấu hình replacement evidence/trip authority, nên làm ở môi trường riêng
và test trước.

---

## 6. Trạng thái dữ liệu lúc bàn giao

**Có một trip chưa đóng:**

```
tripId : 3e68c332-14da-4d5e-b961-4c73107a1b85
state  : IN_PROGRESS
driver : driver-e2e@toi.local
pickup : 20.980438, 105.787170
dropoff: 20.983, 105.789
fare   : 20.000 VND (p1-v1)
```

Đã xác nhận qua `GET /rides/active` bằng token rider. **Phải dọn trước demo**
nếu không rider sẽ mở thẳng vào trip cũ.

Cách dọn (chọn 1):

```powershell
# a) huỷ qua API rider (nếu state cho phép)
#    POST /rides/{id}/cancel  với Bearer token rider
# b) hoàn tất qua driver/bot nếu còn session hợp lệ
# c) demo cuối ngày: reset volume Postgres theo docs/08 (mất toàn bộ dữ liệu)
```

Sau khi dọn, kiểm tra lại `GET /rides/active` phải trả 404/empty.

---

## 7. Cái gì thật, cái gì chưa

| Hạng mục | Trạng thái |
|---|---|
| Auth (register/login/refresh/logout, lockout, approval gate) | **Thật**, đã test |
| Pricing P1/P2 (`p1-v1`, quote lock, promo, surge, VAT, commission) | **Thật**, đã test |
| Membership BRONZE→PLATINUM + GOLD override | **Thật**, đã test |
| Matching + offer + PIN + trip state machine | **Thật**, bot E2E pass |
| Chat (send/read/unread/idempotent) | **Thật**, đã test |
| Bản đồ GPS/OSM/Nominatim/OpenFreeMap/Valhalla | **Thật** |
| Payment | **Simulator**, không có tiền thật |
| Cash/manual confirm + admin mark PAID | **Chưa có** |
| Rescue/replacement transport | **Code có, đang tắt** |
| Call driver, đặt hẹn giờ, multi-stop, saved places | **Chưa có** |
| KYC upload, payout, refund | **Chưa có** |
| Push/FCM/HyperIsland đầy đủ | **Một phần**, chưa verify end-to-end |
| Deeplink/return URL thanh toán | **Không có** (chưa từng tích hợp provider) |
| Deploy zero-cost Oracle/PC | **Config validated**, chưa deploy thật |
| Full 2-device no-adb E2E | **NOT_RUN** |
| CI, branch protection, Dependabot, secret scan | **Chưa có** |

### Quy tắc dữ liệu & demo

- **Không** hiển thị dữ liệu giả cho người dùng: mọi giá, chuyến, thu nhập, thành
  viên đều đọc từ API. Không hard-code số trong UI.
- Seed chỉ qua script có kiểm soát: `scripts/demo/seed-demo.ps1`,
  `seed-driver-profile.ps1`, `reset-demo.ps1` (chạy trên môi trường demo, không
  chạy trên dữ liệu thật).
- Kịch bản demo 8-10 phút + fallback: `docs/07`, mục 8. Không tự nghĩ kịch bản mới
  khi chưa chạy thử.
- UI rider/driver đã overhaul theo phong cách TỚI cũ (sand/navy/coral); đổi
  theme phải giữ parity rider ↔ driver.

---

### Thanh toán (payment) - hiện trạng

- **Simulator**: Payment service chỉ authorize/capture/void giả lập qua RabbitMQ
  worker. Không có tiền thật, không refund/chargeback.
- **Không có deeplink thanh toán, không có return URL, không có app-link**:
  - Không provider nào được tích hợp; ACB/Tingee đã **bị loại** khỏi phạm vi
    pilot (xem `docs/09`, decision register).
  - `android/app/src/main/AndroidManifest.xml` không có `intent-filter` cho
    payment; deeplink hiện chỉ là entry notification (và đang deferred).
  - App không mở app ngân hàng/ví; UI chỉ có "tiền mặt".
- Receipt có thể hiện "Đã thu" theo `chargedMinor`, nhưng **chưa có**
  `CASH_COLLECTED` / admin mark PAID / đối soát (backlog B-4).
- Nếu muốn tích hợp thật, phải làm **đủ 5 bước** (hiện chưa có bước nào):
  1. Chọn provider + hợp đồng/merchant.
  2. Backend tạo payment link + return URL, verify chữ ký/IPN.
  3. Deeplink `toi://payment/return` + `intent-filter` + handler idempotent
     trong app.
  4. State `PAID`/`CASH_COLLECTED` + đối soát + admin mark PAID.
  5. Test hoàn tiền/void/hết hạn link.

### Deploy zero-cost (Oracle / PC)

- Bundle: `deploy/prod/compose.yaml`, `scripts/deploy/install-oracle-free.sh`;
  hướng dẫn đầy đủ ở `docs/08`, mục 5.
- Topology: Oracle Always Free Ampere A1 (2 OCPU / 12 GB) hoặc PC tại nhà.
  Chỉ Caddy mở `80`/`443`; backend/DB/RabbitMQ/Valhalla chỉ trong mạng nội bộ
  (`:8443`-`:8450`), TLS nội bộ, DuckDNS + Let's Encrypt.
- **Trạng thái: mới validate config** (`docker compose config --quiet`,
  `caddy validate`). **Chưa deploy thật**, không có receipt health qua domain.
- Cảnh báo: Oracle có thể từ chối/khóa account Always Free; cần card thật để
  xác minh (hold tạm, không trừ tiền); **không** chạy installer Oracle trên
  Windows/WSL dev.
- Khi deploy thật: trỏ DuckDNS về IP, set `TOI_TLS_DIR` + `DUCKDNS_TOKEN`, chạy
  installer, kiểm tra `/health/ready` qua domain, rồi build APK trỏ domain đó
  (không dùng quick tunnel).

## 8. Việc tiếp theo

> **Sổ nợ đầy đủ + gate GO/NO-GO:** `docs/11-TECH-DEBT-AND-PROD-READINESS.md`
> (132 mục: 30 P0, 64 P1, 38 P2). Mục 8 dưới đây chỉ là việc tức thời; trước khi
> mở cho người dùng thật phải đóng nhóm P0 trong 11.

### P0 - phải xong trước khi demo cho người ngoài

1. **Endpoint ổn định.** Chọn một: named Cloudflare Tunnel + domain,
   Tailscale Funnel, hoặc thêm màn hình nhập server URL trong app.
   *Done khi:* restart máy/tunnel không cần build lại APK.
2. **Dọn trip `3e68c332...`** + đưa Driver về OFFLINE.
3. **Full 2-device no-adb E2E trên APK v1.2.1-pilot**, ghi lại màn hình/lỗi.
   *Done khi:* rider tạo → driver app nhận → PIN → complete → receipt, không adb.

### P1 - pilot dùng được

4. Cash/manual payment confirm + admin mark PAID (đang hứa "tiền mặt" nhưng
   chưa có bước xác nhận).
5. Bật replacement transport + test `--rescue` ở môi trường riêng.
6. Ổn định Driver session: một client online, heartbeat location, tránh stale GEO.

### P2 - repo/quality

7. CI: `dotnet build` + test, `:app:assembleDebug` + unit test, compose config.
8. Branch protection cho `main`, Dependabot, gitleaks/secret scanning.
9. Root `README.md`, `LICENSE`, `SECURITY.md`, issue/PR templates.
10. Import `PILOT-BACKLOG` trong 09 thành GitHub Issues + milestone.

---

## 9. Bản đồ file

| Khu vực | Đường dẫn |
|---|---|
| Gateway routing | `backend/src/Services/Gateway/MobileAuthorityRoutes.cs` |
| Trip + pricing + membership + chat | `backend/src/Services/Trip/Api/*.cs` |
| Driver state/location/command | `backend/src/Services/Trip/Api/DriverTripEndpoints.cs`, `backend/src/Services/Driver/**` |
| Matching | `backend/src/Services/Matching/**` |
| Android app | `android/app/**`, `android/presentation/**`, `android/data/**` |
| Active trip mapper (PIN/metadata) | `android/presentation/.../rider/activetrip/RiderActiveTripMapper.kt` |
| E2E API | `scripts/e2e/toi_pilot_e2e.py` |
| Driver bot | `scripts/demo/driver_bot.py` |
| Local stack | `compose.yaml`, `compose.integration.yaml`, `.env` |
| Deploy 0đ | `deploy/prod/compose.yaml`, `scripts/deploy/install-oracle-free.sh` |
| Docs | `docs/00`-`05D` (contract), `06`-`10` (pilot + handoff) |

---

## 10. GitHub & repo housekeeping

### 10.1 Đã dọn

| Việc | Trạng thái |
|---|---|
| Local branches | Chỉ còn `main` (đã xóa 32 branch cũ) |
| Remote branches | Chỉ còn `main` (đã xóa `leader/checkpoint/D-W12-W14-in-progress`, `leader/integration-v1.1`, `leader/ui-v2-toi` và 4 `feature/*`) |
| Worktrees cũ | Đã `checkout --detach`; thư mục vẫn còn trên đĩa, dọn bằng `git worktree remove` khi không cần |
| Tags | `v1.0.0`, `v1.1.0`, `pilot-2026-11-27`, `v1.2.0-pilot`, `v1.2.1-pilot` |
| Release | `v1.2.1-pilot` = Latest + APK; `v1.2.0-pilot` = superseded và **đã rút APK**; `v1.1.0`, `v1.0.0` giữ nguyên |
| Docs | 17 file: `00`-`05D`, `06`-`10`, `README`, `DECISION-LOG`, release notes hiện tại |
| File rác tracked | Không có APK/keystore/`.env` trong git (đều untracked) |

**Chính sách tag:** tag đã publish thì **không move**. Có docs mới sau release thì
tạo commit docs riêng, không sửa tag cũ.

### 10.2 Backup phải chuyển ra khỏi `%TEMP%`

| Artifact | Đường dẫn hiện tại | Cách dùng |
|---|---|---|
| Bundle toàn bộ refs cũ (~20 MB) | `%TEMP%\opencode\toi-branches-backup-20261127-1744.bundle` | `git bundle unbundle <file>` |
| WIP patch 3 worktree cũ | `%TEMP%\opencode\branch-wip-backup-*\*.patch` | `git apply <file>` |

⚠️ `%TEMP%` có thể bị Storage Sense/Windows dọn. **Copy 2 thứ này ra ổ ngoài
hoặc cloud** trước khi bàn giao thật.

### 10.3 Chưa làm (nợ GitHub)

| Việc | Vì sao |
|---|---|
| Branch protection cho `main` (require PR, no force push, no delete) | Tránh mất lịch sử |
| CI: build backend + Android + compose config | Hiện không có gì chặn regression |
| Dependabot: NuGet, Gradle, Actions, Docker | CVE + version trôi |
| Secret scanning + push protection, `gitleaks` trên history | Repo private nhưng vẫn nên bật |
| `LICENSE`, `SECURITY.md`, `CONTRIBUTING.md`, issue/PR templates | Repo chuyên nghiệp |
| GitHub Issues từ backlog mục 8 + milestone | Theo dõi P0/P1 thực tế |
| Topics + description cho repo | Dễ tìm, dễ giới thiệu |

Repo **private** (~22 MB): người nhận phải được add collaborator mới tải được
release asset.

---

## 11. Troubleshooting nhanh

| Triệu chứng | Kiểm tra |
|---|---|
| App báo lỗi mạng | Tunnel còn sống? `health/ready` qua tunnel; nếu chết ⇒ tunnel mới + build lại APK |
| 401 toàn bộ | Service token hết hạn (24h/90d) ⇒ mint lại, restart service |
| Driver không GoOnline | Thiếu GPS tươi / mock location; hoặc bot đang online cùng account |
| Matching mãi không ra offer | Driver online chưa? Redis GEO có driver? Bán kính cấu hình? |
| Rider mở vào trip cũ | Còn trip non-terminal ⇒ dọn theo mục 6 |
| `docker compose` lỗi port | Stack cũ còn chạy: `docker compose down` rồi up lại |
| Postgres hỏng sau tắt máy | Xem docs/08 mục troubleshooting; ưu tiên reset volume ở môi trường demo |

---

## 12. Định nghĩa "đã bàn giao xong"

- [ ] `docker ps` đủ 11 container healthy, `health/ready` local = 200
- [ ] Tunnel hiện tại = 200 và login thật qua tunnel thành công
- [ ] `.env`, `keystore.properties`, keystore ngoài repo đã bàn giao
- [ ] `GET /rides/active` không còn trip mở
- [ ] APK `v1.2.1-pilot` cài được trên máy sạch, đăng nhập được
- [ ] Chạy lại `python scripts/e2e/toi_pilot_e2e.py` = 56/56
- [ ] Backup bundle + WIP patch đã copy ra khỏi `%TEMP%`
- [ ] Người nhận biết `main` chỉ còn 1 branch, tag nào là release hiện tại
- [ ] Người nhận đọc xong 06-10 + file này, biết 3 việc P0 tiếp theo
