package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupVerificationError
import dev.ridehailing.mobile.domain.trip.PickupVerificationException
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.toAppError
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverTripPickupVerificationTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun trip(
        pickupChallengeId: String? = "challenge-1",
        pickupVerificationState: String? = "ACTIVE",
        statusVersion: Long = 10L
    ) = TripSnapshot(
        tripId = "trip-1",
        state = "READY_TO_START",
        statusVersion = statusVersion,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 185_000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = "driver-1",
        reservationId = "res-1",
        isPaymentAuthorized = true,
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:01:00Z",
        pickupChallengeId = pickupChallengeId,
        pickupVerificationState = pickupVerificationState,
        pickupPinExpiresAt = "2099-12-31T23:59:59Z"
    )

    private class PickupTripRepo(var snapshot: TripSnapshot) : TripRepository {
        var verifyCalls = 0
        var lastPin = ""
        var lastChallengeId = ""
        var lastReservationId = ""
        var readCalls = 0
        var startCalls = 0
        var startChallengeId: String? = null
        var verifyResult: Result<TripSnapshot>? = null
        var nextRead: TripSnapshot? = null
        val readQueue = ArrayDeque<TripSnapshot>()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(snapshot)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(snapshot)

        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> {
            readCalls++
            val queued = readQueue.removeFirstOrNull()
            val next = queued ?: nextRead ?: snapshot
            nextRead = null
            return Result.success(next)
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override suspend fun verifyPickup(
            tripId: String,
            reservationId: String,
            pickupChallengeId: String,
            pin: String
        ): Result<TripSnapshot> {
            verifyCalls++
            lastReservationId = reservationId
            lastChallengeId = pickupChallengeId
            lastPin = pin
            return verifyResult
                ?: Result.failure(UnsupportedOperationException("verify result not scripted"))
        }

        override suspend fun startTrip(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
            pickupChallengeId: String?
        ): Result<TripSnapshot> {
            startCalls++
            startChallengeId = pickupChallengeId
            return Result.success(
                snapshot.copy(state = "IN_PROGRESS", statusVersion = snapshot.statusVersion + 1L)
            )
        }
    }

    private fun invalidPin(remaining: Int) = PickupVerificationException(
        reason = PickupVerificationError.InvalidPin(remaining),
        error = PickupVerificationError.InvalidPin(remaining).toAppError("trip-1"),
        wireCode = "PICKUP_PIN_INVALID"
    )

    @Test
    fun `verified pin unlocks start and start carries the verified challenge id`() = runTest {
        val repo = PickupTripRepo(trip())
        repo.verifyResult = Result.success(
            trip(pickupVerificationState = "VERIFIED", statusVersion = 11L)
        )
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is DriverTripUiState.ReadyToStart)

        viewModel.onAction(DriverTripUiAction.PinChanged("12a34-56"))
        assertEquals(
            "Digits are filtered and capped by the action handler",
            "123456",
            (viewModel.uiState.value as DriverTripUiState.ReadyToStart).pickupPin.digits
        )
        assertTrue(
            "A complete PIN submits without requiring a second tap",
            (viewModel.uiState.value as DriverTripUiState.ReadyToStart).pickupPin.isSubmitting
        )
        advanceUntilIdle()

        assertEquals(1, repo.verifyCalls)
        assertEquals("123456", repo.lastPin)
        assertEquals("challenge-1", repo.lastChallengeId)
        assertEquals("res-1", repo.lastReservationId)
        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertTrue(state.pickupVerificationState.isVerified)
        assertEquals("", state.pickupPin.digits)
        assertNull(state.pickupPin.error)
        assertNull(state.pickupPin.attemptsRemaining)
        assertTrue(viewModel.canStartTrip)

        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(1, repo.startCalls)
        assertEquals("challenge-1", repo.startChallengeId)
        assertTrue(viewModel.uiState.value is DriverTripUiState.InProgress)
    }

    @Test
    fun `wrong pin stays editable and exposes remaining attempts`() = runTest {
        val repo = PickupTripRepo(trip())
        repo.verifyResult = Result.failure(invalidPin(2))
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.PinChanged("000000"))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(PickupVerificationState.Failed("PIN rejected", 2), state.pickupVerificationState)
        assertEquals(DriverTripUiState.PickupPinError.Invalid(2), state.pickupPin.error)
        assertEquals(2, state.pickupPin.attemptsRemaining)
        assertEquals("000000", state.pickupPin.digits)
        assertFalse(state.pickupPin.isSubmitting)
        assertFalse(viewModel.canStartTrip)

        // The button retries the same challenge/PIN after a rejection.
        viewModel.onAction(DriverTripUiAction.PinSubmit)
        advanceUntilIdle()
        assertEquals(2, repo.verifyCalls)
    }

    @Test
    fun `expired challenge refreshes canonical state and keeps expired when unchanged`() = runTest {
        val repo = PickupTripRepo(trip())
        repo.verifyResult = Result.failure(
            PickupVerificationException(
                reason = PickupVerificationError.Expired,
                error = PickupVerificationError.Expired.toAppError("trip-1"),
                wireCode = "PICKUP_CHALLENGE_EXPIRED"
            )
        )
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.PinChanged("123456"))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(PickupVerificationState.Expired, state.pickupVerificationState)
        assertEquals(DriverTripUiState.PickupPinError.Expired, state.pickupPin.error)
        assertEquals("", state.pickupPin.digits)
        assertFalse(viewModel.canStartTrip)
        assertEquals("Expiry re-reads the canonical challenge once", 2, repo.readCalls)
    }

    @Test
    fun `expired challenge with a newly issued id re-arms pin entry`() = runTest {
        val repo = PickupTripRepo(trip())
        repo.verifyResult = Result.failure(
            PickupVerificationException(
                reason = PickupVerificationError.Expired,
                error = PickupVerificationError.Expired.toAppError("trip-1"),
                wireCode = "PICKUP_CHALLENGE_EXPIRED"
            )
        )
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()
        repo.nextRead = trip(pickupChallengeId = "challenge-2", statusVersion = 11L)

        viewModel.onAction(DriverTripUiAction.PinChanged("123456"))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(PickupVerificationState.Unverified, state.pickupVerificationState)
        assertNull(state.pickupPin.error)
        assertEquals("", state.pickupPin.digits)
        assertFalse(viewModel.canStartTrip)

        // The refreshed challenge id is the one used by the next attempt.
        viewModel.onAction(DriverTripUiAction.PinChanged("654321"))
        advanceUntilIdle()
        assertEquals("challenge-2", repo.lastChallengeId)
    }

    @Test
    fun `locked pin disables entry and preserves server retry delay`() = runTest {
        val repo = PickupTripRepo(trip())
        repo.verifyResult = Result.failure(
            PickupVerificationException(
                reason = PickupVerificationError.Locked(30),
                error = PickupVerificationError.Locked(30).toAppError("trip-1"),
                wireCode = "PICKUP_PIN_LOCKED"
            )
        )
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.PinChanged("000000"))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(PickupVerificationState.Locked(30), state.pickupVerificationState)
        assertEquals(DriverTripUiState.PickupPinError.Locked(30), state.pickupPin.error)
        assertEquals("", state.pickupPin.digits)
        assertFalse(viewModel.canStartTrip)
        assertEquals("Lockout does not trigger an immediate refresh", 1, repo.readCalls)
    }

    @Test
    fun `stale assignment failure refreshes and never starts the ride`() = runTest {
        val repo = PickupTripRepo(trip())
        repo.verifyResult = Result.failure(
            PickupVerificationException(
                reason = PickupVerificationError.StaleAssignment("trip-1"),
                error = PickupVerificationError.StaleAssignment("trip-1").toAppError("trip-1"),
                wireCode = "STALE_ASSIGNMENT"
            )
        )
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.PinChanged("123456"))
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(PickupVerificationState.Revoked, state.pickupVerificationState)
        assertTrue(state.pickupPin.error is DriverTripUiState.PickupPinError.StaleAssignment)
        assertEquals("Conflict re-reads canonical state", 2, repo.readCalls)
        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(0, repo.startCalls)
    }

    @Test
    fun `entry fetch picks up a challenge issued after the first trip read`() = runTest {
        val repo = PickupTripRepo(trip(pickupChallengeId = null))
        repo.readQueue.add(trip(pickupChallengeId = null))
        repo.readQueue.add(trip(pickupChallengeId = "challenge-9", statusVersion = 11L))
        repo.verifyResult = Result.success(
            trip(
                pickupChallengeId = "challenge-9",
                pickupVerificationState = "VERIFIED",
                statusVersion = 12L
            )
        )
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()

        assertEquals(2, repo.readCalls)
        assertTrue(viewModel.uiState.value is DriverTripUiState.ReadyToStart)
        viewModel.onAction(DriverTripUiAction.PinChanged("123456"))
        advanceUntilIdle()
        assertEquals("challenge-9", repo.lastChallengeId)
        assertTrue(viewModel.canStartTrip)
    }

    @Test
    fun `canonical verified snapshot unlocks start without a local verify response`() = runTest {
        val repo = PickupTripRepo(
            trip(pickupVerificationState = "VERIFIED", statusVersion = 11L)
        )
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertTrue(state.pickupVerificationState.isVerified)
        assertEquals("challenge-1", (state.pickupVerificationState as PickupVerificationState.Verified).challengeId)
        assertTrue(viewModel.canStartTrip)
        assertEquals(0, repo.verifyCalls)
    }

    @Test
    fun `incomplete pin never dispatches verification`() = runTest {
        val repo = PickupTripRepo(trip())
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.PinChanged("123"))
        viewModel.onAction(DriverTripUiAction.PinSubmit)
        advanceUntilIdle()

        assertEquals(0, repo.verifyCalls)
        assertEquals("123", (viewModel.uiState.value as DriverTripUiState.ReadyToStart).pickupPin.digits)
    }

    @Test
    fun `verification failure is a localized pin error not a global trip error`() = runTest {
        val repo = PickupTripRepo(trip())
        repo.verifyResult = Result.failure(
            PickupVerificationException(
                reason = PickupVerificationError.Unavailable("Network unavailable"),
                error = AppError.NetworkUnavailable(),
                wireCode = null
            )
        )
        val viewModel = DriverTripViewModel("trip-1", "driver-1", "res-1", repo)
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.PinChanged("123456"))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is DriverTripUiState.ReadyToStart)
        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(
            DriverTripUiState.PickupPinError.Failed("Network unavailable"),
            state.pickupPin.error
        )
        assertEquals("123456", state.pickupPin.digits)
    }
}
