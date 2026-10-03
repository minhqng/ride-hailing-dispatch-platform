package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot

/**
 * Deterministic fixture adapter for [TripRepository] used during offline debug testing (D-W03-05).
 * Shaped strictly like Member A's canonical trip-snapshot fixtures.
 *
 * Rules:
 * - Forbidden in Release builds (ARCH-RH-004, docs/05D §7.2 D-W03-06).
 * - Exposes zero fixture-only methods.
 */
class FixtureTripRepository(
    private var fixtureSnapshot: TripSnapshot? = createDefaultMatchingFixture()
) : TripRepository {

    override suspend fun getActiveTrip(): Result<TripSnapshot?> {
        return Result.success(fixtureSnapshot)
    }

    fun setFixtureSnapshot(snapshot: TripSnapshot?) {
        fixtureSnapshot = snapshot
    }

    companion object {
        /**
         * Matches Member A's trip-snapshot-matching.json fixture from origin/feature/A-W03-trip-foundation.
         */
        fun createDefaultMatchingFixture(): TripSnapshot = TripSnapshot(
            tripId = "11111111-1111-1111-1111-111111111111",
            state = "MATCHING",
            statusVersion = 3L,
            pickup = GeoPoint(10.772, 106.698),
            dropoff = GeoPoint(10.818, 106.652),
            fareAmountMinor = 185000L,
            fareCurrency = "VND",
            matchingRound = 0,
            createdAt = "2026-09-30T08:00:00Z",
            lastUpdatedAt = "2026-09-30T08:01:00Z"
        )
    }
}
