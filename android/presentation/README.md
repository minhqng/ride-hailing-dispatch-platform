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

Booking bounds the native map to the available window and offers explicit
hide/reload controls alongside manual entry. Typed coordinates are range-checked
for the journey summary without map world-copy normalization; submit retains its
canonical validation. Activity recreation retains Booking input through the
existing ViewModel; renderer disposal/retry does not guarantee camera continuity.
Current quality checks and remaining acceptance gates are recorded in the
[closure evidence](../../evidence/member-d/w14-p0-closure/validation-summary.md).

Shared error, empty and conflict panels scroll in bounded windows and inherit
scrolling when embedded in a scrollable screen. Automated accessibility checks
fail on warnings and errors. The host test engine pin in the
[version catalog](../gradle/libs.versions.toml) addresses concurrent result
collection in AGP's bundled listener; it adds no application runtime dependency.
