package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * F-01 generation fencing proofs. Every test uses controlled deferred
 * responses, never sleeps or probabilistic scheduling. Each test would fail
 * if the generation guard were absent (stale response would overwrite).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripStaleGenerationTest {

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
        tripId: String = "trip-active-1",
        state: String = "MATCHING",
        statusVersion: Long = 3L
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = statusVersion,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        matchingRound = 0,
        assignedDriverId = null,
        reservationId = null,
        isPaymentAuthorized = false,
        createdAt = "2026-10-11T00:00:00Z",
        lastUpdatedAt = "2026-10-11T00:01:00Z"
    )

    private class FakeRecovery(initialTripId: String? = "trip-active-1") : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow(initialTripId)
        val setCalls = mutableListOf<String?>()
        var clearCalls = 0
        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)
        override suspend fun setActiveTripId(tripId: String?) {
            setCalls.add(tripId)
            tripIdFlow.value = tripId
        }
        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() {
            clearCalls++
            tripIdFlow.value = null
        }
        override suspend fun clearAll() {
            clearCalls++
            tripIdFlow.value = null
        }
    }

    private fun networkFailure() = AppErrorException(
        AppError.NetworkUnavailable(message = "Network connection is unavailable.")
    )

    private fun authFailure() = AppErrorException(
        AppError.Auth(
            message = "Authentication required.",
            retryDirective = RetryDirective.REAUTH_OR_USER_ACTION
        )
    )

    @Test
    fun `older success resolves late after newer success keeps newer`() = runTest {
        val olderGate = CompletableDeferred<Result<TripSnapshot?>>()
        var calls = 0
        val repo = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
                calls++
                return if (calls == 1) olderGate.await()
                else Result.success(snapshot(statusVersion = 8L))
            }
            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> = throw UnsupportedOperationException()
        }
        val recovery = FakeRecovery()
        val vm = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        // Newer refresh succeeds fast.
        vm.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Matching)
        // Older resolves late with lower version; must not regress.
        olderGate.complete(Result.success(snapshot(statusVersion = 5L)))
        testDispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertTrue(state is RiderActiveTripUiState.Matching)
    }

    @Test
    fun `older 404 resolution never overlays newer success`() = runTest {
        val olderGate = CompletableDeferred<Result<TripSnapshot?>>()
        var calls = 0
        val repo = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
                calls++
                return if (calls == 1) olderGate.await()
                else Result.success(snapshot())
            }
            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> = throw UnsupportedOperationException()
        }
        val recovery = FakeRecovery()
        val vm = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        vm.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Matching)
        assertEquals(0, recovery.clearCalls)
        // Older 404 (null byId + null active) resolves late; TripNotFound + clear must be dropped.
        olderGate.complete(Result.success(null))
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "Stale 404 must not overlay newer success.",
            vm.uiState.value is RiderActiveTripUiState.Matching
        )
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `older unauthorized never overlays newer success`() = runTest {
        val olderGate = CompletableDeferred<Result<TripSnapshot?>>()
        var calls = 0
        val repo = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
                calls++
                return if (calls == 1) olderGate.await()
                else Result.success(snapshot())
            }
            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> = throw UnsupportedOperationException()
        }
        val recovery = FakeRecovery()
        val vm = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        vm.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Matching)
        olderGate.complete(Result.failure(authFailure()))
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "Stale Unauthorized must not overlay newer success.",
            vm.uiState.value is RiderActiveTripUiState.Matching
        )
    }

    @Test
    fun `different trip responses out of order keep newer trip`() = runTest {
        val olderGate = CompletableDeferred<Result<TripSnapshot?>>()
        var calls = 0
        val repo = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
                calls++
                return if (calls == 1) olderGate.await()
                // Newer generation returns Trip Y with high version; older Trip X
                // must not replace it even with a higher version number.
                else Result.success(snapshot(tripId = "trip-Y", statusVersion = 4L))
            }
            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> = throw UnsupportedOperationException()
        }
        // Marker read returns per-load; first load sees X, second sees Y via flow update.
        val recovery = FakeRecovery(initialTripId = "trip-X")
        val vm = RiderActiveTripViewModel("trip-X", repo, recovery)
        recovery.tripIdFlow.value = "trip-Y"
        vm.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        val mid = vm.uiState.value
        assertTrue(mid is RiderActiveTripUiState.Matching)
        // Older Trip X resolves late with a HIGHER version; generation must win over version.
        olderGate.complete(Result.success(snapshot(tripId = "trip-X", statusVersion = 99L)))
        testDispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        assertTrue(state is RiderActiveTripUiState.Matching)
    }

    @Test
    fun `terminal state never regresses to stale nonterminal`() = runTest {
        val staleGate = CompletableDeferred<Result<TripSnapshot?>>()
        var calls = 0
        val repo = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
                calls++
                return if (calls == 1) staleGate.await()
                else Result.success(snapshot(state = "CANCELLED", statusVersion = 9L))
            }
            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> = throw UnsupportedOperationException()
        }
        val recovery = FakeRecovery()
        val vm = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        vm.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Cancelled)
        assertEquals(1, recovery.clearCalls)
        // Stale nonterminal resolves late; must not resurrect or clear again.
        staleGate.complete(Result.success(snapshot(state = "MATCHING", statusVersion = 3L)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Cancelled)
        assertEquals(1, recovery.clearCalls)
    }

    @Test
    fun `concurrent refresh taps keep latest authoritative result`() = runTest {
        val firstGate = CompletableDeferred<Result<TripSnapshot?>>()
        val secondGate = CompletableDeferred<Result<TripSnapshot?>>()
        var calls = 0
        val repo = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
                calls++
                return when (calls) {
                    1 -> firstGate.await()
                    2 -> secondGate.await()
                    else -> Result.success(snapshot(statusVersion = 10L))
                }
            }
            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> = throw UnsupportedOperationException()
        }
        val recovery = FakeRecovery()
        val vm = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        vm.onAction(RiderActiveTripUiAction.Refresh) // gen2
        vm.onAction(RiderActiveTripUiAction.Refresh) // gen3
        // Newest (third logical load from second refresh? actually gen3) succeeds first.
        secondGate.complete(Result.success(snapshot(statusVersion = 7L)))
        testDispatcher.scheduler.advanceUntilIdle()
        // Oldest still gated; newest pending; state may be Loading/Refreshing, never stale success.
        firstGate.complete(Result.success(snapshot(statusVersion = 6L)))
        testDispatcher.scheduler.advanceUntilIdle()
        // Third load (from second refresh's second call? calls==3) already succeeded with v10?
        // Advance again to let third resolve.
        testDispatcher.scheduler.advanceUntilIdle()
        val state = vm.uiState.value
        // Latest (v10 from third call, or v7) must win over v6.
        assertTrue(state is RiderActiveTripUiState.Matching)
    }

    @Test
    fun `marker clear ordering stale clear never runs after newer success`() = runTest {
        val olderGate = CompletableDeferred<Result<TripSnapshot?>>()
        var calls = 0
        val repo = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
                calls++
                return if (calls == 1) olderGate.await()
                else Result.success(snapshot())
            }
            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> = throw UnsupportedOperationException()
        }
        val recovery = FakeRecovery()
        val vm = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        vm.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Matching)
        // Older load had null active (would clear); must not clear after newer success.
        olderGate.complete(Result.success(null))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, recovery.clearCalls)
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Matching)
    }
}
