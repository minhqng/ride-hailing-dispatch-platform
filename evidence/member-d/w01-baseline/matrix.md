# Member D — Week 1 Device & Emulator Matrix Note (D-W01-07)

## 1. Specification & Target Profiles

| Target Profile | OS / API Level | Screen / Form Factor | Status | Verification Scope |
|---|---|---|---|---|
| **Primary Target** | Android 16 / API 36 | Google Pixel 8 (1080x2400, 420dpi) | **EXECUTED NOW** | App install, launch, edge-to-edge drawing, Compose navigation rendering, UI hierarchy verification. |
| **Lower Supported Target** | Android 8.0 / API 26 | Phone (720x1280, 320dpi) | **PLANNED LATER** | Minimum SDK API baseline compatibility, notification channel baseline, java.time desugaring checks. |
| **Adaptive / Large Screen** | Android 16 / API 36 | Resizable / Tablet (`sw600dp+`) | **PLANNED LATER** | Window size class adaptation, orientation changes, split-screen / freeform windowing (W13–W14). |

## 2. Current Execution Evidence (W1)

- **Execution Environment:** Windows 11 host with Android Studio JBR 25 Launcher JVM and Android SDK platform-tools 36.0.0.
- **Active Emulator Device:** `emulator-5554`
- **Device Properties:**
  - `ro.build.version.sdk`: `36`
  - `ro.product.model`: `Pixel 8`
  - `ro.build.version.release`: `16`
- **Execution Proof:**
  - Package: `dev.ridehailing.mobile`
  - Target Activity: `dev.ridehailing.mobile/.MainActivity`
  - APK: `android/app/build/outputs/apk/debug/app-debug.apk`
  - Install Status: `Performing Streamed Install -> Success`
  - Process PID: `7193`
  - UI Dump Verification: Rendered `Ride-Hailing Mobile` with `Android foundation ready` status chip.
