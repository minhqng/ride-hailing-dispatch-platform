# W05 Contract Fixture Provenance

- **Originating Service:** Trip Service (Member A, W05)
- **Source:** `backend/src/Services/Trip/Api/TripContracts.cs` (`TripSnapshotDto`) as
  proven by `backend/tests/Trip.Tests/Integration/TripLifecycleApiTests.cs`
  (`CreateRide_ThenGetById_ReturnsCanonicalSnapshotWithAssignmentReference`).
- **Wire rules pinned:** camelCase names; explicit `null` assignment fields on new
  Trips; `isPaymentAuthorized: false` until `MarkPaymentAuthorized`;
  `matchingRound` + `statusVersion` always present.
- **Snapshots Included:**
  - `trip-snapshot-w05-matching.json` (state: MATCHING, null assignment)
  - `trip-snapshot-w05-assigned.json` (state: DRIVER_RESERVED, populated assignment)
- **Integrity Rule:** Hand-pinned to the backend DTO shape; any TripContracts.cs
  rename must update these fixtures and the tests below together.
