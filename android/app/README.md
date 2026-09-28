# `:app`

Composition root and platform entry point. Owns `RideHailingApp`,
`MainActivity`, the root Compose host, and (from W2) DI wiring, role-aware
navigation, and notification/deeplink entry.

- Depends on: `:presentation` + `:data` + `:domain`.
- Contains no domain rules and no business flow.
- Owner: D.
