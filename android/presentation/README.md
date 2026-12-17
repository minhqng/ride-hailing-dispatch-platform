# `:presentation`

Compose UI layer: screens, ViewModels, immutable UI state and the design system.
Depends on `:domain` only.

| Package | Contents |
|---|---|
| `auth`, `startup`, `account` | Login/register, startup routing, shared account/profile pieces |
| `rider` | Home, booking (map-first form, stops, promo, scheduling), active trip, trip-complete rating, history/receipt, membership, promotions |
| `driver` | Home, offer, trip (guidance with Vietnamese voice, PIN entry, cash confirmation), trips, income, account |
| `chat` | In-trip chat |
| `map`, `geocode` | MapLibre/OpenFreeMap renderer, Nominatim search and reverse geocoding |
| `platform` | Driver tracking coordinator/session, permissions, notification helpers |
| `navigation` | Type-safe routes, Rider/Driver tab shells, root destination resolver |
| `designsystem` | Theme, shared components, error/empty/conflict panels |
| `toi` | TỚI brand components, trip sheet chrome, fare formatting, recent destinations, hotline dialer, About screen |

Conventions:

- ViewModels expose `StateFlow<UiState>`; screens collect with lifecycle and send
  sealed actions. Map SDK, Retrofit and Firebase types never appear in UI state.
- Server state is the source of truth: no optimistic chat, no invented fares,
  ETAs or coordinates. Polling and SSE results are fenced by `statusVersion`.
- Accessibility checks in UI tests fail on warnings and errors.

```bash
./gradlew :presentation:testDebugUnitTest
./gradlew :presentation:connectedDebugAndroidTest   # needs a device
```
