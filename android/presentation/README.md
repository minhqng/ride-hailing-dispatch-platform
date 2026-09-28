# `:presentation`

Android UI layer: Compose screens, ViewModels, immutable `UiState`, and the
design system. Depends on `:domain` abstractions only.

- Depends on: `:domain`.
- Forbidden: concrete `:data` internals, Retrofit/OkHttp, Firebase, map SDK
  models inside state types, mutable authoritative business objects in routes.
- Owner: D (feature screens co-owned with A/B/C vertical owners).
