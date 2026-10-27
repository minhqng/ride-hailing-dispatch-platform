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

DriverTrip uses Driver-scoped HTTP reads and lifecycle commands through the configured Gateway.
The shared repository keeps Rider routes for Rider sessions and Driver routes for Driver sessions.
Production pickup stays unverified and Start remains disabled; the server independently rejects
unverified Start. Payment presentation consumes only the safe server projection, retaining
unavailable when evidence is absent. Completion never implies capture. Session invalidation cancels
in-flight work and fences late callbacks; network errors retain the last confirmed Trip reference.
JVM/HTTP fixtures do not constitute live pickup verification or a real two-device ride.
Identity issuance and credential/session provisioning remain external dependencies; no release
fixture or credential fallback is introduced.
