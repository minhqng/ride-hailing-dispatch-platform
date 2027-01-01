# Demo runbook

How to demo TỚI 1.0.0 end to end on two Android phones/tablets (one for the Rider,
one for the Driver) in 6–8 minutes. More detailed commands are in
[operations.md](operations.md).

To demo on one Linux laptop with two Android emulators instead of two phones, a
single command sets everything up; see
[section 9](#9-linux-laptop-one-command-two-emulators). Sections 1–4 cover a
Windows + WSL host and real devices; the script in section 5 is the same for both.

The app is in Vietnamese. Button names appear as they are on screen, with an
English translation.

## 1. Preparation

| Item | Requirement |
|---|---|
| Demo host | Windows + WSL `Ubuntu-24.04` with Docker (the systemd units `docker` and `docker-tcp` open the Docker API on port 2375 in WSL), Python 3, PowerShell 7, Android Studio (the scripts use its JBR as `JAVA_HOME`), Android SDK (`ANDROID_HOME` or `%USERPROFILE%\Android\Sdk`, with `build-tools\37.0.0`) |
| Repository | `.env` filled in as described in [operations.md](operations.md), section 3.1, with **`GATEWAY_PORT=8090`**, `PAYMENT_SANDBOX_SECRET` and Identity production mode |
| Valhalla | OSM Vietnam tiles already built (see [infra/routing/valhalla/README.md](../infra/routing/valhalla/README.md)) |
| Devices | "USB debugging" enabled, the host's RSA dialog accepted |
| APK | `qaRelease` 1.0.0 (`dev.ridehailing.mobile.qa`), base URL `http://127.0.0.1:8090/` |

### Demo accounts

| Role | Login | Password |
|---|---|---|
| Rider | `rider-demo@toi.local` | `RiderDemo123!` |
| Driver | `driver-demo@toi.local` | `DriverDemo123!` (approved) |

On a brand-new stack, create the accounts and seed the driver row as described in
[operations.md](operations.md), section 3.5. `driver_id` in `driver_db` must be the
full email address `driver-demo@toi.local` (the JWT subject).

## 2. Start the backend

```powershell
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1
pwsh -NoProfile -File scripts/demo/start-demo.ps1 -SkipBuild -GatewayUrl http://127.0.0.1:8090
```

`start-demo.ps1` starts Docker in WSL and keeps a background WSL session so that the
VM does not shut down during the demo. It mints 3 new 720-minute service tokens into
`.env`, runs `compose.yaml` + `compose.integration.yaml`, seeds
`driver-demo@toi.local` if it is missing, and waits until the Gateway on `:8090` is
ready. Check:

```powershell
(Invoke-WebRequest "http://127.0.0.1:8090/health/ready").StatusCode   # 200
pwsh -NoProfile -File scripts/demo/start-valhalla.ps1 -Status
```

## 3. Install the APK

### Option A: USB cable (default)

Use the released `TOI-1.0.0.apk` (release page `v1.0.0`), or build the loopback
variant and sign it by hand as described in [operations.md](operations.md), section
5.1:

```powershell
cd android
.\gradlew.bat :app:assembleQaRelease -PqaGatewayBaseUrl=http://127.0.0.1:8090/ `
  -PqaIdentityBaseUrl=http://127.0.0.1:8090/ -PqaAllowLoopbackCleartext=true
```

On **each** device:

```powershell
adb devices
adb -s <serial> reverse tcp:8090 tcp:8090
adb -s <serial> install -r <TOI-demo.apk>
```

`adb reverse` is lost when the cable is unplugged or adb restarts; run the command
again before the demo.

### Option B: Cloudflare quick tunnel

```powershell
pwsh -NoProfile -File scripts/demo/start-demo.ps1 -Serial <serial>
```

The script opens a quick tunnel, builds `qaRelease` with the tunnel URL and signs it
with the demo keystore (`-KeystorePath`, default
`%USERPROFILE%\toi-demo-keystore.jks`; pass `-KeystorePass` and `-KeystoreAlias` for
your own keystore). It writes the APK to `-OutApk` (default
`%USERPROFILE%\toi-demo\TOI-demo.apk`), installs it, grants the location/notification
permissions and prints the URL + APK path. It needs `cloudflared`
(`-CloudflaredPath`, default `%USERPROFILE%\toi-demo-tools\cloudflared.exe`). The
tunnel URL is built into the APK, so a new tunnel needs a new build and install. If
Cloudflare returns 429, wait 30–60 minutes or use option A.

## 4. Device setup

- [ ] Location permission "While using the app", high-accuracy GPS.
- [ ] Notification permission (Android 13+).
- [ ] Battery optimization off for TỚI on the Driver device (background offers,
      foreground service).
- [ ] The Driver signs in and taps **Bắt đầu nhận chuyến** (Start receiving trips);
      the header shows the name + plate.
- [ ] Turn the Driver's screen off and book a trip on the Rider device: the "Chuyến
      mới" (New trip) notification opens the offer screen.

**Device without GPS** (Wi-Fi tablet): enable a test provider and send the location
again every ~30 s or right before booking (Matching accepts only locations from the
last 60 s):

```powershell
adb -s <serial> shell appops set 2000 android:mock_location allow
adb -s <serial> shell cmd location providers add-test-provider gps --requiresSatellite
adb -s <serial> shell cmd location providers set-test-provider-enabled gps true
adb -s <serial> shell cmd location providers set-test-provider-location gps --location 21.0287,105.8524 --accuracy 5
```

Emulator: `adb emu geo fix 105.8524 21.0287`.

## 5. Demo script (6–8 minutes)

| Step | Who | Action | Highlights |
|---|---|---|---|
| 1 | Rider | Sign in as `rider-demo@toi.local`, grant location access | OpenFreeMap map, pickup point from real GPS |
| 2 | Rider | Search for a destination (e.g. "Hồ Tây"); leave the box empty to see recent destinations | Nominatim, Vietnamese suggestions |
| 3 | Rider | Pick a vehicle class, **+ Thêm điểm dừng** (Add stop), enter `TOI20` | Valhalla quote, breakdown, 5-minute price lock, discount line from the server |
| 4 | Rider | (Optional) choose **15 phút** (15 minutes) to show scheduling, then cancel on Home | A server worker dispatches scheduled trips |
| 5 | Rider | Book **Bây giờ** (Now) | Waiting screen with an mm:ss timer, cancel button always visible |
| 6 | Driver | The offer appears by itself (or as a notification if the app is in the background) | Real pickup/drop-off addresses, countdown |
| 7 | Driver | **Nhận chuyến** (Accept trip) → navigation to the pickup point | Vietnamese voice, "Còn x km · y phút" (x km · y min left) |
| 8 | Rider | See the driver card and "Tài xế còn ~N phút" (Driver is ~N min away); try the chat and the hotline button | Live driver position, two-way chat |
| 9 | Driver | **Đã đến** (Arrived) → enter the PIN read out by the Rider → **Bắt đầu** (Start) | 6-digit PIN, locked after 5 wrong attempts |
| 10 | Driver | Drive the trip → **Hoàn thành** (Complete) | Route to the drop-off point, realtime state |
| 11 | Driver | **Đã thu tiền mặt** (Cash collected) | The Rider's receipt changes to "Đã thu tiền mặt" |
| 12 | Rider | Star rating + tip on the completion screen; open the receipt in the Chuyến đi (Trips) tab | Breakdown of fare, promo, membership, tax |
| 13 | Rider | Tài khoản (Account) tab: membership; Ưu đãi (Promotions) tab | Tier, progress to the next tier |
| 14 | Driver | Thu nhập (Income) / Chuyến (Trips) tab | Net after commission and tax, rating |

**Online payment variant:** after step 9 (trip in progress) and **before** the driver
taps **Hoàn thành** (Complete), the Rider taps **Thanh toán online (Sandbox)** (Pay
online) on the trip screen → the browser opens the internal checkout page ("không
phải giao dịch thật", not a real transaction) → **Thanh toán thử** (Test payment) →
back to the app. Once the trip is complete, the Rider app moves to the completion
screen and the button is gone. The receipt shows "Đã thanh toán online" (Paid online)
and the driver no longer has the "Đã thu tiền mặt" (Cash collected) button.

**Only one device:** use the driver bot instead of the driver app (do not sign in as
`driver-demo` on a device at the same time):

```powershell
$env:DEMO_BASE_URL = 'http://127.0.0.1:8090'
$env:DEMO_DRIVER_IDENTIFIER = 'driver-demo@toi.local'; $env:DEMO_DRIVER_PASSWORD = 'DriverDemo123!'
$env:DEMO_RIDER_IDENTIFIER = 'rider-demo@toi.local';   $env:DEMO_RIDER_PASSWORD = 'RiderDemo123!'
python scripts/demo/driver_bot.py
```

## 6. Pre-demo checks

- [ ] `/health/ready` returns 200; `start-valhalla.ps1 -Status` reports the route as
      OK.
- [ ] `docker exec <redis> redis-cli TYPE driver:candidates` returns `zset` and the
      set contains `driver-demo@toi.local` while the driver is online.
- [ ] No old active trip is left:
      `reset-demo.ps1 -DriverId 'driver-demo@toi.local' -Force`.
- [ ] `adb reverse` still works on both devices (option A).
- [ ] Do not force-stop/clear the driver app right before the demo. If you did, open
      the app and sign in again; it recovers the location-sharing session by itself.

## 7. Common problems

| Problem | Fix |
|---|---|
| The app shows "Chưa tải được quyền tài xế" (Driver access could not be loaded) | Seed `driver_db` with `driver_id` = email, reopen the app |
| The Rider keeps waiting and no offer arrives | The driver is not online, or the location is older than 60 s / more than 25 km away; send the test provider location again |
| Matching logs 401 | Service tokens expired: run `start-demo.ps1` again |
| The driver sees "Đang cập nhật vị trí" (Updating location) for a long time | Check GPS/network; on a device without GPS, send `set-test-provider-location` again |
| The app cannot connect (option A) | Run `adb -s <serial> reverse tcp:8090 tcp:8090` again |
| Tunnel returns 502 / is down (option B) | Run `start-demo.ps1` again and install the new APK |
| The install fails with `INSTALL_FAILED_VERSION_DOWNGRADE` or `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | The device has an earlier or differently signed build: run `adb -s <serial> uninstall dev.ridehailing.mobile.qa`, then install again (this signs the app out); `toi-demo.sh` does it by itself |
| The sandbox checkout page does not open | Check `PAYMENT_SANDBOX_SECRET` and that Trip is running |
| The host runs out of RAM | Close other applications; an emulator needs about 2.5 GB |
| Destination search finds nothing; the pickup point stays at "Đang lấy GPS…" (Getting GPS…) | The app calls Nominatim directly (`nominatim.openstreetmap.org`), and some ISP DNS servers do not resolve `openstreetmap.org`. Change the device's DNS (Private DNS `dns.google`); emulators started by `toi-demo.sh` already use DNS 1.1.1.1/8.8.8.8 |
| The Rider cancels while the driver is still on the offer screen | The driver taps **Mở chuyến** (Open trip) or **Quay lại** (Back) to return to the dashboard |
| **Bắt đầu nhận chuyến** (Start receiving trips) does nothing | The driver app holds a device session that the backend no longer knows (for example after the data volumes were deleted). Expand the panel, tap **Khôi phục phiên tài xế** (Restore driver session) and try again; `toi-demo.sh` reinstalls the app after `stop --wipe`, so it does not hit this case |

## 8. Limitations to mention

- Payment is simulated: cash is recorded when the driver confirms it; the online
  gateway is an internal sandbox without real money.
- There is no KYC, payout or e-invoice; this is not a commercial product.
- Calls go to a hotline through the phone dialer; they are not masked calls.
- The USB loopback build is for demos only; the `release` build requires production
  HTTPS.
- The default matching radii are 3/10/25 km so that two devices in different
  districts can be matched.

## 9. Linux laptop: one command, two emulators

[`scripts/demo/toi-demo.sh`](../scripts/demo/toi-demo.sh) sets up and runs the whole
demo on one x86_64 Linux laptop (tested on NixOS), then follows the business flow in
the terminal. It does not change the system configuration and does not print secrets;
it is for local demos only.

**Requirements:** KVM (`/dev/kvm` writable), Docker + Compose v2, Nix with the
`nixpkgs` flake registry entry, Python 3, a graphical session (X11/XWayland), about
25 GB of free disk space and 12 GB of free RAM. Android Studio is not needed: the SDK,
the emulator, the API 36 image and JDK 17 come from nixpkgs through
[`scripts/demo/android-sdk.nix`](../scripts/demo/android-sdk.nix).

```bash
scripts/demo/toi-demo.sh                   # = start: set everything up, then open the flow log
scripts/demo/toi-demo.sh install-launcher  # add "TỚI Demo" to the app launcher (one click)
```

`start` has 7 steps and can be run again at any time (finished steps are skipped):

1. Check the machine: required commands, KVM, Docker, port 8090, RAM.
2. Get the Android toolchain from nixpkgs; create/tune the two AVDs `TOI_Rider` and
   `TOI_Driver` (Pixel 7, Android 16 API 36 `google_apis` x86_64, host GPU, KVM; vCPUs
   and RAM depend on the machine, at most 4 vCPUs / 4 GB each) and start them.
3. Create `.env` (mode 600) if it is missing, generate keys, mint service tokens valid
   for 7 days and mint them again when less than 2 days are left (`status` reports the
   remaining hours).
4. Download the OSM Vietnam map and build the Valhalla tiles (first run only), start
   the integration stack, wait for the Gateway on `127.0.0.1:8090` and check a sample
   route.
5. Register/approve the two demo accounts, seed the driver row and profile (a new row
   starts OFFLINE) and clear unfinished trips.
6. Build the `qaRelease` APK for `http://127.0.0.1:8090/` and sign it with a separate
   demo key in the state directory (rebuilt only when `android/` changes).
7. Install the app on both emulators, grant the location/notification permissions, run
   `adb reverse tcp:8090`, set the GPS position to the laptop's current location
   (Rider) and about 550 m away from it (Driver), and open the app. On the first run,
   switch both emulators to Vietnamese for Telex typing. After `stop --wipe` the app is
   reinstalled with empty data. Under niri, arrange the windows as described below.

Before the Rider books, tap **Bắt đầu nhận chuyến** (Start receiving trips) on
`TOI_Driver`: a driver can be matched only when the app is online and has sent a
location within the last 60 seconds.

The first run downloads several GB and builds everything, so it takes many minutes;
later runs start only what is not running yet (measured on the test machine: 17
seconds while the stack is running, about 1 minute when everything is off; each
emulator cold boots in about 15 seconds).

| Command | What it does |
|---|---|
| `status` | Pre-demo checklist, including the age of the driver's location (Matching needs less than 60 s) |
| `monitor` | Live business flow log: trips, matching, drivers, PIN, chat, payment, ratings, RabbitMQ outbox, backend warnings/errors |
| `logs [service…]` | Raw logs of the backend services |
| `layout` | Under niri: put `TOI_Rider` · demo terminal · `TOI_Driver` on one screen again (after moving or maximizing a window) |
| `gps [LAT,LON]` | Set the GPS of both emulators to the laptop's current location or to the given coordinates; `gps fixed` = Hoàn Kiếm Lake |
| `reset` | Clear unfinished demo trips (with their chat, sandbox payment sessions, cash records and pending scheduled trips), delete demo ratings, set the demo driver to OFFLINE but keep the device session, and reopen the app on both emulators; then tap **Bắt đầu nhận chuyến** (Start receiving trips) on the Driver device |
| `stop [--wipe]` | Stop both emulators, Valhalla and the stack, and give the terminal its old width back; `--wipe` also deletes the integration data volumes, and the next `start` reinstalls the app (sign in to both accounts again) |
| `studio` | Open `android/` in Android Studio from nixpkgs with the same SDK and the two AVDs |

`start` options: `-v` (print all output), `--rebuild-apk`, `--no-monitor`. Environment
variables: `TOI_EMULATOR_GPU` (default `host`; `swiftshader_indirect` if the GPU
driver fails), `TOI_EMULATOR_DNS` (default `1.1.1.1,8.8.8.8`, because the app must
resolve `openstreetmap.org`), `TOI_DEMO_LOCATION` (`auto` by default, `LAT,LON` or
`fixed`), `TOI_DEMO_STATE` (default `~/.local/state/toi-demo`: toolchain, APK, demo
signing key, one log per step).

The emulators always cold boot (restoring a snapshot with the host GPU can crash the
emulator), with Gboard stylus input and Chrome's first-run screen turned off so that
the sandbox checkout page opens directly. Type with the laptop keyboard; hold the mouse
button to drag the map.

**Window layout under niri.** niri opens new windows as columns on a strip wider than
the screen, so the two emulators would open off-screen. At the end of step 7,
[`scripts/demo/arrange-windows.py`](../scripts/demo/arrange-windows.py) fits three
columns onto one screen: `TOI_Rider` on the left, the demo terminal (the flow log, in
the window titled "TỚI Demo") in the middle and `TOI_Driver` on the right. Each
emulator takes the full screen height at the device's aspect ratio, and the terminal
takes the rest (on a 2048×1280 laptop panel: 550 + 916 + 550 px). Other windows on that
workspace (such as VS Code) move to the right, off-screen. The emulator's detached
toolbars are hidden because xwayland-satellite cannot keep them next to their emulator
(one sometimes covers the other device's screen). On the emulators, swipe up from the
bottom for Home and swipe in from the left or right edge for Back. Outside niri, the
script does not touch any window.

**Typing Vietnamese.** The emulator forwards only ASCII keys, so text composed by an
input method on the laptop (fcitx5/Lotus, Unikey…) never reaches it. On the first run
the script therefore switches each emulator's system language to Vietnamese (about 10
seconds, kept on the emulator's disk); Gboard then uses its Vietnamese keyboard and
composes Telex from the laptop keys: `Phoos Huees` → `phố huế`, `Hoaf Kieems` →
`hoà kiếm`. If accents are missing, turn off Lotus on the laptop (back to a plain
keyboard) so that the keys go straight to Gboard. Accented text can also be pasted:
copy it on the laptop, then long-press the field in the emulator → **Dán** (Paste; the
clipboard is shared).

**GPS at the real location.** In step 7, `TOI_Rider` is placed at the laptop's current
location and `TOI_Driver` about 550 m away. The laptop has no GPS: the position comes
from GeoClue (the operating system's location service), based on nearby Wi-Fi access
points; GeoClue sends the list of access points to the service named in its
configuration (BeaconDB on NixOS). The measured error is about 60 m and a fix takes
about 6 seconds. If only an IP-based estimate is available (tens of kilometers off), or
the position is outside the Vietnam map, the script uses Hoàn Kiếm Lake.
`toi-demo.sh gps` locates both emulators again after you move;
`toi-demo.sh gps LAT,LON` sets a position by hand; `TOI_DEMO_LOCATION=fixed` always
uses Hoàn Kiếm Lake.
