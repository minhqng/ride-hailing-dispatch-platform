# TỚI — iOS SwiftUI demo & Live Activity scaffold

> **IMPORTANT — authored on Windows, never compiled.**
> This scaffold was written on Windows. It has **not** been compiled, built, signed, or run, and **no IPA is included**. iOS builds require macOS + Xcode. A Mac is required to generate the project, install it on an iPhone, and verify the code.
>
> A plain `.ipa` cannot be installed on iOS by copying it to a phone. iOS requires a code signature and a provisioning profile that matches the bundle identifier, your Apple team, and the device. Only Xcode, TestFlight, Apple Configurator, an MDM, or a signing service can install a signed build. This repository intentionally contains source code only — not a fake signed app.

TỚI is a Vietnamese ride-hailing demo set in Hà Nội. Tagline: **“Tới nơi, đúng hẹn.”**

The demo is one coherent app, not a screenshot gallery:

- **Rider:** home with a stylised Hà Nội map → destination search → booking confirmation → matching with pulsing map → spring “Đã tìm thấy tài xế” success → driver arriving → in-trip → completion and rating.
- **Driver:** online/offline toggle, offer with a 15-second countdown, pickup, in-trip, and receipt.
- **Live Activity:** real ActivityKit activity with Lock Screen presentation and Dynamic Island layouts (compact leading car, compact trailing ETA, minimal car + dot, expanded status / pickup / dropoff / progress / driver / plate / fare). Stages: `finding`, `driverAssigned`, `arriving`, `inTrip`, `completed`.
- **Fallback:** an in-app Dynamic Island-style pill on the active-trip screen that expands/collapses with a spring. This is for iPhone SE and every device without a Dynamic Island (and for demoing while the app is open).

All copy is Vietnamese, all data is local, and there are no third-party packages, API keys, network calls, or MapKit dependencies.

---

## Requirements

| Item | Requirement |
|---|---|
| Computer | **macOS 13.5 or later** (Xcode 15 requires Ventura 13.5+) |
| IDE | **Xcode 15 or newer** (iOS 17 SDK) |
| Project generator | XcodeGen (`brew install xcodegen`) — or use the manual Xcode fallback below |
| iPhone | iOS **17.0+** |
| Dynamic Island | **iPhone 14 Pro / 14 Pro Max, or any iPhone 15 or newer**. Other iPhones still show the Lock Screen Live Activity and the in-app fallback pill. |
| Signing | A free Apple ID works for direct device installs. Free provisioning is valid for **7 days**, then the app must be rebuilt/reinstalled. An Apple Developer Program membership is optional and provides longer-lived profiles. |
| Simulator | Optional. Xcode’s iPhone 15 Pro simulator can show Live Activities/Dynamic Island, but a physical device is the honest test. |
| Capabilities | None beyond the `NSSupportsLiveActivities` Info.plist key for this local demo. No App Group, Push Notifications, or entitlements file is required. |

If you only have Windows, you can inspect the Swift/XcodeGen source, but you cannot build or install this app.

---

## 1. Generate the Xcode project

1. Copy the `ios/ToiDemo` folder to your Mac.
2. Install/launch Xcode 15+ once so the license and iOS 17 SDK are ready.
3. Install XcodeGen:

   ```bash
   brew install xcodegen
   ```

   If Homebrew is unavailable, see the manual Xcode fallback at the end.

4. (Optional but recommended) Open `project.yml` and choose your own bundle identifiers. Global uniqueness matters for device installs. If you change the app ID, the widget must use the same prefix plus `.widget`:

   ```yaml
   # app target
   PRODUCT_BUNDLE_IDENTIFIER: com.yourname.toidemo
   # widget target
   PRODUCT_BUNDLE_IDENTIFIER: com.yourname.toidemo.widget
   ```

   To avoid re-selecting the team after each generation, also uncomment:

   ```yaml
   DEVELOPMENT_TEAM: "YOUR10CHARTEAMID"
   ```

5. Generate and open:

   ```bash
   cd ios/ToiDemo
   xcodegen generate
   open ToiDemo.xcodeproj
   ```

## 2. Set Development Team / signing

