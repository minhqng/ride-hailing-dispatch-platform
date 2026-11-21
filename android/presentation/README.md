# `:presentation`

Android UI layer: Compose screens, ViewModels, immutable `UiState`, and the
design system. Depends on `:domain` abstractions only.

- Depends on: `:domain`.
- Forbidden: concrete `:data` internals, Retrofit/OkHttp, Firebase, map SDK
  models inside state types, mutable authoritative business objects in routes.
- Owner: D (feature screens co-owned with A/B/C vertical owners).

Rider Booking uses a native MapLibre/OpenFreeMap renderer in `map/` for
pickup/dropoff input. Provider types stay inside that adapter; the existing
Booking ViewModel/domain use case owns submission and same-key reconciliation.
The coordinate form remains available when the map cannot load. Style readiness
does not prove that visible tiles finished rendering. Setup, reproducible checks,
test-seam limitations and remaining platform work are recorded in the
[contribution handoff](../../evidence/member-d/w14-packaging/verification.md).
