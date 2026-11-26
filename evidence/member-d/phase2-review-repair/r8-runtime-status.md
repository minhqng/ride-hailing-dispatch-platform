# R8 optimized release runtime and issue #98 (F-06 §30)

## Build

```text
ANDROID_HOME=<sdk> ./gradlew :app:assembleDebug :app:assembleRelease --console=plain
BUILD SUCCESSFUL
```

The repository's AGP optimization DSL (`release { optimization { enable = true } }`) was used unchanged. No keep rule was added, no optimization disabled, no production signing material used. `R8` execution is evidenced by the mapping/configuration/usage outputs and the shrunk APK.

| Artifact | Size | SHA-256 |
|---|---|---|
| `app-release-unsigned.apk` | 41 747 589 | `a75f3d9583e4e0723ca14e3506c22c471f5fb3ebe77bfc7e16fb803c1ab9da17` |
| `app-release-test.apk` (test-signed) | 41 778 360 | `4fd3ceb51d636f961fa13ddf8f3fb4d8875da3fd76c87fcae2c2bb3fb83178e2` |
| `mapping.txt` | 50 940 220 | (artifact, not committed) |
| `configuration.txt` | 65 945 | |
| `usage.txt` | 4 751 192 | |

Test-only signing used a disposable keystore outside Git: `D:/d-phase2-repair-runs/test-release.keystore` (alias `phase2test`), certificate DN `CN=Member D Phase2 Repair Test, OU=Test Only, O=Local, C=VN`, certificate SHA-256 `08D50613B308C19C13721D49165044939FF7BD026C911F69D89A708FDB746C61`; `apksigner verify --print-certs` passed. No production signing material exists in the repository.

## Release packaging checks

- Release merged manifest contains **0** probe/harness activities (`aapt2 dump xmltree`, saved as `platform/r8/release-manifest.txt`).
- Release dex strings contain **0** references to `DriverRecoveryProbeActivity`, `BackgroundFgsProbeActivity`, `PickupPinPersistenceProbeActivity`, `TrackingResizeProofActivity` (debug source set excluded).
- The production Accept adapter is present in the optimized build (`mapping.txt` references the real adapter/authority/store types) and remains wired fail-closed (no debug repositories, no fake authentication, no test verification seam reachable from release).

## Startup smoke (API 36 emulator, isolated)

```text
Clean install of the test-signed release APK (debug app and test APKs uninstalled)

am start -W -n dev.ridehailing.mobile/.MainActivity
  Status: ok
  LaunchState: COLD
  TotalTime: 7163 ms
pidof dev.ridehailing.mobile → 4113 (alive after 5 s)
FATAL EXCEPTION count for the package: 0
topResumedActivity = dev.ridehailing.mobile/.MainActivity
```

The 7163 ms observation is a single cold-start smoke value on a memory-degraded emulator; it is **not** a Macrobenchmark measurement and is not compared with the historical 545 ms claim (unverified, see correction ledger).

## Status

```text
R8_BUILD: PASS
R8_PACKAGING_AND_DEBUG_EXCLUSION: PASS
R8_STARTUP_SMOKE: PASS
R8_FULL_RUNTIME: PARTIAL
ISSUE_98: OPEN
```

Authenticated Rider/Driver flows, DataStore/session, notifications, production FGS and offer/trip/UNKNOWN behavior in release remain unexercised (no authenticated runtime). No W15 performance or Baseline Profile work was started.
