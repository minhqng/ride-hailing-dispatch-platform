package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.DriverLocationSnapshot
import dev.ridehailing.mobile.domain.trip.RouteRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripRoute
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pre-Start assigned-Driver marker identity contract.
 *
 * Canonical requirement: the Rider sees the assigned Driver's current location
 * during live pickup (docs/02 §7.8), and assignment is read from the canonical
 * Trip snapshot rather than from marker presence (docs/05D §2.11). A marker may
 * be delayed or stale, so a stale sample must never win (docs/00 §4.4) and state
 * and location stay separate dimensions (docs/01 §10.4).
 *
 * One rule governs the marker everywhere: a published point or an in-flight read
 * survives only while the refreshed snapshot still carries the same eligible
 * assignment identity. Assignment replacement, assignment loss, a terminal or
 * otherwise ineligible state, or a different Trip invalidates both.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripDriverLocationIdentityTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val pickup = GeoPoint(10.776, 106.700)
    private val dropoff = GeoPoint(10.790, 106.710)

    private fun snapshot(
        state: String = "DRIVER_RESERVED",
        tripId: String = TRIP_ID,
        statusVersion: Long = 4L,
        driverId: String? = "driver-1",
        reservationId: String? = "reservation-1",
        matchingRound: Int = 1,
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = statusVersion,
        pickup = pickup,
        dropoff = dropoff,
        fareAmountMinor = 150_000L,
        fareCurrency = "VND",
        matchingRound = matchingRound,
        assignedDriverId = driverId,
        reservationId = reservationId,
        isPaymentAuthorized = true,
        createdAt = "2026-12-07T02:00:00Z",
        lastUpdatedAt = "2026-12-07T02:01:00Z",
    )

    private fun point(driverId: String, lat: Double, lon: Double) =
        DriverLocationSnapshot(driverId = driverId, point = GeoPoint(lat, lon))

    private class FakeTripRepository : TripRepository {
        var byIdSnapshot: TripSnapshot? = null
        var activeSnapshot: TripSnapshot? = null
        var driverLocationResult: Result<DriverLocationSnapshot?> = Result.success(null)
        var driverLocationCalls = 0
        var driverGate: CompletableDeferred<Unit>? = null

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(activeSnapshot)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(byIdSnapshot)

        override suspend fun getDriverLocation(tripId: String): Result<DriverLocationSnapshot?> {
            driverLocationCalls++
            driverGate?.await()
            return driverLocationResult
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = throw UnsupportedOperationException()
    }

    private class FakeRouteRepository : RouteRepository {
        override suspend fun getRoute(pickup: GeoPoint, dropoff: GeoPoint): Result<TripRoute> =
            Result.failure(UnsupportedOperationException("routing is irrelevant to this contract"))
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

    private fun viewModel(trips: FakeTripRepository) = RiderActiveTripViewModel(
        tripId = TRIP_ID,
        tripRepository = trips,
        recoveryPreferencesRepository = FakeRecovery(),
        routeRepository = FakeRouteRepository(),
    )

    @Test
    fun `pre-start snapshot arriving while the read is in flight keeps the marker`() =
        runTest(dispatcher) {
            val trips = FakeTripRepository().apply {
                byIdSnapshot = snapshot()
                driverLocationResult = Result.success(point("driver-1", 10.780, 106.703))
            }
            val viewModel = viewModel(trips)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Assigned)

            trips.driverGate = CompletableDeferred()
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertNull(
                "The gated read cannot have produced a point yet.",
                viewModel.mapState.value.driverLocation
            )

            // The screen's Poll loop issues the canonical snapshot refresh and the
            // location read on the same tick, so a recurring snapshot lands while
            // the read for this same assignment is still in flight.
            trips.byIdSnapshot = snapshot(statusVersion = 5L)
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()

            trips.driverGate?.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                "A same-assignment snapshot must not invalidate the in-flight read.",
                GeoPoint(10.780, 106.703),
                viewModel.mapState.value.driverLocation?.point
            )
        }

    @Test
    fun `pre-start snapshot arriving after the read completes retains the marker`() =
        runTest(dispatcher) {
            val trips = FakeTripRepository().apply {
                byIdSnapshot = snapshot()
                driverLocationResult = Result.success(point("driver-1", 10.780, 106.703))
            }
            val viewModel = viewModel(trips)
            advanceUntilIdle()

            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertEquals(
                GeoPoint(10.780, 106.703),
                viewModel.mapState.value.driverLocation?.point
            )

            // Same assignment, next recurring snapshot, next read still gated.
            trips.driverGate = CompletableDeferred()
            trips.byIdSnapshot = snapshot(statusVersion = 5L)
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertEquals(
                "A published pre-Start marker must survive a same-assignment snapshot.",
                GeoPoint(10.780, 106.703),
                viewModel.mapState.value.driverLocation?.point
            )

            trips.driverLocationResult =
                Result.success(point("driver-1", 10.786, 106.706))
            trips.driverGate?.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                "The marker must follow the Driver's next recorded position.",
                GeoPoint(10.786, 106.706),
                viewModel.mapState.value.driverLocation?.point
            )
        }

    @Test
    fun `assignment replacement clears the old marker and rejects the old driver response`() =
        runTest(dispatcher) {
            val trips = FakeTripRepository().apply {
                byIdSnapshot = snapshot()
                driverLocationResult = Result.success(point("driver-1", 10.780, 106.703))
            }
            val viewModel = viewModel(trips)
            advanceUntilIdle()
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertEquals(
                GeoPoint(10.780, 106.703),
                viewModel.mapState.value.driverLocation?.point
            )

            // Same Trip, different Driver and reservation.
            trips.driverGate = CompletableDeferred()
            trips.driverLocationResult = Result.success(point("driver-1", 10.799, 106.799))
            trips.byIdSnapshot = snapshot(
                state = "DRIVER_ACCEPTED",
                statusVersion = 6L,
                driverId = "driver-2",
                reservationId = "reservation-2",
            )
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertNull(
                "The previous assignment's marker must not survive replacement.",
                viewModel.mapState.value.driverLocation
            )

            trips.driverGate?.complete(Unit)
            advanceUntilIdle()
            assertNull(
                "A response carrying the previous Driver's identity must be rejected.",
                viewModel.mapState.value.driverLocation
            )
        }

    @Test
    fun `assignment loss clears the marker and issues no further read`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply {
            byIdSnapshot = snapshot()
            driverLocationResult = Result.success(point("driver-1", 10.780, 106.703))
        }
        val viewModel = viewModel(trips)
        advanceUntilIdle()
        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertEquals(
            GeoPoint(10.780, 106.703),
            viewModel.mapState.value.driverLocation?.point
        )

        trips.byIdSnapshot = snapshot(
            state = "MATCHING",
            statusVersion = 6L,
            driverId = null,
            reservationId = null,
        )
        val callsBefore = trips.driverLocationCalls
        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Matching)
        assertNull(
            "A lost assignment must hide the marker.",
            viewModel.mapState.value.driverLocation
        )
        assertEquals(
            "A lost assignment must not issue another location read.",
            callsBefore,
            trips.driverLocationCalls
        )
    }

    @Test
    fun `terminal transition rejects a read that was in flight`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply {
            byIdSnapshot = snapshot()
            driverLocationResult = Result.success(point("driver-1", 10.780, 106.703))
        }
        val viewModel = viewModel(trips)
        advanceUntilIdle()

        trips.driverGate = CompletableDeferred()
        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()
        assertNull(viewModel.mapState.value.driverLocation)

        trips.driverLocationResult = Result.success(point("driver-1", 10.781, 106.704))
        trips.byIdSnapshot = snapshot(state = "COMPLETED", statusVersion = 7L)
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        advanceUntilIdle()

        trips.driverGate?.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Completed)
        assertNull(
            "A coordinate read across a terminal transition must never be published.",
            viewModel.mapState.value.driverLocation
        )
    }

    @Test
    fun `a different trip clears the previous marker and rejects its late read`() =
        runTest(dispatcher) {
            val trips = FakeTripRepository().apply {
                byIdSnapshot = snapshot()
                driverLocationResult = Result.success(point("driver-1", 10.780, 106.703))
            }
            val viewModel = viewModel(trips)
            advanceUntilIdle()
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertEquals(
                GeoPoint(10.780, 106.703),
                viewModel.mapState.value.driverLocation?.point
            )

            // A read for this Trip is still in flight when the canonical lookup
            // reconciles the marker to a different active Trip.
            trips.driverGate = CompletableDeferred()
            trips.driverLocationResult = Result.success(point("driver-1", 10.851, 106.851))
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()

            trips.byIdSnapshot = null
            trips.activeSnapshot = snapshot(
                tripId = "trip-map-2",
                statusVersion = 1L,
                driverId = "driver-9",
                reservationId = "reservation-9",
            )
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertNull(
                "The previous Trip's marker must be cleared on Trip replacement.",
                viewModel.mapState.value.driverLocation
            )

            trips.driverGate?.complete(Unit)
            advanceUntilIdle()
            assertNull(
                "A late read from the previous Trip must be rejected.",
                viewModel.mapState.value.driverLocation
            )
        }

    @Test
    fun `matching trip has no marker and issues no read`() = runTest(dispatcher) {
        val trips = FakeTripRepository().apply {
            byIdSnapshot = snapshot(
                state = "MATCHING",
                driverId = null,
                reservationId = null,
            )
            driverLocationResult = Result.success(point("driver-1", 10.780, 106.703))
        }
        val viewModel = viewModel(trips)
        advanceUntilIdle()

        viewModel.onAction(RiderActiveTripUiAction.Poll)
        advanceUntilIdle()

        assertEquals(0, trips.driverLocationCalls)
        assertNull(viewModel.mapState.value.driverLocation)
    }

    @Test
    fun `in-progress refresh keeps the marker and follows the next recorded point`() =
        runTest(dispatcher) {
            val trips = FakeTripRepository().apply {
                byIdSnapshot = snapshot(state = "IN_PROGRESS")
                driverLocationResult = Result.success(point("driver-1", 10.795, 106.712))
            }
            val viewModel = viewModel(trips)
            advanceUntilIdle()
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertEquals(
                GeoPoint(10.795, 106.712),
                viewModel.mapState.value.driverLocation?.point
            )

            trips.driverGate = CompletableDeferred()
            trips.driverLocationResult = Result.success(point("driver-1", 10.797, 106.714))
            trips.byIdSnapshot = snapshot(state = "IN_PROGRESS", statusVersion = 5L)
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertEquals(
                "The IN_PROGRESS marker keeps its established retention behavior.",
                GeoPoint(10.795, 106.712),
                viewModel.mapState.value.driverLocation?.point
            )

            trips.driverGate?.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                GeoPoint(10.797, 106.714),
                viewModel.mapState.value.driverLocation?.point
            )
        }

    @Test
    fun `a response carrying another driver while the assignment is unchanged is hidden`() =
        runTest(dispatcher) {
            val trips = FakeTripRepository().apply {
                byIdSnapshot = snapshot()
                driverLocationResult = Result.success(point("driver-1", 10.780, 106.703))
            }
            val viewModel = viewModel(trips)
            advanceUntilIdle()
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertEquals(
                GeoPoint(10.780, 106.703),
                viewModel.mapState.value.driverLocation?.point
            )

            // Same Trip and same assignment: only the response identity differs.
            trips.driverLocationResult = Result.success(point("driver-2", 10.799, 106.799))
            viewModel.onAction(RiderActiveTripUiAction.Poll)
            advanceUntilIdle()
            assertNull(
                "A coordinate carrying a foreign Driver identity must never publish.",
                viewModel.mapState.value.driverLocation
            )
        }

    private companion object {
        const val TRIP_ID = "trip-map-1"
    }
}
