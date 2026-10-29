# Member D R8 release foundation — local gate

Historical Build checkpoint for the R8 foundation contributed through PR #67.
This evidence covers the optimized release build only. Signing, publishing,
benchmarks, Baseline Profiles, and any remote CI claim remain W15 scope.

Base commit: `5a3c3d3a2b76cf034ba2bf2e927360fd7f26e271`.
Member D commit: `36dbff9` (authored by `giaback <dlbach2005@gmail.com>`).
Worktree: `/home/minhqng/pre-w12-r8`.
Branch: `leader/pre-w12-r8-release`.

## Change

`android/app/build.gradle.kts` switches release from the legacy
`isMinifyEnabled=false` + `proguardFiles` pair to the AGP 9.4.1 optimization
DSL:

```kotlin
release {
    optimization {
        enable = true
    }
}
```

Debug is unchanged. No project keep rule was added because the gate built and
packaged without one. `android.enableR8.fullMode=false` is absent.

`.github/workflows/android.yml` carries Member D's intended CI verification.
GitHub Actions is billing-blocked for this repository, so it was not executed
and must not be reported as remote CI GREEN.

## Local Release Gate

Script: `scripts/test/verify-r8-release.sh`.

Environment:

```text
Gradle 9.6.0
Launcher JVM 25.0.3 (/opt/android-studio/jbr)
Android SDK /home/minhqng/Android/Sdk
Host Linux 7.3.0
```

Executed on 2026-10-29:

```text
./gradlew :app:assembleRelease --rerun-tasks --no-build-cache --no-daemon
BUILD SUCCESSFUL in 1m 35s
121 actionable tasks: 121 executed
```

Exact task identity present:

```text
> Task :app:minifyReleaseWithR8
```

Artifact verification:

| Check | Result |
|---|---|
| release APK non-empty | PASS — 1,816,542 bytes |
| mapping non-empty | PASS — 38,856,086 bytes |
| mapping header | PASS — `# compiler: R8` |
| `MainActivity` in seeds | PASS |
| APK contains `classes.dex` | PASS |
| APK contains `resources.arsc` | PASS |
| full-mode opt-out absent | PASS |

SHA-256:

```text
1a0519353d171296e311c4d90846b80daae66579a20558acf2b28485a71d5fe9  app-release-unsigned.apk
5da4552099782699e4640a5c8541b38e92062414b52d54fc1836d145428f2125  mapping.txt
1ed8b9fa400f563ad0e51c6beba23ea0db54c98c216d44a8902cdebc42edd96a  seeds.txt
```

## Regression checks

```text
./gradlew :app:assembleDebug                     BUILD SUCCESSFUL
./gradlew testDebugUnitTest --rerun-tasks        BUILD SUCCESSFUL
  app/data/presentation JVM: 610 passed, 0 failed, 0 skipped
./gradlew :domain:test --rerun-tasks             BUILD SUCCESSFUL
  domain JVM: 61 passed, 0 failed, 0 skipped
./gradlew lint                                   BUILD SUCCESSFUL
  app 27 warnings / 0 errors
  presentation 5 warnings / 0 errors
  data 0 warnings / 0 errors
```

## Runtime

`R8_RUNTIME: NOT_RUN`.

The release artifact is unsigned (`app-release-unsigned.apk`); this gate does
not sign or install it. Signing and device/runtime acceptance remain W15
delivery work. No device or emulator result is claimed here even if one is
started later for a separate smoke check.

## Verdict

`R8_RELEASE_BUILD: PASS`.
`R8_RUNTIME: NOT_RUN`.
Remote CI: `NOT_AVAILABLE` (billing-blocked), not GREEN.