1. In Xcode’s project navigator, select the **ToiDemo** project.
2. Select the **ToiDemo** target → **Signing & Capabilities**.
3. Enable **Automatically manage signing**.
4. Choose your **Team** (your Apple ID personal team is enough). If no team appears, add your Apple ID in **Xcode → Settings → Accounts**.
5. Select the **ToiTripWidget** target → **Signing & Capabilities** → same Team and automatic signing.
6. Keep the widget bundle ID prefixed by the app ID (`<app-id>.widget`). Both targets must use the same team.

> XcodeGen recreates the `.xcodeproj`; manual signing selections live in the project file. If you run `xcodegen generate` again, re-check the team or set `DEVELOPMENT_TEAM` in `project.yml`.

No entitlements file is used. `NSSupportsLiveActivities` is already `true` in `Info.plist`. Do not add capabilities you do not need: a local ActivityKit demo does not require Push Notifications or an App Group.

## 3. Run on an iPhone

1. Connect the iPhone and unlock it. Enable **Developer Mode** if iOS asks: **Settings → Privacy & Security → Developer Mode**, then restart.
2. Select your iPhone as the run destination (not “Any iOS Device”).
3. Press **⌘R**.
4. The first launch is usually blocked with “Untrusted Developer”. On the iPhone open **Settings → General → VPN & Device Management → Developer App → [your Apple ID] → Trust**, then launch TỚI again.
5. Free Apple ID provisioning expires after **7 days**. Reconnect and run again from Xcode to renew.

## 4. Try the demo

**Rider:** tap the search bar or the raised center **Đặt xe** button → choose Lotte Center (or type a destination) → **Đặt xe · 55.000đ** → wait ~2.5 seconds for the driver match. The app requests a real Live Activity at booking.

**Dynamic Island:** leave the app (or lock the screen) during `finding`, `driverAssigned`, `arriving`, `inTrip`, or `completed`. Supported iPhones show the compact and expanded layouts automatically. On an iPhone without Dynamic Island, the Lock Screen Live Activity still appears; on the active-trip screen, use the in-app black pill: tap it to expand pickup/dropoff, driver, plate, progress, and fare.

**Driver:** tap the fifth bottom slot **Tài xế** → the center **Tìm khách** button starts the countdown offer → **Nhận chuyến** → **Đã đến điểm đón** → **Bắt đầu chuyến** → **Hoàn tất chuyến** for the receipt. The two roles share the same demo trip state, so switching roles mid-trip keeps a coherent story.

If the Live Activity does not appear:

- Check **Settings → TỚI → Live Activities** (and Notification settings if shown).
- Keep the app in the foreground when starting a local Live Activity.
- Rebuild after changing signing; an old install with a different bundle ID will not update in place.
- On iOS 17, the Lock Screen shows the activity; Dynamic Island requires supported hardware.

---

## Manual Xcode fallback (if XcodeGen is unavailable or its spec causes trouble)

This `project.yml` is intentionally minimal, but it could not be validated on Windows. If `xcodegen generate` fails, use Xcode directly:

1. **File → New → Project → iOS App**, product name `ToiDemo`, interface **SwiftUI**, language **Swift**, bundle identifier your own (e.g. `com.yourname.toidemo`), save at `ios/ToiDemo` or another folder.
2. Set the app target’s **iOS Deployment Target** to **17.0**. Add the existing app files to the target: `ToiDemoApp.swift`, `Theme.swift`, `TripAttributes.swift`, `TripManager.swift`, `ContentView.swift`, and `Assets.xcassets`. Replace the template `ContentView.swift`/app file if Xcode created one with the same name.
3. Add the `NSSupportsLiveActivities` Boolean key (`YES`) to the app’s Info.plist. A `UILaunchScreen` dictionary with no children is enough.
4. **File → New → Target → Widget Extension**, name `ToiTripWidget`, uncheck any “Include Configuration Intent” option. If Xcode generates template widget files, remove them from the widget target and add the provided `ToiTripWidget.swift`. Add `TripAttributes.swift` to **both** the app and widget targets (Target Membership).
5. Set the widget bundle identifier to the app identifier + `.widget`, deployment target 17.0, and make sure the app embeds the extension (it is embedded automatically by the Xcode template; otherwise add it under **General → Frameworks, Libraries, and Embedded Content** as **Embed & Sign**).
6. Sign both targets with the same Team, select the iPhone, and Run.

