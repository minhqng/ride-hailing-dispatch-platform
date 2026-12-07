package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.error.AppCapability
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Ride rescue is mapped by the backend only when `ReplacementTransport:Enabled`
 * is on, and a default deployment leaves it off. The Driver consequently taps
 * "Không thể đón khách" on a route that does not exist there.
 *
 * The screen must say so honestly instead of reporting a terminal
 * "Resource not found." that a Driver cannot distinguish from a bug, and it must
 * not offer Retry, because re-reading the same Trip cannot create the route.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverTripUnableToPickupTest {

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun snapshot() = TripSnapshot(
        tripId = "trip-rescue",
        state = "DRIVER_ACCEPTED",
        statusVersion = 7,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 101000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = "driver-rescue",
        reservationId = "res-rescue",
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:05:00Z"
    )

    private class RescueRepository(
        private val snapshot: TripSnapshot,
        private val rescueResult: Result<TripSnapshot>
    ) : TripRepository {
        var rescueAttempts = 0
            private set

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override suspend fun reportUnableToPickup(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
            matchingRound: Int
        ): Result<TripSnapshot> {
            rescueAttempts++
            return rescueResult
        }
    }

    private fun viewModel(repo: TripRepository) =
        DriverTripViewModel("trip-rescue", "driver-rescue", "res-rescue", repo)

    @Test
    fun `an unavailable rescue route reads as unavailable in this build, not as a missing resource`() = runTest {
        val repo = RescueRepository(
            snapshot(),
            Result.failure(AppErrorException(AppError.CapabilityUnavailable(
                message = "Ride rescue is not enabled in this deployment.",
                capability = AppCapability.RIDE_RESCUE
            )))
        )
        val vm = viewModel(repo)
        advanceUntilIdle()

        vm.onAction(DriverTripUiAction.RequestUnableToPickup)
        advanceUntilIdle()
        vm.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        val state = vm.uiState.value as DriverTripUiState.Error
        assertFalse(
            "a capability the server does not map must not offer a retry",
            state.canRetry
        )
        assertTrue(
            "the message must name the unavailable feature, was: ${state.message}",
            state.message.contains("chưa khả dụng")
        )
        assertFalse(
            "the message must not read as a generic not-found failure, was: ${state.message}",
            state.message.contains("Resource not found")
        )
        assertEquals(1, repo.rescueAttempts)
    }

    @Test
    fun `an ordinary rescue failure keeps the retryable error surface`() = runTest {
        val repo = RescueRepository(
            snapshot(),
            Result.failure(AppErrorException(AppError.Transient("Server temporarily unavailable (503).")))
        )
        val vm = viewModel(repo)
        advanceUntilIdle()

        vm.onAction(DriverTripUiAction.RequestUnableToPickup)
        advanceUntilIdle()
        vm.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        val state = vm.uiState.value as DriverTripUiState.Error
        assertTrue("an ordinary failure stays correctable by retry", state.canRetry)
        assertEquals("Server temporarily unavailable (503).", state.message)
    }

    @Test
    fun `an unavailable capability is never retried automatically`() = runTest {
        val repo = RescueRepository(
            snapshot(),
            Result.failure(AppErrorException(AppError.CapabilityUnavailable(
                message = "Ride rescue is not enabled in this deployment.",
                capability = AppCapability.RIDE_RESCUE,
                retryDirective = RetryDirective.DO_NOT_RETRY
            )))
        )
        val vm = viewModel(repo)
        advanceUntilIdle()

        vm.onAction(DriverTripUiAction.RequestUnableToPickup)
        advanceUntilIdle()
        vm.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()
        advanceUntilIdle()

        assertEquals("no retry loop may issue a second command", 1, repo.rescueAttempts)
        val state = vm.uiState.value as DriverTripUiState.Error
        assertFalse(state.canRetry)
        // The authoritative Trip is untouched: an absent route never rewrites it.
        assertEquals("trip-rescue", state.lastKnownTrip?.tripId)
    }
}
