# Actual production navigation proof (F-02)

## What is production vs fixture

- Production: `RideHailingNavHost`, `StartupRecoveryCoordinator`, `StartupNavigation`, `DriverGraph`, `DriverHomeScreen`, `DriverTripScreen`, `DriverTripViewModel`, `DriverTrackingSession` coordinator, `LocationForegroundService` observation, real `NavController`.
- Fixture (labelled `fixtureAuthority=true`): `AuthRepository`, `DriverRepository`, `TripRepository`, `DriverOfferRepository`, `DriverAcceptContextRepository` (returns `null` by design). Values come from an on-device seeded scenario JSON, not from the expected/reporting path.

## Observation sequence per campaign

1. Seed unique identities (`UUID.randomUUID()`) for driver, trip, reservation, session; seed the recovery marker unless the scenario requires its absence.
2. Launch the probe; production coordinator resolves the startup plan and validates it (`validateStartupPlan`).
3. Observe pre-kill: startup plan, repository reads, actual destination route + argument, UI texts/buttons, FGS absence, coordinator state, counters.
4. `am force-stop`; verify transport-level process absence (empty `pidof`, exit 1, no stderr); clear logcat.
5. Relaunch without any injected final UI state.
6. Observe production recovery: fresh repository reads, actual `NavController` destination, DriverHome content, active-trip affordance, then tap the real affordance and observe the DriverTrip route argument and trip screen.
7. Compare identities against the independently captured pre-kill baseline; PID must differ; session must persist; FGS must remain absent.

## Post-relaunch route facts

- `POST_RELAUNCH_ROUTE` — `DriverHome` for an authenticated Driver (historical behavior preserved; the coordinator recovers to Driver default and the user opens the trip via the active-trip card).
- `POST_RELAUNCH_CANONICAL_STATE` — Driver/Trip read identities as returned by the repository, with requested vs returned `tripId` compared.
- `USER_NAVIGATION_ACTION` — `View Trip Details` tapped by coordinate on the rendered card.
- `POST_ACTION_ROUTE` — `DriverTrip` with the canonical `tripId` argument.
- `POST_ACTION_TRIP_STATE` — trip screen texts (state chip, trip id, disabled/enabled Start) captured from the live accessibility hierarchy.

No computed-destination string is reported as an observed route; no `DriverTripViewModel` is constructed by the probe with a scenario identity.

## Test injection seam

The probe overrides `AppContainer` members (repositories, session provider, accept context) only inside `app/src/debug`; production composition, release manifest and the release APK contain no such seam (see R8 evidence: debug host/fixture exclusion).