Widget extension Info.plist must contain:

```xml
<key>NSExtension</key>
<dict>
    <key>NSExtensionPointIdentifier</key>
    <string>com.apple.widgetkit-extension</string>
</dict>
```

The provided app `Info.plist` and `ToiTripWidget/Info.plist` already include the required keys for the XcodeGen path.

---

## Files

```
ios/ToiDemo/
├── README.md
├── project.yml                         XcodeGen spec
├── ToiDemoApp.swift                    @main SwiftUI app
├── Theme.swift                         palette, wordmark, buttons, shared atoms
├── TripAttributes.swift                shared ActivityAttributes + TripStage
├── TripManager.swift                   local demo state machine + ActivityKit bridge
├── ContentView.swift                   full rider + driver demo UI, fallback island
├── ToiTripWidget.swift                 WidgetKit Live Activity + Dynamic Island
├── Info.plist                          app; NSSupportsLiveActivities = true
├── ToiTripWidget/
│   └── Info.plist                      extension point identifier
└── Assets.xcassets/
    ├── Contents.json
    ├── AppIcon.appiconset/             coral/ink “t” placeholder icon
    └── AccentColor.colorset/           coral accent
```

- **No entitlements files** are included because none are genuinely required for this local Live Activity demo.
- **No IPA** is included. No build or signing success is claimed.
- If you later add remote Live Activity updates, enable the Push Notifications capability, use Activity push tokens, and add server support. That is outside this scaffold.
- The app uses no MapKit, location permission, camera, network, or third-party SDK. The map is a SwiftUI illustration.

## Troubleshooting

- **“No account for team” / “Signing requires a development team”** → add your Apple ID and select it for both targets.
- **Bundle identifier already in use** → change both bundle IDs; keep `<app>.widget`.
- **Widget missing from Dynamic Island** → confirm the app’s `NSSupportsLiveActivities` is included in the built Info.plist, that the extension is embedded, and that the device supports Dynamic Island. Lock Screen Live Activities still appear on unsupported devices.
- **“Untrusted Developer”** → trust the developer certificate in Settings, as above.
- **App stops launching after a week** → free provisioning expired; run from Xcode again.
- **XcodeGen generated a project that will not open** → use the manual fallback; the Swift sources are independent of XcodeGen.

## No-Mac path on Windows (cloud macOS + sideload)

A native iOS app still needs the Apple macOS/Xcode toolchain. There is no iOS
compiler or simulator that runs on Android or Windows. The practical no-Mac
route is:

1. **Build unsigned on a cloud Mac.** This repository includes `codemagic.yaml`
   with the `ios-unsigned-ipa` workflow. Create a free Codemagic account, connect
   this repository, and run that workflow. It generates the project with
   XcodeGen, builds an arm64 device app with code signing disabled, packages
   `Payload/ToiDemo.app` as `ToiDemo-unsigned.ipa`, and uploads it as an artifact.
   A 45-minute macOS build consumes free-tier minutes.
2. **Sign and install from Windows.** Connect the iPhone to Windows, install
   Apple's iTunes/Apple Devices drivers and Sideloadly, drag the unsigned IPA
   into Sideloadly, enter your Apple ID, and let it sign and install. A free
   Apple ID produces a 7-day provisioning profile; reinstall weekly. Sideloadly
   requires the iPhone passcode and "Trust this computer".
3. Open the app and book a ride. For the system Dynamic Island, use an iPhone
   14 Pro/Pro Max or any iPhone 15+ on iOS 17+. Other iPhones get the Lock Screen
   Live Activity and the in-app fallback island.

Caveats:

- An unsigned IPA is **not installable** until a signing service signs it.
- This cannot be done from an Android phone alone; it needs a Windows/macOS
  computer with USB access to the iPhone and an Apple ID.
- GitHub Actions macOS is also configured (`.github/workflows/ios.yml`), but this
  private repository currently fails to start jobs because of GitHub billing
  limits. Codemagic is the free fallback.
- No Swift compile, Codemagic build, signing, or device install has been verified
  from this Windows environment yet.
