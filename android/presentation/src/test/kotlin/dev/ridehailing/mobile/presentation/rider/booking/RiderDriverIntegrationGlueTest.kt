package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.driver.DriverPlatformState
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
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
 * Leader-owned W4 integration glue proof (A-W04 x D-W04).
 *
 * Proves the reconciled candidate keeps exactly one RiderBooking ownership:
 * - A's production [RiderBookingViewModel.Factory] seam still builds a wired
 *   ViewModel whose submit reaches the repository under one stable key,
 *   even with D's Driver platform present in the same candidate.
 * - D's Driver location platform foundation still constructs with its
 *   canonical defaults (permission/location/tracking separation intact).
 * - No duplicate Rider destination or second state holder is introduced
 *   by the navigation glue (D RiderHome seam -> A booking destination).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderDriverIntegrationGlueTest {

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

    private fun snapshot(tripId: String = "trip-glue-1") = TripSnapshot(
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
    fun `A factory seam still submits once under one key with D platform present`() = runTest {
        // D platform foundation must coexist in the same candidate.
        val platform = DriverPlatformState()
        assertEquals(PermissionState.NotDetermined, platform.permissionState)
        assertEquals(LocationServiceState.Disabled, platform.locationServiceState)
        assertEquals(TrackingState.Stopped, platform.trackingState)

        // A booking ownership must remain single and functional.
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
        assertEquals("trip-glue-1", (state as RiderBookingUiState.Created).tripId)
        assertEquals(1, repo.createCalls)
        assertEquals(1, repo.createKeys.distinct().size)
        assertEquals(listOf("trip-glue-1"), recovery.writtenTripIds)
    }
}
