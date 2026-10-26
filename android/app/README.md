# `:app`

Composition root and platform entry point. Owns `RideHailingApp`,
`MainActivity`, the root Compose host, and (from W2) DI wiring, role-aware
navigation, and notification/deeplink entry.

- Depends on: `:presentation` + `:data` + `:domain`.
- Contains no domain rules and no business flow.
- Owner: D.

`MainActivity` composes `StartupRecoveryViewModel` with the container's session,
recovery, Trip and Driver repositories. It resolves canonical recovery once per
Activity ViewModel lifetime; the navigation host preserves restored screens and
rechecks the trusted session before applying a startup destination.

Until Identity provides a trusted session, startup remains on authentication.
Recovery pointers and role hints never grant access or start location tracking.
