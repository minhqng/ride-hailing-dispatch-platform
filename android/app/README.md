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

DriverTrip navigation constructs a lifecycle-scoped ViewModel using the real container's Trip
and Driver repositories plus the existing tracking coordinator. Startup and Rider routes remain
shared with delivered W09 recovery. Offline failure/UNKNOWN does not navigate away as success.

The backend currently lacks Driver-scoped Trip read, Start/Complete and capture/receipt projection
contracts. Real Start/Complete methods return explicit unavailable errors; production pickup
verification stays unverified. The DriverTrip receipt displays unavailable until a server Payment
result is exposed; Trip completion and authorization alone do not establish capture status. JVM
fixture lifecycle tests do not constitute a real two-device ride or instrumentation execution.
