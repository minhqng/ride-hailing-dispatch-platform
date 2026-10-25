package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.remote.api.CancelTripRequestDto
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.dto.CreateRideRequestDto
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Isolated unit test for [RealTripRepository] verifying honest fail-closed handling
 * for unpublished backend endpoints (docs/05D §14, Member A PR #73 / Member B PR #69 reality).
 */
class RealTripRepositoryTest {

    private val mockService = object : TripApiService {
        override suspend fun cancelTrip(tripId: String, body: CancelTripRequestDto) = throw NotImplementedError()
        override suspend fun getActiveTrip() = throw NotImplementedError()
        override suspend fun getTripById(tripId: String) = throw NotImplementedError()
        override suspend fun createRide(idempotencyKey: String, body: CreateRideRequestDto) = throw NotImplementedError()
        override suspend fun reportUnableToPickup(tripId: String, body: dev.ridehailing.mobile.data.remote.api.UnableToPickupRequestDto) = throw NotImplementedError()
    }

    private val repository = RealTripRepository(mockService)

    @Test
    fun startTrip_failsClosedWithTerminalError() = runTest {
        val result = repository.startTrip(
            tripId = "trip-backend-test",
            expectedVersion = 1L,
            driverId = "driver-1",
            reservationId = "res-1"
        )

        assertTrue(result.isFailure)
        val error = (result.exceptionOrNull() as? AppErrorException)?.error
        assertTrue(error is AppError.Terminal)
        assertEquals(RetryDirective.DO_NOT_RETRY, (error as AppError.Terminal).retryDirective)
        assertTrue(error.message.contains("not yet published"))
    }

    @Test
    fun completeTrip_failsClosedWithTerminalError() = runTest {
        val result = repository.completeTrip(
            tripId = "trip-backend-test",
            expectedVersion = 2L,
            driverId = "driver-1",
            reservationId = "res-1"
        )

        assertTrue(result.isFailure)
        val error = (result.exceptionOrNull() as? AppErrorException)?.error
        assertTrue(error is AppError.Terminal)
        assertEquals(RetryDirective.DO_NOT_RETRY, (error as AppError.Terminal).retryDirective)
        assertTrue(error.message.contains("not yet published"))
    }

    @Test
    fun reportUnableToPickup_failsClosedWithTerminalError() = runTest {
        val result = repository.reportUnableToPickup(
            tripId = "trip-backend-test",
            expectedVersion = 2L,
            driverId = "driver-1",
            reservationId = "res-1",
            matchingRound = 1
        )

        assertTrue(result.isFailure)
        val error = (result.exceptionOrNull() as? AppErrorException)?.error
        assertTrue(error is AppError.Terminal)
        assertEquals(RetryDirective.DO_NOT_RETRY, (error as AppError.Terminal).retryDirective)
        assertTrue(error.message.contains("ReportUnableToPickup endpoint is not yet published"))
    }
}

