# R8 startup smoke — D Phase 2 repair

Verified 2026-11-26 at source checkpoint `526552500ed9b555b82784123a9fc8457b1189d2` on `emulator-5554` (API 36, 1080×1920, density 420).

## Artifact

- Unsigned optimized release APK: `android/app/build/outputs/apk/release/app-release-unsigned.apk`, sha256 `8d2bd202de01c092687f87fd73d3781cf3bcd462eca907ddc5b941ae9fecbb67` (41,747,589 bytes).
- Test-signed APK for the smoke: sha256 `83713d49ac667e1e7a6443744a3ccfe73e2339b1188939cd58805ded4903b23f`. A disposable test-only keystore was used outside Git (`CN=Member D Phase2 Repair Test`); this is not a production signing claim.

## Procedure and result

```text
adb uninstall dev.ridehailing.mobile
adb install -r app-release-test.apk
adb shell am start -W -n dev.ridehailing.mobile/.MainActivity
  Status: ok
  LaunchState: COLD
  TotalTime: 1030 ms
pidof dev.ridehailing.mobile  -> 12492 (alive after 5 s)
topResumedActivity = dev.ridehailing.mobile/.MainActivity
FATAL EXCEPTION count for the package: 0
```

`R8_BUILD: PASS` is already covered by the optimized release build in `jvm-summary.json`; this document adds the startup smoke that was previously `R8_STARTUP_SMOKE: NOT_RUN` for the repair checkpoint.

## Limits

- This is a startup smoke, not a Macrobenchmark or a performance claim.
- Authenticated Rider/Driver flows, DataStore/session behavior, notifications and the production Offer/Accept runtime remain unexercised without live authentication; those are team dependencies.
