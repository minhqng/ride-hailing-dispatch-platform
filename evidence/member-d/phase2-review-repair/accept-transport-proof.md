# Android Accept transport implementation (F-01)

## Layering

| Layer | Type | Purpose |
|---|---|---|
| Domain | `android/domain/.../driver/offer/DriverAcceptCommands.kt` | Command port, durable context/session value types, typed results |
| Data DTO | `android/data/.../remote/dto/DriverAcceptDto.kt` | Exact wire body `operationId, reservationId, matchingRound, expectedVersion, correlationId` and reply `outcome, version?` |
| Data API | `DriverApiService.kt` | `@POST("driver/trips/{tripId}/accept")`, explicit `Authorization` captured per grant, `Response<DriverAcceptResponseDto>` |
| Data adapter | `RealDriverAcceptCommands.kt` | Durable attempt ledger, canonical preflight, dispatch accounting, explicit reconciliation |
| Data authority | `DriverAcceptAuthority.kt` | Binds the credential to one authenticated Driver generation; rejects account switching |
| Data persistence | `DriverAcceptAttemptStore.kt` | DataStore record of operation + reservation + round + version + session; corruption fails closed |
| DI | `DataModule.createDriverAcceptCommands`, `DefaultAppContainer` | Production wiring; no debug repositories |
| Presentation | `DriverOfferViewModel`, `DriverAcceptUiState`, `DriverOfferScreen` | Interaction fencing, honest status text, no invented navigation |

## Production stance (fail-closed)

- `AppContainer.driverAcceptContextRepository` defaults to `DriverAcceptContextRepository { null }` because the team Offer query contract does not supply `reservationId`, `matchingRound`, Driver version and session identity as one current authoritative Offer (B dependency).
- `DataModule.createDriverAcceptCommands(...)` defaults to `NoOpRequestCredentialProvider`; `LifecycleDriverAcceptAuthority.authorization()` therefore returns `null` and no dispatch is possible until an authenticated session credential is wired (C dependency).
- Consequence: the production screen shows `Accept is unavailable until the current offer and session are confirmed.` — the adapter is integrated and release-packaged, but the action cannot mint authority from a cached `tripId` or a local RESERVED label.
- The adapter never sends a Driver identity; the server derives the actor from the subject and requires session claims.

## Wire behavior verified by tests

`RealDriverAcceptCommandsTest` (MockWebServer, real Retrofit service and adapter code):

1. request path/body contains exactly the five command fields and the captured `Authorization` header;
2. `Applied`/`Replay` map to `Acknowledged`, never to Trip success;
3. `ValidationFailure/Unauthorized/NotFound/Conflict` map to typed rejections;
4. malformed or incomplete 200 replies stay `Unknown` with the original identity;
5. concurrent submits dispatch once and keep one operation;
6. lost reply never replays; reconciliation converges from canonical Driver/Trip reads;
7. timeout retains identity; explicit reconciliation does not resend;
8. session replacement/logout fences pending work, late acknowledgement discarded;
9. stale version/reservation/round cannot dispatch;
10. a newer canonical round resolves old uncertainty without Accepting the new reservation;
11. changed reservation without a conclusive canonical transition stays `Unknown`.

`DriverAcceptInteractionTest` (ViewModel):

- double tap/concurrent check ⇒ one dispatch;
- retry reconciles the same `Unknown` operation without another dispatch;
- incomplete production offer context cannot dispatch;
- changed reservation/round/version/session before tap cannot dispatch;
- logout fences a late completion;
- relaunch reconciles a pending operation without resending;
- acknowledgement stays distinct from unconfirmed Trip;
- a query-only Offer with a different `tripId` cannot enable Accept.

## Dispatch observability

`DriverAcceptCommands.dispatchCount` is a `StateFlow<Int>` incremented immediately before the API call boundary in `RealDriverAcceptCommands.submit` (line 52); reads and UI events never increment it. Recovery proofs consume the same counter from the probe.
