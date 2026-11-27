package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * One canonical poll per active-trip screen: 5s without SSE, or a 15s fallback
 * when the SSE channel is healthy. The loop itself is lifecycle-bound, and the
 * ViewModel must still refuse overlapping canonical reads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripAutoRefreshTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun runCurrent() {
        testDispatcher.scheduler.runCurrent()
    }

    private fun snapshot(state: String = "MATCHING", version: Long = 1L) = TripSnapshot(
        tripId = "trip-auto",
        state = state,
        statusVersion = version,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 101000L,
        fareCurrency = "VND",
        matchingRound = 0,
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:05:00Z"
    )

    private class GatedRepository : TripRepository {
        val byIdGates = mutableListOf<CompletableDeferred<Result<TripSnapshot?>>>()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            val gate = CompletableDeferred<Result<TripSnapshot?>>()
            byIdGates.add(gate)
            return gate.await()
        }
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())
    }

    private class StreamingRepository(
        private val initial: TripSnapshot,
        private val release: CompletableDeferred<Unit>
    ) : TripRepository, TripEventSource {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(initial)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent> = flow {
            emit(TripStreamEvent.Heartbeat)
            release.await()
        }
    }

    @Test
    fun `canonical poll intervals follow SSE availability`() {
        assertEquals(5.seconds, RiderActiveTripPollInterval)
        assertEquals(15.seconds, RiderActiveTripSseFallbackInterval)
        assertEquals(5.seconds, riderActiveTripRefreshInterval(eventStreamActive = false))
        assertEquals(15.seconds, riderActiveTripRefreshInterval(eventStreamActive = true))
    }

    @Test
    fun `legacy repository without SSE keeps the fast poll`() = runTest {
        val repository = GatedRepository()
        val viewModel = RiderActiveTripViewModel("trip-auto", repository)
        runCurrent()
        repository.byIdGates[0].complete(Result.success(snapshot()))
        runCurrent()

        assertFalse(viewModel.eventStreamActive.value)
    }

    @Test
    fun `healthy SSE channel marks the fallback interval active`() = runTest {
        val release = CompletableDeferred<Unit>()
        val repository = StreamingRepository(snapshot(), release)
        val viewModel = RiderActiveTripViewModel("trip-auto", repository)
        runCurrent()
        runCurrent()

        assertTrue("an open SSE stream should select the 15s fallback", viewModel.eventStreamActive.value)

        release.complete(Unit)
        runCurrent()
        assertFalse("a closed stream must return to the 5s poll", viewModel.eventStreamActive.value)
    }

    @Test
    fun `poll never overlaps an in-flight canonical read`() = runTest {
        val repository = GatedRepository()
        val viewModel = RiderActiveTripViewModel("trip-auto", repository)
        runCurrent()
        repository.byIdGates[0].complete(Result.success(snapshot()))
        runCurrent()
        val settledCalls = repository.byIdGates.size

        viewModel.onAction(RiderActiveTripUiAction.Poll)
        runCurrent()
        viewModel.onAction(RiderActiveTripUiAction.Poll)
        runCurrent()

        assertEquals(
            "a slow canonical read must delay the next poll instead of duplicating it",
            settledCalls + 1,
            repository.byIdGates.size
        )

        repository.byIdGates.last().complete(Result.success(snapshot()))
        runCurrent()
    }
}
