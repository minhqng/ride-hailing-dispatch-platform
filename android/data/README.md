# `:data`

Implements the `:domain` ports against the backend and the device.

| Package | Contents |
|---|---|
| `auth` | `AuthSessionManager` (single owner of access/refresh tokens, serialized refresh, one 401 retry), DataStore token store, production auth repository and credential provider |
| `remote` | Retrofit services, DTOs, mappers, correlation/credential interceptors, `HttpClientFactory` |
| `trip`, `quote`, `scheduled`, `chat`, `membership` | Trip snapshots and commands, SSE client (`TripEventClient`), quotes, scheduled rides, chat, membership |
| `driver` | Driver state, offers, session recovery, earnings, rating summary, profile |
| `location` | `AndroidLocationSource` (GPS → Network → Passive), bounded buffer, location uploader, `DriverLifecycleSessionStore` |
| `routing` | Valhalla routes through the Gateway `/routing/route` |
| `notification` | FCM installation registration (`PUT/DELETE /notifications/installations/{id}`) |
| `di/DataModule` | Builds OkHttp, Retrofit and DataStore; binds fixture repositories only in debug when requested |

Rules:

- Mutating commands carry a stable operation id, the reservation and the
  expected version. A lost response is treated as unknown and resolved by
  refetching canonical state.
- Driver requests send the server-issued session grant
  (`X-Driver-Session-Epoch` / `X-Driver-Session-Id`). A stale grant is retired
  and recovered once; retired location samples are dropped, not relabelled.
- Tokens and the Driver session store are app-private DataStore files excluded
  from backup. Tokens, PINs and passwords are never logged.
- The SSE call uses its own 45 s read timeout (three server heartbeats).

```bash
./gradlew :data:testDebugUnitTest
```
