# Release Build — TOI Sideload Pilot

Status: **zero-cost sideload pilot**. Release builds are signed with a local
upload key, but R8/minification and resource shrinking are **deliberately
disabled** for now. Debug builds are unchanged.

- Application ID: `dev.ridehailing.mobile`
- Current version: `1.1.0` (`versionCode 2`)
- `minSdk 26`, `targetSdk 36`, `compileSdk 37`
- Release output: `android/app/build/outputs/apk/release/app-release.apk`

## 1. Create the signing key (outside the repo)

Generate a PKCS12 keystore **outside the repository**, for example under
`%TEMP%`. Use a real password from a password manager, not the placeholder
below.

```powershell
keytool -genkeypair `
  -keystore "$env:TEMP\toi-release.keystore" `
  -storetype PKCS12 `
  -alias toi-release `
  -keyalg RSA -keysize 4096 -validity 10000 `
  -storepass "<STORE_PASSWORD>" `
  -keypass "<STORE_PASSWORD>" `
  -dname "CN=TOI Sideload Pilot, OU=Engineering, O=TOI, L=Ho Chi Minh City, ST=Ho Chi Minh, C=VN"
```

PKCS12 uses the same password for the store and the key. `-validity 10000` is
about 27 years. Keep the `.keystore` file out of git — the root `.gitignore`
already excludes `*.jks`, `*.keystore`, and `keystore.properties`.

## 2. Configure `android/keystore.properties`

Copy the template and fill in the real values:

```powershell
Copy-Item android\keystore.properties.example android\keystore.properties
```

```properties
storeFile=C:/Users/leanh/AppData/Local/Temp/opencode/toi-release.keystore
storePassword=<STORE_PASSWORD>
keyAlias=toi-release
keyPassword=<KEY_PASSWORD>
```

Rules:

- Use **forward slashes**; Java properties treats `\` as an escape character.
- `storeFile` may be absolute or relative to `android/`.
- `android/keystore.properties` is gitignored. Never commit it, the keystore,
  or the passwords.
- If the file is missing or incomplete, Gradle logs a warning and produces an
  **unsigned** release APK. Debug builds still work normally.

## 3. Build the release APK

```powershell
$env:ANDROID_HOME = "C:\Users\leanh\Android\Sdk"
cd android
.\gradlew.bat :app:assembleRelease
```

For a physical-device pilot, the defaults (`10.0.2.2`) only work on an
emulator with the backend on the host. Override the backend URLs at build time:

```powershell
.\gradlew.bat :app:assembleRelease `
  -PgatewayBaseUrl=https://api.example.com/ `
  -PidentityBaseUrl=https://identity.example.com/
```

The demo identity password also defaults to a development value; override it
with `-PidentityDemoPassword=<local-only-value>` if the pilot faces real users.

R8 is off, so the APK is large (about 55 MiB) and code is not obfuscated. This
is accepted for the pilot only.

## 4. Verify the signature

```powershell
& "$env:ANDROID_HOME\build-tools\37.0.0\apksigner.bat" verify `
  --print-certs --verbose android\app\build\outputs\apk\release\app-release.apk
```

A good result starts with `Verifies`, reports `v2 scheme: true`, and prints the
certificate DN. Record the certificate SHA-256 digest (public, not a secret)
with the release notes. `apksigner` also fails the command for an unsigned or
broken APK.

Confirm the version from the build metadata or `aapt2`:

```powershell
Get-Content android\app\build\outputs\apk\release\output-metadata.json
```

## 5. Distribute

### Sideload (zero cost)

```powershell
adb install -r android\app\build\outputs\apk\release\app-release.apk
```

Testers must allow "install unknown apps" for their file manager/browser.
Distribute the **release** APK, never a debug APK.

### Firebase App Distribution (free tier)

App Distribution has a free tier and does not require the Play Store
registration fee. Typical flow:

```powershell
firebase appdistribution:distribute android\app\build\outputs\apk\release\app-release.apk `
  --app "<FIREBASE_APP_ID>" `
  --groups "pilot-testers" `
  --release-notes "TOI pilot 1.1.0 (2)"
```

`google-services.json` is intentionally untracked; FCM testing requires the
local file. App Distribution is a distribution channel, not a substitute for
the Play Store.

### Google Play Store (not zero cost)

New app registration is a **one-time US$25** fee, plus review, privacy policy,
data-safety, and (for new apps) AAB requirements. Play App Signing may also
change key management. This is out of scope for the zero-cost pilot and should
be decided before store submission.

## 6. Keystore backup

The signing key is the app's update identity. Losing it means existing
installations cannot receive an in-place update.

- Keep at least two encrypted copies: one password-manager entry and one
  offline/offsite backup.
- Store the keystore and both passwords separately.
- Never commit, email, or paste the keystore/passwords into tickets or chat.
- Do not rotate the key casually after distribution.

## 7. Release checklist

- [ ] `versionCode` incremented for every distributed build; `versionName`
      matches the release notes (`1.1.0` / `2` for this pilot).
- [ ] Release backend URLs passed via `-PgatewayBaseUrl` and
      `-PidentityBaseUrl`; not the emulator defaults.
- [ ] Demo identity password overridden if real users are involved.
- [ ] Manifest permissions reviewed and justified: `INTERNET`, fine/coarse
      location, foreground-service location, notifications, promoted
      notifications.
- [ ] Debug-only activities/probes absent from release; cleartext HTTP not
      enabled in the main manifest (debug adds it).
- [ ] Privacy policy, location disclosure, and data-safety text ready.
- [ ] Fresh-install and upgrade smoke test on **API 35 and API 36** devices.
- [ ] Signature verified with `apksigner`; APK SHA-256 recorded.
- [ ] `git status` shows no keystore, `keystore.properties`,
      `google-services.json`, passwords, or other secrets.
- [ ] R8 remains deferred (known pilot risk); plan to re-enable
      `optimization { enable = true }`, remove the legacy minify flags, and
      re-test before Play submission.

## 8. Troubleshooting

| Symptom | Cause / fix |
| --- | --- |
| `release APK/AAB will be unsigned` warning | `android/keystore.properties` missing or missing one of `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. |
| `Keystore was tampered with, or password was incorrect` | Wrong store password, or `\` path escapes in the properties file. Use forward slashes. |
| `Failed to read key ...` | `keyAlias` does not match the alias used with `keytool -genkeypair`. |
| `SDK location not found` | Set `ANDROID_HOME` (for example `C:\Users\leanh\Android\Sdk`). |
| App cannot reach backend after install | Release was built with emulator defaults, or release URLs are HTTP while cleartext is only enabled in debug. Rebuild with `https://` URLs. |
