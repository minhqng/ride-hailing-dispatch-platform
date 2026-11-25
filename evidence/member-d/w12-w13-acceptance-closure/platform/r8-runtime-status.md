> Historical runtime scope corrected; see [correction ledger](../../phase2-review-repair/historical-evidence-corrections.md). Original bytes are archived.

# R8 optimized release runtime (issue #98)

## Build

Command:

```text
ANDROID_HOME=<sdk> ./gradlew :app:assembleRelease --no-daemon
```

Result: `BUILD SUCCESSFUL`. The repository's AGP optimization DSL
(`release { optimization { enable = true } }`) was used unchanged. No keep rule
was added, no optimization disabled, and no production signing material was
used.

Artifacts (release output, no commit):

```text
unsigned APK : 41,714,821 bytes  sha256 a3cfe06554df040027428dfe5189d91b8bd268b820bcac0c4e70ae4e5d086cd1
test-signed  : 41,745,586 bytes  sha256 588e1f2b70451d79c83d0be3110ec16545f2e6f00e071f3878f8255f60225615
debug APK    : 55,936,220 bytes  sha256 9cd8ce0225da5966f929586bcf3c1ff39aad30df37015b1a355ae1f1998c4d12
mapping.txt  : 50,540,765 bytes
configuration.txt : 65,971 bytes
usage.txt    : present
```

The signed APK was signed with a disposable test keystore created outside the
repository (`D:/d-w12-w13-session-raw/test-release.keystore`, not committed).
Certificate DN: `CN=Member D Phase2 Test, OU=Test Only, O=Local, C=VN`;
certificate SHA-256:
`77181665486e59a8546d36ba94596fa241f812fe57a29da1d49fb31f3158d8ed`.
Real R8 execution is evidenced by the mapping/configuration/usage outputs and
the shrunk APK; `apksigner verify --print-certs` passed.

## Runtime (API 36 emulator, isolated)

```text
Clean install of the test-signed release APK (debug uninstalled first)
Historical 545 ms claim: UNVERIFIED; no retained timing receipt.
PID: 8513; versionName 0.1-foundation
UI: Auth Shell login rendered (Ride-Hailing Mobile, Account Identifier, Sign In)
Interaction: field focus + text input + back; text preserved, no submission
Crash scan: no FATAL EXCEPTION, NoClassDefFoundError, ClassNotFoundException,
            SerializationException, or AndroidRuntime process crash in logcat
```

Raw: `platform/raw/r8/release-runtime.json` and the captured startup artifacts
in the session raw directory.

## Issue #98 matrix

| Criterion | Result |
|---|---|
| Build and test-sign optimized APK | PASS |
| Real R8 execution (mapping/config/usage, shrunk APK) | PASS |
| Clean install | PASS |
| Cold startup | PASS |
| Login screen rendering | PASS |
| Kotlin serialization / Retrofit / ViewModel factory at startup | NOT_RUN (Auth Shell startup does not exercise these paths) |
| Rider navigation / Driver navigation | NOT_RUN (no authenticated session/backend) |
| DataStore recovery / session/logout isolation | NOT_RUN (no authenticated session) |
| Notification/deeplink routing | NOT_RUN (no FCM client) |
| Permission handling / FGS tracking in release | NOT_RUN (debug-only harness is excluded) |
| Offer/Trip states / UNKNOWN rendering | NOT_RUN in release (fixtures are debug-only) |

```text
R8_BUILD: PASS
R8_STARTUP: PASS
R8_FULL_RUNTIME: PARTIAL
```

Issue #98 was left OPEN and unchanged. Release-accessible debug fixtures or a
fake authentication path were not added.
