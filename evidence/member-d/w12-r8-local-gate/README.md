# Member D R8 release foundation — local gate

Historical Build checkpoint for the R8 foundation contributed through PR #67.
This evidence covers the optimized release build only. Signing, publishing,
benchmarks, Baseline Profiles, and any remote CI claim remain W15 scope.

Base commit: `5a3c3d3a2b76cf034ba2bf2e927360fd7f26e271`.
Member D commit: `36dbff9` (authored by `giaback <dlbach2005@gmail.com>`).
Leader gate/evidence fixes: separate commit after `36dbff9`.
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
packaged without one. `android.enableR8.fullMode=false` is absent. Keep-rule
adequacy under runtime reflection is still unproven until W15 device proof; the
gate proves compilation, shrinking and packaging only.

`.github/workflows/android.yml` carries the intended CI verification. GitHub
Actions is billing-blocked for this repository, so it was not executed and must
not be reported as remote CI GREEN. The workflow assertions mirror this local
gate, including `configuration.txt`/`usage.txt` shrinking proof.

## Local Release Gate

Script: `scripts/test/verify-r8-release.sh`.

The script requires `JAVA_HOME` and `ANDROID_HOME` and fails with an actionable
message instead of silently using a host-specific toolchain. Reproduction:

```text
JAVA_HOME=<JDK 17+> ANDROID_HOME=<Android SDK> ./scripts/test/verify-r8-release.sh
```

Environment used for this record:

```text
Gradle 9.6.0
Launcher JVM 25.0.3 (/opt/android-studio/jbr)
Android SDK /home/minhqng/Android/Sdk
Host Linux 7.3.0
```

The CI workflow intentionally uses JDK 17. Local execution on JDK 25 is a
toolchain divergence; it is not remote CI proof. Only the Gradle/AGP/R8 output
is claimed here.

Executed on 2026-10-29 with `EXIT=0`:

```text
== 1/4 optimized release build ==
./gradlew :app:assembleRelease --rerun-tasks --no-build-cache --no-daemon
BUILD SUCCESSFUL in 1m 29s
121 actionable tasks: 121 executed
```

Full invocation and output are retained at
`android/build/r8-local-gate.log` (build output, intentionally not committed).
The first log line records the exact invocation.

Exact task identity present (`grep -Fxq`):

```text
> Task :app:minifyReleaseWithR8
```

Artifact verification:

| Check | Result |
|---|---|
| exactly one release APK | PASS |
| release APK non-empty | PASS — 1,816,542 bytes |
| mapping non-empty | PASS — 38,856,086 bytes |
| mapping header | PASS — `# compiler: R8` |
| `MainActivity` in seeds | PASS |
| optimize config applied | PASS — `proguard-android-optimize.txt` |
| `-dontoptimize` absent | PASS |
| application classes removed | PASS — `usage.txt` contains removed `dev.ridehailing.*` |
| APK contains `classes.dex` | PASS |
| APK contains `resources.arsc` | PASS |
| full-mode opt-out absent | PASS |

SHA-256 (this run):

```text
1a0519353d171296e311c4d90846b80daae66579a20558acf2b28485a71d5fe9  app-release-unsigned.apk
5da4552099782699e4640a5c8541b38e92062414b52d54fc1836d145428f2125  mapping.txt
75e5895c7f1a34af6bdd6188cfc2e25fcccb10e3d95549c0369e2fe1a2dc5ca9  seeds.txt
0a5a0c663bf3971dc37c4a7dfb4b0e38b53340808b1168b249c9ecc3342eaf24  configuration.txt
e6cf9131f2e0646f1b69d5ca33f33fedc4336c1d33f4aa1fa048a8364bd9c230  usage.txt
```

## Regression checks

```text
./gradlew :app:assembleDebug                     BUILD SUCCESSFUL
./gradlew testDebugUnitTest --rerun-tasks        BUILD SUCCESSFUL
  root task covers app/data/presentation JVM: 610 passed, 0 failed, 0 skipped
  (app 28, data 190, presentation 392)
./gradlew :domain:test --rerun-tasks             BUILD SUCCESSFUL
  domain JVM: 61 passed, 0 failed, 0 skipped
./gradlew lint --rerun-tasks                     BUILD SUCCESSFUL
  app 27 warnings / 0 errors
  presentation 5 warnings / 0 errors
  data 0 warnings / 0 errors
```

The root `testDebugUnitTest` task is used so data and presentation tests are
not silently skipped. The script reruns lint and tests instead of accepting
cached results.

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
