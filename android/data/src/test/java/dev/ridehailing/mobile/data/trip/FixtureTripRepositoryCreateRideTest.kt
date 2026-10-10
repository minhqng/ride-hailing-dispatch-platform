package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Fixture adapter proofs for the A-W04 CreateRide extension (debug-only seam).
 */
class FixtureTripRepositoryCreateRideTest {

    @Test
    fun `fixture createRide records the key and answers with the canonical fixture`() = runTest {
        val fixture = FixtureTripRepository()
        val pickup = GeoPoint(10.772, 106.698)
        val dropoff = GeoPoint(10.818, 106.652)

        val snapshot = fixture.createRide(pickup, dropoff, "key-fixture").getOrThrow()

        assertEquals("11111111-1111-1111-1111-111111111111", snapshot.tripId)
        assertEquals(1, fixture.recordedCreateRides.size)
        assertEquals("key-fixture", fixture.recordedCreateRides.first().idempotencyKey)
        assertEquals(pickup, fixture.recordedCreateRides.first().pickup)
    }
}
