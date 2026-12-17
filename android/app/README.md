# `:app`

Application module and composition root. Depends on `:presentation`, `:data` and
`:domain`; contains no business rules.

| Path | Role |
|---|---|
| `RideHailingApp`, `di/AppContainer` | Creates the manual DI container (repositories, session manager, tracking session) |
| `MainActivity`, `navigation/` | Single activity, root NavHost, startup recovery (`StartupRecoveryViewModel`) |
| `service/LocationForegroundService` | `location` foreground service that keeps Driver tracking alive while online |
| `notification/` | `ToiFirebaseMessagingService` (FCM token + data messages), `DriverOfferBackgroundNotifier` ("Chuyến mới" notification while the app is in the background), push token source, installation id |
| `src/main/keepRules/` | R8 keep rules |
| `src/qaRelease/` | Network security config and test CA for the `qaRelease` variant |
| `src/debug/` | Cleartext config for emulator endpoints and a host activity for instrumentation tests |

Startup reads the stored session once, refetches canonical Trip/Driver state and
opens the matching screen; recovery pointers never grant access or start
tracking on their own.

## Build variants

| Variant | Package | Endpoints |
|---|---|---|
| `debug` | `dev.ridehailing.mobile` | `-PgatewayBaseUrl` / `-PidentityBaseUrl`, default `http://10.0.2.2:8080/` and `:8081/` |
| `qaRelease` | `dev.ridehailing.mobile.qa` | `-PqaGatewayBaseUrl` / `-PqaIdentityBaseUrl`; `-PqaAllowLoopbackCleartext=true` for USB (`adb reverse`) |
| `release` | `dev.ridehailing.mobile` | `-PgatewayBaseUrl` / `-PidentityBaseUrl`, HTTPS production URLs only |

`release` and `qaRelease` run R8 and an endpoint validation task before
compiling. Signing: `android/keystore.properties` for `release`,
`-PqaStoreFile/-PqaStorePassword/-PqaKeyAlias/-PqaKeyPassword` for `qaRelease`.
See [docs/operations.md](../../docs/operations.md#5-build-apk).

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest   # needs a device
```
