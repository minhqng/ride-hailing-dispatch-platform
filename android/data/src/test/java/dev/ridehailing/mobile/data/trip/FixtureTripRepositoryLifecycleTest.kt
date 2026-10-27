package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies lifecycle mutations in [FixtureTripRepository] and honest contract handling in [RealTripRepository] (D-W10-03, D-W10-06).
 */
class FixtureTripRepositoryLifecycleTest {

    private fun createReadyFixture(): TripSnapshot = TripSnapshot(
        tripId = "trip-lifecycle-10",
        state = "READY_TO_START",
        statusVersion = 10L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 150000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = "driver-101",
        reservationId = "res-101",
        isPaymentAuthorized = true,
        createdAt = "2026-10-25T10:00:00Z",
        lastUpdatedAt = "2026-10-25T10:05:00Z"
    )

    @Test
    fun `startTrip successfully transitions READY_TO_START to IN_PROGRESS`() = runTest {
        val repo = FixtureTripRepository()
        repo.setFixtureSnapshot(createReadyFixture())

        val result = repo.startTrip(
            tripId = "trip-lifecycle-10",
            expectedVersion = 10L,
            driverId = "driver-101",
            reservationId = "res-101",
            pickupChallengeId = "ch-101"
        )

        assertTrue(result.isSuccess)
        val snapshot = result.getOrThrow()
        assertEquals("IN_PROGRESS", snapshot.state)
        assertEquals(11L, snapshot.statusVersion)
        assertEquals("driver-101", snapshot.assignedDriverId)
    }

    @Test
    fun `startTrip duplicate replay returns existing IN_PROGRESS snapshot idempotently`() = runTest {
        val repo = FixtureTripRepository()
        repo.setFixtureSnapshot(createReadyFixture().copy(state = "IN_PROGRESS", statusVersion = 11L))

        val result = repo.startTrip(
            tripId = "trip-lifecycle-10",
            expectedVersion = 10L, // older or same expected version
            driverId = "driver-101",
            reservationId = "res-101"
        )

        assertTrue(result.isSuccess)
        val snapshot = result.getOrThrow()
        assertEquals("IN_PROGRESS", snapshot.state)
        assertEquals(11L, snapshot.statusVersion)
    }

    @Test
    fun `startTrip rejects mismatched assignment or non-ready state`() = runTest {
        val repo = FixtureTripRepository()
        repo.setFixtureSnapshot(createReadyFixture())

        // Wrong driver
        val wrongDriver = repo.startTrip(
            tripId = "trip-lifecycle-10",
            expectedVersion = 10L,
            driverId = "intruder-driver",
            reservationId = "res-101"
        )
        assertTrue(wrongDriver.isFailure)
        val err1 = wrongDriver.exceptionOrNull() as? AppErrorException
        assertNotNull(err1)
        assertTrue(err1!!.error is AppError.Conflict)

        // Wrong state (e.g. MATCHING)
        repo.setFixtureSnapshot(createReadyFixture().copy(state = "MATCHING"))
        val wrongState = repo.startTrip(
            tripId = "trip-lifecycle-10",
            expectedVersion = 10L,
            driverId = "driver-101",
            reservationId = "res-101"
        )
        assertTrue(wrongState.isFailure)
        val err2 = wrongState.exceptionOrNull() as? AppErrorException
        assertNotNull(err2)
        assertTrue(err2!!.error is AppError.Conflict)
    }

    @Test
    fun `completeTrip successfully transitions IN_PROGRESS to COMPLETED`() = runTest {
        val repo = FixtureTripRepository()
        repo.setFixtureSnapshot(createReadyFixture().copy(state = "IN_PROGRESS", statusVersion = 11L))

        val result = repo.completeTrip(
            tripId = "trip-lifecycle-10",
            expectedVersion = 11L,
            driverId = "driver-101",
            reservationId = "res-101"
        )

        assertTrue(result.isSuccess)
        val snapshot = result.getOrThrow()
        assertEquals("COMPLETED", snapshot.state)
        assertEquals(12L, snapshot.statusVersion)
    }

    @Test
    fun `completeTrip duplicate replay returns existing COMPLETED snapshot idempotently`() = runTest {
        val repo = FixtureTripRepository()
        repo.setFixtureSnapshot(createReadyFixture().copy(state = "COMPLETED", statusVersion = 12L))

        val result = repo.completeTrip(
            tripId = "trip-lifecycle-10",
            expectedVersion = 11L,
            driverId = "driver-101",
            reservationId = "res-101"
        )

        assertTrue(result.isSuccess)
        val snapshot = result.getOrThrow()
        assertEquals("COMPLETED", snapshot.state)
        assertEquals(12L, snapshot.statusVersion)
    }

    @Test
    fun `completeTrip rejects non IN_PROGRESS state`() = runTest {
        val repo = FixtureTripRepository()
        repo.setFixtureSnapshot(createReadyFixture()) // state is READY_TO_START

        val result = repo.completeTrip(
            tripId = "trip-lifecycle-10",
            expectedVersion = 10L,
            driverId = "driver-101",
            reservationId = "res-101"
        )

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as? AppErrorException
        assertNotNull(err)
        assertTrue(err!!.error is AppError.Conflict)
    }

    @Test
    fun `RealTripRepository preserves unknown outcome when authority is unavailable`() = runTest {
        // Construct RealTripRepository with mock service
        val mockService = object : dev.ridehailing.mobile.data.remote.api.TripApiService {
            override suspend fun getCurrentDriverTrip() = getDriverTripById("trip-1")
            override suspend fun getDriverTripById(tripId: String): retrofit2.Response<dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto> =
                retrofit2.Response.error(503, okhttp3.ResponseBody.create(null, "{\"code\":\"UNKNOWN_OUTCOME\",\"message\":\"Refetch Trip\",\"retryDirective\":\"RECONCILE_EXISTING\"}"))
            override suspend fun startDriverTrip(tripId: String, body: dev.ridehailing.mobile.data.remote.api.DriverTripCommandDto) = getDriverTripById(tripId)
            override suspend fun completeDriverTrip(tripId: String, body: dev.ridehailing.mobile.data.remote.api.DriverTripCommandDto) = getDriverTripById(tripId)
            override suspend fun cancelTrip(tripId: String, body: dev.ridehailing.mobile.data.remote.api.CancelTripRequestDto) = throw NotImplementedError()
            override suspend fun getActiveTrip() = throw NotImplementedError()
            override suspend fun getTripById(tripId: String) = throw NotImplementedError()
            override suspend fun createRide(idempotencyKey: String, body: dev.ridehailing.mobile.data.remote.dto.CreateRideRequestDto) = throw NotImplementedError()
        }
        val realRepo = RealTripRepository(mockService)

        val startResult = realRepo.startTrip("trip-1", 1L, "driver-1", "res-1")
        assertTrue(startResult.isFailure)
        val startErr = startResult.exceptionOrNull() as? AppErrorException
        assertNotNull(startErr)
        assertTrue(startErr!!.error is AppError.UnknownOutcome)

        val completeResult = realRepo.completeTrip("trip-1", 1L, "driver-1", "res-1")
        assertTrue(completeResult.isFailure)
        val completeErr = completeResult.exceptionOrNull() as? AppErrorException
        assertNotNull(completeErr)
        assertTrue(completeErr!!.error is AppError.UnknownOutcome)
    }
}

