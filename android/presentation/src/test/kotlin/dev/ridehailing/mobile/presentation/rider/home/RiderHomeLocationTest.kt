package dev.ridehailing.mobile.presentation.rider.home

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationException
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFailure
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFix
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Home map hero location proofs. Only a real provider fix may become
 * [RiderHomeLocationState.Available]; denial/unavailable stay explicit and
 * never disturb the canonical active Trip.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeLocationTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeLocationProvider : RiderDeviceLocationProvider {
        var result: Result<RiderDeviceLocationFix> = Result.failure(
            RiderDeviceLocationException(
                RiderDeviceLocationFailure.Timeout,
                "No fix"
            )
        )
        var calls = 0

        override suspend fun currentLocation(timeoutMillis: Long): Result<RiderDeviceLocationFix> {
            calls++
            return result
        }
    }

    private class GatedLabelProvider : RiderHomePlaceLabelProvider {
        val gates = mutableListOf<CompletableDeferred<Result<PlaceLabel>>>()

        override suspend fun labelFor(point: GeoPoint): Result<PlaceLabel> {
            val gate = CompletableDeferred<Result<PlaceLabel>>()
            gates += gate
            return gate.await()
        }
    }

    private class FakeRecovery : RecoveryPreferencesRepository {
        override val activeTripId: Flow<String?> = MutableStateFlow(null)
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)
        override suspend fun setActiveTripId(tripId: String?) = Unit
        override suspend fun setLastRole(role: String?) = Unit
        override suspend fun setSafeUiPreference(preference: String?) = Unit
        override suspend fun clearActiveTripId() = Unit
        override suspend fun clearAll() = Unit
    }

    private class FakeTrip(private val snapshot: TripSnapshot?) : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(snapshot)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = throw UnsupportedOperationException()
    }

    private fun fix(latitude: Double = 10.776, longitude: Double = 106.700) =
        RiderDeviceLocationFix(
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = 6.0,
            capturedAtMillis = 1_000L,
        )

    private fun matchingSnapshot() = TripSnapshot(
        tripId = "trip-home-1",
        state = "MATCHING",
        statusVersion = 2L,
        pickup = GeoPoint(10.776, 106.700),
        dropoff = GeoPoint(10.790, 106.710),
        fareAmountMinor = 120_000L,
        fareCurrency = "VND",
        matchingRound = 1,
        matchingStage = "S0",
        matchingStatus = "OPEN",
        createdAt = "2026-11-27T10:00:00Z",
        lastUpdatedAt = "2026-11-27T10:01:00Z",
    )

    @Test
    fun `real fix becomes available without a default coordinate`() = runTest(dispatcher) {
        val provider = FakeLocationProvider().apply { result = Result.success(fix()) }
        val viewModel = RiderHomeViewModel()
        viewModel.attachDeviceLocationProvider(provider)

        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        advanceUntilIdle()

        val available = viewModel.locationState.value as RiderHomeLocationState.Available
        assertEquals(10.776, available.point.latitude, 0.0)
        assertEquals(106.700, available.point.longitude, 0.0)
        assertEquals(1, provider.calls)
    }

    @Test
    fun `permission denial is an explicit permission state`() = runTest(dispatcher) {
        val provider = FakeLocationProvider().apply {
            result = Result.failure(
                RiderDeviceLocationException(
                    RiderDeviceLocationFailure.PermissionDenied,
                    "Denied"
                )
            )
        }
        val viewModel = RiderHomeViewModel()
        viewModel.attachDeviceLocationProvider(provider)

        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        advanceUntilIdle()

        assertTrue(viewModel.locationState.value is RiderHomeLocationState.PermissionDenied)
    }

    @Test
    fun `provider timeout is an explicit retry state`() = runTest(dispatcher) {
        val viewModel = RiderHomeViewModel()
        viewModel.attachDeviceLocationProvider(FakeLocationProvider())

        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        advanceUntilIdle()

        assertTrue(viewModel.locationState.value is RiderHomeLocationState.Unavailable)
    }

    @Test
    fun `retry after failure can produce a real fix`() = runTest(dispatcher) {
        val provider = FakeLocationProvider()
        val viewModel = RiderHomeViewModel()
        viewModel.attachDeviceLocationProvider(provider)

        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        advanceUntilIdle()
        assertTrue(viewModel.locationState.value is RiderHomeLocationState.Unavailable)

        provider.result = Result.success(fix(latitude = 10.780, longitude = 106.704))
        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        advanceUntilIdle()

        val available = viewModel.locationState.value as RiderHomeLocationState.Available
        assertEquals(10.780, available.point.latitude, 0.0)
        assertEquals(2, provider.calls)
    }

    @Test
    fun `location failure never erases the canonical matching trip`() = runTest(dispatcher) {
        val provider = FakeLocationProvider().apply {
            result = Result.failure(
                RiderDeviceLocationException(
                    RiderDeviceLocationFailure.PermissionDenied,
                    "Denied"
                )
            )
        }
        val viewModel = RiderHomeViewModel(
            tripRepository = FakeTrip(matchingSnapshot()),
            recoveryPreferencesRepository = FakeRecovery()
        )
        viewModel.attachDeviceLocationProvider(provider)

        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        advanceUntilIdle()

        val content = viewModel.uiState.value as RiderHomeUiState.Content
        assertEquals("trip-home-1", content.activeTripId)
        assertEquals("MATCHING", content.activeTripState)
        assertTrue(content.isMatchingTrip)
        assertTrue(viewModel.locationState.value is RiderHomeLocationState.PermissionDenied)
    }

    @Test
    fun `stale reverse label cannot overwrite a newer fix`() = runTest(dispatcher) {
        val location = FakeLocationProvider().apply {
            result = Result.success(fix(latitude = 10.776, longitude = 106.700))
        }
        val labels = GatedLabelProvider()
        val viewModel = RiderHomeViewModel()
        viewModel.attachDeviceLocationProvider(location)
        viewModel.attachPlaceLabelProvider(labels)

        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        dispatcher.scheduler.runCurrent()
        assertEquals(1, labels.gates.size)

        location.result = Result.success(fix(latitude = 20.500, longitude = 100.200))
        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        dispatcher.scheduler.runCurrent()
        assertEquals(2, labels.gates.size)

        // The newer fix finishes first; the older label must be discarded.
        labels.gates[1].complete(Result.success(PlaceLabel("Vị trí mới")))
        dispatcher.scheduler.runCurrent()
        val newer = viewModel.locationState.value as RiderHomeLocationState.Available
        assertEquals("Vị trí mới", newer.label)
        assertEquals(20.500, newer.point.latitude, 0.0)

        labels.gates[0].complete(Result.success(PlaceLabel("Vị trí cũ")))
        dispatcher.scheduler.runCurrent()
        val still = viewModel.locationState.value as RiderHomeLocationState.Available
        assertEquals("A stale label must not repaint the pill", "Vị trí mới", still.label)
        assertEquals(20.500, still.point.latitude, 0.0)
    }

    @Test
    fun `matching card visibility is driven only by the canonical trip state`() {
        assertTrue(RiderHomeUiState.Content(activeTripState = "MATCHING").isMatchingTrip)
        assertTrue(RiderHomeUiState.Content(activeTripState = "matching").isMatchingTrip)
        assertTrue(!RiderHomeUiState.Content(activeTripState = "RECOVERING").isMatchingTrip)
        assertTrue(!RiderHomeUiState.Content(activeTripState = "IN_PROGRESS").isMatchingTrip)
        assertTrue(!RiderHomeUiState.Content().isMatchingTrip)
    }
}
