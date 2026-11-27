package dev.ridehailing.mobile.presentation.rider.home

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingInput
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationException
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFailure
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFix
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationProvider
import kotlinx.coroutines.Dispatchers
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * TỚI Home state proofs: real tier selection, explicit recenter truth and the
 * real reverse-geocoded label seam. No network, sensor or fake coordinate is
 * used; every provider is a deterministic fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderHomeToiStateTest {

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

    private class FakeTrip : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = throw UnsupportedOperationException()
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

    private class FakeLabelProvider(var label: String? = null) : RiderHomePlaceLabelProvider {
        var calls = 0
        override suspend fun labelFor(point: GeoPoint): Result<PlaceLabel> {
            calls++
            return label?.let { Result.success(PlaceLabel(it)) }
                ?: Result.failure(IllegalStateException("No label"))
        }
    }

    private fun fix(latitude: Double = 21.0285, longitude: Double = 105.8538) =
        RiderDeviceLocationFix(
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = 6.0,
            capturedAtMillis = 1_000L
        )

    private fun content(viewModel: RiderHomeViewModel): RiderHomeUiState.Content =
        viewModel.uiState.value as RiderHomeUiState.Content

    @Test
    fun `service tier selection uses only canonical booking tiers and survives refresh`() =
        runTest(dispatcher) {
            val viewModel = RiderHomeViewModel(FakeTrip(), FakeRecovery())
            advanceUntilIdle()
            assertEquals(RiderBookingInput.MOTORBIKE, content(viewModel).selectedServiceTier)

            viewModel.onAction(RiderHomeUiAction.SelectServiceTier(RiderBookingInput.CAR))
            advanceUntilIdle()
            assertEquals(RiderBookingInput.CAR, content(viewModel).selectedServiceTier)

            viewModel.onAction(RiderHomeUiAction.SelectServiceTier("SEDAN"))
            advanceUntilIdle()
            assertEquals(
                "An unknown tier must never become selectable UI state",
                RiderBookingInput.CAR,
                content(viewModel).selectedServiceTier
            )

            viewModel.onAction(RiderHomeUiAction.Refresh)
            advanceUntilIdle()
            assertEquals(
                "A real content refresh must retain the rider's tier selection",
                RiderBookingInput.CAR,
                content(viewModel).selectedServiceTier
            )
        }

    @Test
    fun `real reverse geocode label attaches to the available fix`() = runTest(dispatcher) {
        val location = FakeLocationProvider().apply { result = Result.success(fix()) }
        val labels = FakeLabelProvider("Hà Nội")
        val viewModel = RiderHomeViewModel()
        viewModel.attachDeviceLocationProvider(location)
        viewModel.attachPlaceLabelProvider(labels)

        viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        advanceUntilIdle()

        val available = viewModel.locationState.value as RiderHomeLocationState.Available
        assertEquals("Hà Nội", available.label)
        assertEquals(1, labels.calls)
        assertFalse("Passive lifecycle refresh is not a recenter", available.isRecentered)
    }

    @Test
    fun `recenter chip is true only for an explicit successful recenter`() =
        runTest(dispatcher) {
            val location = FakeLocationProvider().apply { result = Result.success(fix()) }
            val viewModel = RiderHomeViewModel()
            viewModel.attachDeviceLocationProvider(location)

            viewModel.onAction(RiderHomeUiAction.RecenterLocation)
            advanceUntilIdle()

            val recentered = viewModel.locationState.value as RiderHomeLocationState.Available
            assertTrue(recentered.isRecentered)
            assertEquals(1L, recentered.recenterToken)

            viewModel.onAction(RiderHomeUiAction.RefreshLocation)
            advanceUntilIdle()

            val passive = viewModel.locationState.value as RiderHomeLocationState.Available
            assertFalse(passive.isRecentered)
            assertEquals("Passive refresh clears the confirmation token", 0L, passive.recenterToken)
            assertEquals(2, location.calls)

            viewModel.onAction(RiderHomeUiAction.RecenterLocation)
            advanceUntilIdle()
            val secondRecenter = viewModel.locationState.value as RiderHomeLocationState.Available
            assertEquals(
                "Every explicit recenter gets a fresh confirmation token",
                2L,
                secondRecenter.recenterToken
            )
        }

    @Test
    fun `failed recenter does not leak the recentered claim into a later refresh`() =
        runTest(dispatcher) {
            val location = FakeLocationProvider()
            val viewModel = RiderHomeViewModel()
            viewModel.attachDeviceLocationProvider(location)

            viewModel.onAction(RiderHomeUiAction.RecenterLocation)
            advanceUntilIdle()
            assertTrue(viewModel.locationState.value is RiderHomeLocationState.Unavailable)

            location.result = Result.success(fix())
            viewModel.onAction(RiderHomeUiAction.RefreshLocation)
            advanceUntilIdle()

            val available = viewModel.locationState.value as RiderHomeLocationState.Available
            assertFalse(available.isRecentered)
        }

    @Test
    fun `label failure leaves the fix usable without a fabricated place name`() =
        runTest(dispatcher) {
            val location = FakeLocationProvider().apply { result = Result.success(fix()) }
            val viewModel = RiderHomeViewModel()
            viewModel.attachDeviceLocationProvider(location)
            viewModel.attachPlaceLabelProvider(FakeLabelProvider(label = null))

            viewModel.onAction(RiderHomeUiAction.RefreshLocation)
            advanceUntilIdle()

            val available = viewModel.locationState.value as RiderHomeLocationState.Available
            assertEquals(21.0285, available.point.latitude, 0.0)
            assertEquals(null, available.label)
        }
}
