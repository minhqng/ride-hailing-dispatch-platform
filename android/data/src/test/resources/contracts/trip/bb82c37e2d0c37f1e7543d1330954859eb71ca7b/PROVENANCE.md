# Contract Test Fixture Provenance

- **Originating Service:** Trip Service (Member A)
- **Source Branch:** `origin/feature/A-W03-trip-foundation`
- **Source Commit SHA:** `bb82c37e2d0c37f1e7543d1330954859eb71ca7b`
- **Source Path:** `backend/tests/Trip.Tests/Fixtures/TripSnapshots/`
- **Snapshots Included:**
  - `trip-snapshot-matching.json` (state: MATCHING, statusVersion: 3)
  - `trip-snapshot-driver-accepted.json` (state: DRIVER_ACCEPTED, statusVersion: 7)
  - `trip-snapshot-recovering.json` (state: RECOVERING, statusVersion: 9)
  - `trip-snapshot-ready-to-start.json` (state: READY_TO_START, statusVersion: 11)
  - `trip-snapshot-completed.json` (state: COMPLETED, statusVersion: 15)
- **Ingestion Date:** 2026-10-03
- **Integrity Rule:** Byte-identical copies for deterministic Android test verification without runtime Git branch dependencies.
