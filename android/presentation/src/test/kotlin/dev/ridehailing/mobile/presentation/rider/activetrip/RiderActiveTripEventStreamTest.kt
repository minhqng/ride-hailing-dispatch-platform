package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripEventStreamTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun snapshot(
        state: String = "MATCHING",
        version: Long = 3L,
        assigned: Boolean = false
    ) = TripSnapshot(
        tripId = "trip-stream",
        state = state,
        statusVersion = version,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 101000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = if (assigned) "driver-a" else null,
        reservationId = if (assigned) "res-1" else null,
        isPaymentAuthorized = assigned,
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:05:00Z"
    )

    private val prefs = object : RecoveryPreferencesRepository {
        override val activeTripId: Flow<String?> = MutableStateFlow("trip-stream")
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)
        override suspend fun setActiveTripId(tripId: String?) {}
        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() {}
        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean = true
        override suspend fun clearAll() {}
    }

    private class StreamTripRepository(
        var initial: TripSnapshot,
        private val streams: MutableList<() -> Flow<TripStreamEvent>> = mutableListOf()
    ) : TripRepository, TripEventSource {
        val eventRequests = mutableListOf<Pair<String, Boolean>>()
        var attempts = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(initial)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(initial)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent> {
            eventRequests += tripId to asDriver
            val index = attempts.coerceAtMost(streams.lastIndex)
            attempts++
            return streams[index]()
        }
    }

    @Test
    fun `stream reconnects after a transport failure and applies the newer snapshot`() = runTest {
        val repo = StreamTripRepository(
            initial = snapshot(),
            streams = mutableListOf(
                { flow { throw IOException("stream dropped") } },
                { flow { emit(TripStreamEvent.Snapshot(snapshot("IN_PROGRESS", 6, assigned = true))) } }
            )
        )
        val vm = RiderActiveTripViewModel("trip-stream", repo, prefs)
        advanceUntilIdle()

        val state = vm.uiState.value as RiderActiveTripUiState.InProgress
        assertEquals(6L, state.trip.statusVersion)
        assertEquals("driver-a", state.trip.assignedDriverId)
        assertTrue(repo.attempts >= 2)
        assertEquals("trip-stream" to false, repo.eventRequests.first())
    }

    @Test
    fun `terminal streamed snapshot cancels the stream and clears the marker`() = runTest {
        val repo = StreamTripRepository(
            initial = snapshot("IN_PROGRESS", 5, assigned = true),
            streams = mutableListOf(
                { flow { emit(TripStreamEvent.Snapshot(snapshot("COMPLETED", 7, assigned = true))) } }
            )
        )
        val vm = RiderActiveTripViewModel("trip-stream", repo, prefs)
        advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderActiveTripUiState.Completed)
        assertEquals(1, repo.attempts)
        advanceTimeBy(5_000)
        assertEquals(1, repo.attempts)
    }
}
