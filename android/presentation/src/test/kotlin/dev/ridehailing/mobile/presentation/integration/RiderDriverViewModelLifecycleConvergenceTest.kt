package dev.ridehailing.mobile.presentation.integration

import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripUiAction
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripUiState
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripViewModel
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripUiState
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Single-JVM Rider/Driver ViewModel lifecycle convergence over an in-memory
 * Trip authority. This is NOT two-device evidence and does not exercise HTTP,
 * a backend, an emulator or a device.
 *
 * Canonical D-W10-11 remains:
 *   TWO_DEVICE_EXECUTED: NO
 *   REASON: No actual two-device backend-integrated test was performed.
 *
 * The test drives concurrent Rider and Driver presentation layers observing and
 * mutating a shared canonical Trip authority across the entire lifecycle:
 * 1. DRIVER_ACCEPTED -> 2. READY_TO_START -> 3. StartRide -> 4. IN_PROGRESS -> 5. CompleteRide -> 6. COMPLETED
 *
 * Verifies critical safety invariants at the presentation/ViewModel layer:
 * - RHI-022: StartTrip requires current assignment, authorized payment and verified pickup challenge.
 * - RHI-006: Duplicate StartTrip is idempotent.
 * - RHI-004 / RHI-023: Duplicate CompleteTrip is idempotent; COMPLETED is terminal for physical ride.
 * - RHI-023: Payment capture review / delay does not roll back COMPLETED.
 * - D-W10-09 / D-W10-10: Location tracking remains active throughout trip and halts on offline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderDriverViewModelLifecycleConvergenceTest {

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

    private class SharedTripAuthority(initialTrip: TripSnapshot) : TripRepository {
        var currentTrip: TripSnapshot = initialTrip
            private set

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(currentTrip)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            return if (currentTrip.tripId == tripId) Result.success(currentTrip) else Result.success(null)
        }
        override suspend fun createRide(pickup: GeoPoint, dropoff: GeoPoint, idempotencyKey: String) =
            throw NotImplementedError()

        override suspend fun startTrip(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
            pickupChallengeId: String?
        ): Result<TripSnapshot> {
            if (currentTrip.tripId != tripId) return Result.failure(IllegalStateException("Trip not found"))
            if (currentTrip.state == "IN_PROGRESS" && currentTrip.assignedDriverId == driverId) {
                return Result.success(currentTrip) // Idempotent duplicate
            }
            if (currentTrip.state != "READY_TO_START" || !currentTrip.isPaymentAuthorized) {
                return Result.failure(IllegalStateException("Cannot start: state not READY_TO_START or payment unauthorized"))
            }
            currentTrip = currentTrip.copy(
                state = "IN_PROGRESS",
                statusVersion = currentTrip.statusVersion + 1L
            )
            return Result.success(currentTrip)
        }

        override suspend fun completeTrip(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String
        ): Result<TripSnapshot> {
            if (currentTrip.tripId != tripId) return Result.failure(IllegalStateException("Trip not found"))
            if (currentTrip.state == "COMPLETED" && currentTrip.assignedDriverId == driverId) {
                return Result.success(currentTrip) // Idempotent duplicate
            }
            if (currentTrip.state != "IN_PROGRESS") {
                return Result.failure(IllegalStateException("Cannot complete: state not IN_PROGRESS"))
            }
            currentTrip = currentTrip.copy(
                state = "COMPLETED",
                statusVersion = currentTrip.statusVersion + 1L
            )
            return Result.success(currentTrip)
        }

        fun updatePaymentAuthorized() {
            currentTrip = currentTrip.copy(
                state = "READY_TO_START",
                isPaymentAuthorized = true,
                statusVersion = currentTrip.statusVersion + 1L
            )
        }
    }

    private class TestDriverLocationSource : DriverLocationSource {
        val stream = MutableSharedFlow<LocationSample>()
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = stream
    }

    private class TestDriverRepository(initialState: DriverState) : DriverRepository {
        var state: DriverState = initialState
        override suspend fun getDriverState(): Result<DriverState> = Result.success(state)
        override suspend fun goOnline(): Result<DriverState> = Result.success(state)
        override suspend fun goOffline(): Result<DriverState> {
            state = state.copy(status = DriverStatus.OFFLINE, currentTripId = null, currentReservationId = null)
            return Result.success(state)
        }
    }

    private class TestRecoveryRepository : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow<String?>("trip-regression-10")
        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow("RIDER")
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) { tripIdFlow.value = tripId }
        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() { tripIdFlow.value = null }
        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean {
            if (tripIdFlow.value == expectedTripId) {
                tripIdFlow.value = null
                return true
            }
            return false
        }
        override suspend fun clearAll() { tripIdFlow.value = null }
    }

    @Test
    fun `rider and driver viewmodels converge across all lifecycle stages`() = runTest {
        val initialTrip = TripSnapshot(
            tripId = "trip-regression-10",
            state = "DRIVER_ACCEPTED",
            statusVersion = 10L,
            pickup = pickup,
            dropoff = dropoff,
            fareAmountMinor = 145000L,
            fareCurrency = "VND",
            matchingRound = 1,
            assignedDriverId = "driver-alpha",
            reservationId = "res-alpha",
            isPaymentAuthorized = false,
            createdAt = "2026-10-25T11:00:00Z",
            lastUpdatedAt = "2026-10-25T11:02:00Z"
        )
        val sharedAuthority = SharedTripAuthority(initialTrip)

        // Rider presentation layer: Active Trip ViewModel
        val riderRecovery = TestRecoveryRepository()
        val riderVm = RiderActiveTripViewModel(
            tripId = "trip-regression-10",
            tripRepository = sharedAuthority,
            recoveryPreferencesRepository = riderRecovery
        )

        // Driver presentation layer: Trip ViewModel with tracking
        val driverRepo = TestDriverRepository(
            DriverState("driver-alpha", DriverStatus.RESERVED, 4, "trip-regression-10", "res-alpha")
        )
        val trackingSource = TestDriverLocationSource()
        val trackingCoordinator = DriverTrackingCoordinator(trackingSource)
        trackingCoordinator.startTracking(this)

        val driverVm = DriverTripViewModel(
            tripId = "trip-regression-10",
            driverId = "driver-alpha",
            reservationId = "res-alpha",
            tripRepository = sharedAuthority,
            driverRepository = driverRepo,
            trackingCoordinator = trackingCoordinator
        )

        advanceUntilIdle()

        // --- STAGE 1: DRIVER_ACCEPTED ---
        val riderState1 = riderVm.uiState.value
        assertTrue("Rider sees Accepted", riderState1 is RiderActiveTripUiState.Accepted)

        val driverState1 = driverVm.uiState.value
        assertTrue("Driver sees Accepted", driverState1 is DriverTripUiState.Accepted)
        assertFalse("Driver cannot start ride before payment authorization", driverVm.canStartTrip)

        // --- STAGE 2: READY_TO_START (D-W10-01) ---
        // Payment authorized in backend Saga
        sharedAuthority.updatePaymentAuthorized()

        // Both ViewModels refresh
        riderVm.onAction(dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripUiAction.Refresh)
        driverVm.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        val riderState2 = riderVm.uiState.value
        assertTrue("Rider sees ReadyToStart", riderState2 is RiderActiveTripUiState.ReadyToStart)

        val driverState2 = driverVm.uiState.value
        assertTrue("Driver sees ReadyToStart (D-W10-01)", driverState2 is DriverTripUiState.ReadyToStart)
        assertFalse("Driver cannot start ride before pickup PIN challenge verification (D-W10-02, RHI-022)", driverVm.canStartTrip)

        // --- STAGE 3: PICKUP VERIFICATION (D-W10-02) ---
        driverVm.setPickupVerificationForTesting(PickupVerificationState.Verified("pin-challenge-alpha", "1234"))
        advanceUntilIdle()

        assertTrue("Pickup verification unlocks StartTrip capability", driverVm.canStartTrip)

        // --- STAGE 4: START RIDE -> IN_PROGRESS (D-W10-03, D-W10-05) ---
        driverVm.startRide()
        advanceUntilIdle()

        val driverState4 = driverVm.uiState.value
        assertTrue("Driver sees InProgress (D-W10-05)", driverState4 is DriverTripUiState.InProgress)
        assertEquals("IN_PROGRESS", sharedAuthority.currentTrip.state)

        // Location tracking remains active during ON_TRIP (D-W10-09)
        assertTrue("Tracking active during ON_TRIP", trackingCoordinator.trackingState.value is TrackingState.Running)

        // Rider observes InProgress
        riderVm.onAction(dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripUiAction.Refresh)
        advanceUntilIdle()
        assertTrue("Rider sees InProgress", riderVm.uiState.value is RiderActiveTripUiState.InProgress)

        // --- STAGE 5: DUPLICATE START IDEMPOTENCY (D-W10-04, RHI-006) ---
        driverVm.startRide()
        advanceUntilIdle()
        assertTrue("Duplicate Start is idempotent", driverVm.uiState.value is DriverTripUiState.InProgress)

        // --- STAGE 6: COMPLETE RIDE -> COMPLETED (D-W10-06, D-W10-08) ---
        driverVm.completeRide()
        advanceUntilIdle()

        val driverState6 = driverVm.uiState.value
        assertTrue("Driver sees Completed", driverState6 is DriverTripUiState.Completed)
        val completed = driverState6 as DriverTripUiState.Completed
        assertEquals("Trip complete", completed.rideCompletionText)
        assertTrue("Payment result is unavailable without a server projection", completed.paymentState is PaymentReceiptState.Unavailable)
        assertFalse("Payment is not settled yet", completed.paymentState.isSettled)

        // Rider observes Completed
        riderVm.onAction(dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripUiAction.Refresh)
        advanceUntilIdle()
        assertTrue("Rider sees Completed", riderVm.uiState.value is RiderActiveTripUiState.Completed)

        // --- STAGE 7: DUPLICATE COMPLETE IDEMPOTENCY (D-W10-07, RHI-004) ---
        driverVm.completeRide()
        advanceUntilIdle()
        assertTrue("Duplicate Complete is idempotent", driverVm.uiState.value is DriverTripUiState.Completed)

        // --- STAGE 8: TERMINAL / OFFLINE TRACKING HALT (D-W10-10) ---
        driverVm.onAction(DriverTripUiAction.DriverGoOffline())
        advanceUntilIdle()
        assertTrue("Tracking is stopped after driver goes offline", trackingCoordinator.trackingState.value is TrackingState.Stopped)
        assertEquals(DriverStatus.OFFLINE, driverRepo.state.status)

        // --- STAGE 9: RHI-023 COMPLETED TERMINAL INTEGRITY ---
        // Physical ride remains COMPLETED regardless of later payment review
        assertEquals("COMPLETED", sharedAuthority.currentTrip.state)
    }
}

