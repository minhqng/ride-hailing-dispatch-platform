package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Production-composition regression proof for F1 (A-W04 repair).
 *
 * The reviewed defect: the RiderBooking production route built its ViewModel
 * through the nullable standalone-shell path, so no test ever proved the real
 * `AppContainer -> Factory -> ViewModel -> CreateRideUseCase -> TripRepository`
 * seam constructs a functional screen. These tests drive exactly that seam:
 * a factory built with non-null repositories must yield a ViewModel whose
 * submit reaches the injected repository under one stable key. Against the old
 * production path (null dependencies, `canSubmit = false`, submit a no-op)
 * every test below fails.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderBookingViewModelFactoryTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val pickup = GeoPoint(10.772, 106.698)
    private val dropoff = GeoPoint(10.818, 106.652)

    private fun snapshot(tripId: String = "trip-factory-1") = TripSnapshot(
        tripId = tripId,
        state = "MATCHING",
        statusVersion = 1L,
        pickup = pickup,
        dropoff = dropoff,
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        matchingRound = 0,
        createdAt = "2026-10-05T09:00:00Z",
        lastUpdatedAt = "2026-10-05T09:00:00Z"
    )

    private class FakeTripRepository(
        val createOutcomes: ArrayDeque<Result<TripSnapshot>> = ArrayDeque()
    ) : TripRepository {
        val createKeys = mutableListOf<String>()
        var createCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createCalls++
            createKeys.add(idempotencyKey)
            return createOutcomes.removeFirstOrNull()
                ?: Result.failure(AppErrorException(AppError.Validation("No scripted outcome.")))
        }
    }

    private class FakeRecoveryPreferencesRepository : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow<String?>(null)
        val writtenTripIds = mutableListOf<String?>()

        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) {
            writtenTripIds.add(tripId)
            tripIdFlow.value = tripId
        }

        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() {
            tripIdFlow.value = null
        }

        override suspend fun clearAll() {
            tripIdFlow.value = null
        }
    }

    private fun fillValidInput(viewModel: RiderBookingViewModel) {
        viewModel.onAction(RiderBookingUiAction.PickupLatitudeChanged("10.772"))
        viewModel.onAction(RiderBookingUiAction.PickupLongitudeChanged("106.698"))
        viewModel.onAction(RiderBookingUiAction.DropoffLatitudeChanged("10.818"))
        viewModel.onAction(RiderBookingUiAction.DropoffLongitudeChanged("106.652"))
    }

    @Test
    fun `factory builds a wired ViewModel that enables submit on valid input`() = runTest {
        val factory = RiderBookingViewModel.Factory(
            tripRepository = FakeTripRepository(),
            recoveryPreferencesRepository = FakeRecoveryPreferencesRepository()
        )

        val viewModel = factory.create(RiderBookingViewModel::class.java)
        fillValidInput(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()

        // The old null-dependency production path renders canSubmit=false forever.
        val state = viewModel.uiState.value
        assertTrue(state is RiderBookingUiState.Editing)
        assertTrue((state as RiderBookingUiState.Editing).canSubmit)
    }

    @Test
    fun `factory-built ViewModel submit reaches the injected repository under one stable key`() =
        runTest {
            val repo = FakeTripRepository(
                createOutcomes = ArrayDeque(listOf(Result.success(snapshot())))
            )
            val recovery = FakeRecoveryPreferencesRepository()
            val factory = RiderBookingViewModel.Factory(repo, recovery)

            val viewModel = factory.create(RiderBookingViewModel::class.java)
            fillValidInput(viewModel)
            viewModel.onAction(RiderBookingUiAction.SubmitRide)
            testDispatcher.scheduler.advanceUntilIdle()

            val state = viewModel.uiState.value
            assertTrue(state is RiderBookingUiState.Created)
            assertEquals("trip-factory-1", (state as RiderBookingUiState.Created).tripId)
            // Exactly one logical submit reached the repository seam with one key.
            assertEquals(1, repo.createCalls)
            assertEquals(1, repo.createKeys.distinct().size)
            assertEquals(listOf("trip-factory-1"), recovery.writtenTripIds)
        }

    @Test
    fun `factory refuses foreign ViewModel classes`() {
        val factory = RiderBookingViewModel.Factory(
            tripRepository = FakeTripRepository(),
            recoveryPreferencesRepository = FakeRecoveryPreferencesRepository()
        )

        var rejected = false
        try {
            factory.create(dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel::class.java)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }
}
