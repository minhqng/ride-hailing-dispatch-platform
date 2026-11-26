# v1.1.0 release assets - test-only

Source: `leader/integration-v1.1` at `114ac5d859bf4589a227e49ac7d7287e6a11b879`
(versionName `1.1.0`, versionCode `2`, package `dev.ridehailing.mobile`).

The APK and mapping files are **not committed**. They are attached to the
GitHub `v1.1.0` release and staged locally under
`C:\Users\leanh\AppData\Local\Temp\opencode\release-v110-assets\`.

| Asset | SHA-256 |
| --- | --- |
| `app-debug.apk` | `420cea8f926ad562d019b7eb66268323063e749033728c69cbc098f592112980` |
| `app-release-test-signed.apk` | `ae5c408e76afe0e985ff9ef26986060c980bac6793456c780222a85d747477db` |
| `app-release-mapping.txt` | `3915da3207f00bf1a5ba464791114ffa233c976ba03d4618ab41633cf0aad5dd` |

Build:

- `:app:assembleDebug` SUCCESS, 29s, ended `2026-11-26T21:08:13+07:00`;
- `:app:assembleRelease` (R8) SUCCESS, 2m04s, ended `2026-11-26T21:10:21+07:00`;
- zipalign 4-byte and APK Signature Scheme v2+v3 verified.

Signing certificate (disposable TEST key, not for production):

- DN: `CN=Ride Hailing v1.1.0 Test, OU=Test Only, O=Local, C=VN`
- SHA-256: `4eb946f3ace9e35e4cb895069f403e2b3fdf7941fd109834bf025e683f0fc2d6`
- keystore kept outside the repository; no production signing material.

No production signing key, Play credential or production identity material is
included. `SHA256.txt` and `BUILD-INFO.txt` are included in this evidence
folder; the binaries themselves stay outside Git.
