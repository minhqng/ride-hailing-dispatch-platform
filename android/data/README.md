# `:data`

Data layer: future repository implementations, HTTP clients, DTO mapping,
session storage, DataStore recovery IDs, and platform adapters. Depends on
`:domain` ports only. Intentionally empty until W3 — no network, database,
or platform dependency is added before its feature owner needs it.

- Depends on: `:domain`.
- Forbidden until needed: Retrofit/Ktor, Room, DataStore, Firebase, map SDK.
- Owner: D (platform), A/B/C (vertical repositories).
