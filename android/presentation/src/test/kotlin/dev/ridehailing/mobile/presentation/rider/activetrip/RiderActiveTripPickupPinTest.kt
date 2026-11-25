package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.PickupChallenge
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A-W12 PIN lifecycle proofs for [RiderActiveTripViewModel]:
 * read only for the current assignment, clear on assignment/round/state
 * changes, fail closed to Unavailable, and refetch only on explicit refresh.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripPickupPinTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun snapshot(
        tripId: String = "trip-pin-1",
        state: String = "DRIVER_ACCEPTED",
        statusVersion: Long = 5L,
        matchingRound: Int = 1,
        assignedDriverId: String? = "driver-a",
        reservationId: String? = "reservation-a"
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = statusVersion,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        matchingRound = matchingRound,
        assignedDriverId = assignedDriverId,
        reservationId = reservationId,
        createdAt = "2026-11-25T00:00:00Z",
        lastUpdatedAt = "2026-11-25T00:01:00Z"
    )

    private fun challenge(
        pin: String = "123456",
        state: String = "ACTIVE",
        expiresAt: String = "2099-12-31T23:59:59Z"
    ) = PickupChallenge("challenge-1", pin, expiresAt, state)

    private class FakeTripRepository : TripRepository {
        var snapshot: TripSnapshot? = null
        var challengeHandler: suspend (String) -> Result<PickupChallenge> =
            { Result.failure(AppErrorException(AppError.Conflict("No challenge."))) }
        var challengeCalls = 0
        var challengeTripIds = mutableListOf<String>()
        var createCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(snapshot?.takeIf { it.tripId == tripId })

        override suspend fun getPickupChallenge(tripId: String): Result<PickupChallenge> {
            challengeCalls++
            challengeTripIds.add(tripId)
            return challengeHandler(tripId)
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createCalls++
            throw UnsupportedOperationException("Active-trip flow never issues CreateRide")
        }
    }

    private class FakeRecoveryPreferencesRepository(
        initialTripId: String? = null
    ) : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow(initialTripId)
        var cleared = false

        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) {
            tripIdFlow.value = tripId
        }

        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}

        override suspend fun clearActiveTripId() {
            cleared = true
            tripIdFlow.value = null
        }

        override suspend fun clearAll() {
            cleared = true
            tripIdFlow.value = null
        }
    }

    private fun acceptedState(viewModel: RiderActiveTripViewModel): RiderActiveTripUiState.Accepted =
        viewModel.uiState.value as RiderActiveTripUiState.Accepted

    private fun readyState(viewModel: RiderActiveTripViewModel): RiderActiveTripUiState.ReadyToStart =
        viewModel.uiState.value as RiderActiveTripUiState.ReadyToStart

    @Test
    fun `accepted assignment fetches pin into the accepted state`() = runTest(testDispatcher) {
        val repo = FakeTripRepository().apply {
            snapshot = snapshot()
            challengeHandler = { Result.success(challenge("123456")) }
        }
        val viewModel = RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())

        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("trip-pin-1", repo.challengeTripIds.single())
        assertEquals(
            PickupPinUiState.Pin("123456", "2099-12-31T23:59:59Z"),
            acceptedState(viewModel).pickupPin
        )
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `ready-to-start assignment also shows the pin`() = runTest(testDispatcher) {
        val repo = FakeTripRepository().apply {
            snapshot = snapshot(state = "READY_TO_START")
            challengeHandler = { Result.success(challenge("654321")) }
        }
        val viewModel = RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())

        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            PickupPinUiState.Pin("654321", "2099-12-31T23:59:59Z"),
            readyState(viewModel).pickupPin
        )
    }

    @Test
    fun `challenge failure becomes unavailable and is not invented`() = runTest(testDispatcher) {
        val repo = FakeTripRepository().apply {
            snapshot = snapshot()
            challengeHandler = {
                Result.failure(AppErrorException(AppError.Conflict("No current pickup challenge.")))
            }
        }
        val viewModel = RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())

        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(PickupPinUiState.Unavailable, acceptedState(viewModel).pickupPin)
    }

    @Test
    fun `malformed expired or inactive challenges fail closed to unavailable`() = runTest(testDispatcher) {
        val cases = listOf(
            challenge(pin = "12345"),
            challenge(pin = "12a456"),
            challenge(expiresAt = "not-a-timestamp"),
            challenge(expiresAt = "2000-01-01T00:00:00Z"),
            challenge(state = "REVOKED")
        )

        cases.forEach { candidate ->
            val repo = FakeTripRepository().apply {
                snapshot = snapshot()
                challengeHandler = { Result.success(candidate) }
            }
            val viewModel =
                RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())

            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                "challenge ${candidate.pin}/${candidate.state}/${candidate.expiresAt}",
                PickupPinUiState.Unavailable,
                acceptedState(viewModel).pickupPin
            )
        }
    }

    @Test
    fun `pin is never requested for pre-acceptance or terminal states`() = runTest(testDispatcher) {
        listOf(
            snapshot(state = "MATCHING", assignedDriverId = null, reservationId = null),
            snapshot(state = "DRIVER_RESERVED"),
            snapshot(state = "CANCELLED", assignedDriverId = null, reservationId = null),
            snapshot(state = "COMPLETED", assignedDriverId = null, reservationId = null)
        ).forEach { candidate ->
            val repo = FakeTripRepository().apply {
                snapshot = candidate
                challengeHandler = { Result.success(challenge()) }
            }
            val viewModel =
                RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())

            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(0, repo.challengeCalls)
            assertNull((viewModel.uiState.value as RiderActiveTripUiState.Canonical).pickupPinOrNull())
        }
    }

    @Test
    fun `assignment change clears the old pin before the new read lands`() =
        runTest(testDispatcher) {
            val repo = FakeTripRepository().apply {
                snapshot = snapshot(matchingRound = 1)
                challengeHandler = { Result.success(challenge("111111")) }
            }
            val viewModel =
                RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(PickupPinUiState.Pin("111111", "2099-12-31T23:59:59Z"),
                acceptedState(viewModel).pickupPin)

            // New matching round and Driver: the old PIN must detach immediately.
            val newRound = CompletableDeferred<Result<PickupChallenge>>()
            repo.snapshot = snapshot(
                statusVersion = 6L,
                matchingRound = 2,
                assignedDriverId = "driver-b",
                reservationId = "reservation-b"
            )
            repo.challengeHandler = { newRound.await() }
            viewModel.onAction(RiderActiveTripUiAction.Refresh)
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(PickupPinUiState.Loading, acceptedState(viewModel).pickupPin)
            assertEquals(2, repo.challengeCalls)

            newRound.complete(Result.success(challenge("222222")))
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(PickupPinUiState.Pin("222222", "2099-12-31T23:59:59Z"),
                acceptedState(viewModel).pickupPin)
        }

    @Test
    fun `recovering state clears the old pin and never refetches`() = runTest(testDispatcher) {
        val repo = FakeTripRepository().apply {
            snapshot = snapshot(state = "READY_TO_START")
            challengeHandler = { Result.success(challenge("333333")) }
        }
        val viewModel =
            RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(PickupPinUiState.Pin("333333", "2099-12-31T23:59:59Z"),
            readyState(viewModel).pickupPin)

        repo.snapshot = snapshot(
            state = "RECOVERING",
            statusVersion = 7L,
            matchingRound = 2,
            assignedDriverId = null,
            reservationId = null
        )
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value as RiderActiveTripUiState.Recovering
        assertNull(state.pickupPinOrNull())
        assertEquals(1, repo.challengeCalls)
    }

    @Test
    fun `terminal state clears the old pin and never refetches`() = runTest(testDispatcher) {
        val repo = FakeTripRepository().apply {
            snapshot = snapshot()
            challengeHandler = { Result.success(challenge("444444")) }
        }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-pin-1")
        val viewModel = RiderActiveTripViewModel("trip-pin-1", repo, recovery)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(PickupPinUiState.Pin("444444", "2099-12-31T23:59:59Z"),
            acceptedState(viewModel).pickupPin)

        repo.snapshot = snapshot(
            state = "CANCELLED",
            statusVersion = 8L,
            assignedDriverId = null,
            reservationId = null
        )
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value as RiderActiveTripUiState.Cancelled
        assertNull(state.pickupPinOrNull())
        assertEquals(1, repo.challengeCalls)
        assertTrue(recovery.cleared)
    }

    @Test
    fun `refresh retries an unavailable pin read`() = runTest(testDispatcher) {
        val repo = FakeTripRepository().apply {
            snapshot = snapshot()
            challengeHandler = {
                Result.failure(AppErrorException(AppError.Conflict("Challenge not ready.")))
            }
        }
        val viewModel =
            RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(PickupPinUiState.Unavailable, acceptedState(viewModel).pickupPin)
        assertEquals(1, repo.challengeCalls)

        repo.challengeHandler = { Result.success(challenge("555555")) }
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, repo.challengeCalls)
        assertEquals(PickupPinUiState.Pin("555555", "2099-12-31T23:59:59Z"),
            acceptedState(viewModel).pickupPin)
    }

    @Test
    fun `manual refresh forces a fresh authenticated read`() = runTest(testDispatcher) {
        val repo = FakeTripRepository().apply {
            snapshot = snapshot()
            challengeHandler = { Result.success(challenge("666666")) }
        }
        val viewModel =
            RiderActiveTripViewModel("trip-pin-1", repo, FakeRecoveryPreferencesRepository())
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.challengeCalls)

        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, repo.challengeCalls)
        assertEquals(PickupPinUiState.Pin("666666", "2099-12-31T23:59:59Z"),
            acceptedState(viewModel).pickupPin)
    }
}
