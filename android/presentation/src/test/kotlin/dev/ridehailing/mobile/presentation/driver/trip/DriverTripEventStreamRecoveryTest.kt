package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
 * The Driver Trip screen has no polling loop, so the snapshot stream is its only
 * snapshot source. Two consequences are pinned here:
 *
 * 1. a reconnect must re-read the canonical Driver Trip before resubscribing -
 *    otherwise a subscription that was down across a transition resumes into a
 *    stale view, and nothing else can correct it;
 * 2. a transport that implements the event-source port but holds no stream
 *    endpoint must stop the loop instead of being retried with backoff forever.
 *
 * The refetched value and the streamed frames share one monotonic
 * `statusVersion` fence, so a delayed frame cannot overwrite the newer
 * authoritative read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverTripEventStreamRecoveryTest {

    private companion object {
        /** Upper bound on retries the fake will serve before cancelling the loop. */
        const val GUARDED_RETRY_BOUND = 5
        const val READ = "read"
        const val STREAM = "stream"
    }

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun snapshot(state: String, version: Long) = TripSnapshot(
        tripId = "trip-stream",
        state = state,
        statusVersion = version,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 101000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = "driver-a",
        reservationId = "res-1",
        pickupChallengeId = "challenge-1",
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:05:00Z"
    )

    /**
     * Records the call order so a reconnect refetch is distinguishable from the
     * screen's own initial reads, which also happen before any stream exists.
     */
    private class RecoveryTripRepository(
        private val initial: TripSnapshot,
        private val canonical: TripSnapshot?,
        private val streams: List<() -> Flow<TripStreamEvent>>,
        private val streamAvailable: Boolean = true,
        private val failSynchronously: Boolean = false,
        private var failedRefetches: Int = 0
    ) : TripRepository, TripEventSource {

        val calls = mutableListOf<String>()
        var streamAttempts = 0
            private set

        override val isEventStreamAvailable: Boolean get() = streamAvailable

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(initial)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(initial)

        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> {
            calls += READ
            // The initial snapshot already carries a challenge, so no separate PIN read is needed.
            val isRefetch = streamAttempts > 0
            if (isRefetch && failedRefetches > 0) {
                failedRefetches--
                return Result.failure(IOException("temporary outage"))
            }
            return Result.success(if (isRefetch) canonical else initial)
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent> {
            calls += STREAM
            streamAttempts++
            // A runaway retry loop would otherwise keep this test scheduling work
            // forever: refuse to be retried beyond the guard so the loop under
            // test terminates and its attempt count can be asserted.
            if (streamAttempts > GUARDED_RETRY_BOUND) {
                throw CancellationException("runaway retry loop")
            }
            if (failSynchronously) throw UnsupportedOperationException("Trip events are not wired.")
            val stream = streams.getOrNull(streamAttempts - 1) ?: return flow { kotlinx.coroutines.awaitCancellation() }
            return stream()
        }
    }

    @Test
    fun `a reconnect re-reads the canonical Driver Trip before resubscribing`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("DRIVER_ACCEPTED", 5L),
            canonical = snapshot("DRIVER_ARRIVED", 9L),
            streams = listOf(
                { flow { throw IOException("stream dropped") } },
                { flow { emit(TripStreamEvent.Heartbeat) } }
            )
        )
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceUntilIdle()

        assertEquals(listOf(READ, STREAM, READ, STREAM), repo.calls.take(4))
        val state = vm.uiState.value as DriverTripUiState.Accepted
        assertEquals(9L, state.trip.statusVersion)
        assertTrue(state.hasArrived)
    }

    @Test
    fun `a delayed frame never overwrites the newer refetched snapshot`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("DRIVER_ACCEPTED", 5L),
            canonical = snapshot("DRIVER_ARRIVED", 9L),
            streams = listOf(
                { flow { throw IOException("stream dropped") } },
                // Produced before the refetch, delivered after it.
                {
                    flow {
                        emit(TripStreamEvent.Snapshot(snapshot("DRIVER_ACCEPTED", 6L)))
                        kotlinx.coroutines.awaitCancellation()
                    }
                }
            )
        )
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceUntilIdle()

        val state = vm.uiState.value as DriverTripUiState.Accepted
        assertEquals("the version fence must keep the newer snapshot", 9L, state.trip.statusVersion)
        assertTrue(state.hasArrived)
    }

    @Test
    fun `a stream closed without a final frame re-reads the Trip and shows the cancellation`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("DRIVER_ACCEPTED", 5L),
            canonical = snapshot("CANCELLED", 8L),
            // Rider cancelled after accept: the server ends the stream without
            // sending the terminal snapshot.
            streams = listOf({ flow { emit(TripStreamEvent.Heartbeat) } })
        )
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue("expected the cancelled Trip to be shown, got $state", state is DriverTripUiState.Superseded)
        assertEquals(8L, (state as DriverTripUiState.Superseded).trip.statusVersion)
    }

    @Test
    fun `EOF followed by temporary read failures still converges to cancellation`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("DRIVER_ACCEPTED", 5L),
            canonical = snapshot("CANCELLED", 8L),
            failedRefetches = 3,
            streams = listOf({ flow { emit(TripStreamEvent.Heartbeat) } })
        )
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceTimeBy(500)
        assertTrue(vm.uiState.value is DriverTripUiState.Accepted)
        advanceUntilIdle()
        assertEquals(8L, (vm.uiState.value as DriverTripUiState.Superseded).trip.statusVersion)
        assertEquals(1, repo.streamAttempts)
    }

    @Test
    fun `lost assignment after EOF disables actions and ends retries`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("DRIVER_ACCEPTED", 5L),
            canonical = null,
            failedRefetches = 1,
            streams = listOf({ kotlinx.coroutines.flow.emptyFlow() })
        )
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceTimeBy(500)
        assertTrue(vm.canMarkArrived)
        advanceUntilIdle()
        assertTrue(vm.uiState.value is DriverTripUiState.Error)
        assertFalse(vm.canMarkArrived)
        assertEquals(1, repo.streamAttempts)
    }

    @Test
    fun `live Trip after EOF resubscribes and receives later cancellation`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("DRIVER_ACCEPTED", 5L),
            canonical = snapshot("DRIVER_ACCEPTED", 5L),
            streams = listOf(
                { flow { emit(TripStreamEvent.Heartbeat) } },
                { flow { emit(TripStreamEvent.Snapshot(snapshot("CANCELLED", 8L))) } }
            )
        )
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceUntilIdle()
        assertTrue(vm.uiState.value is DriverTripUiState.Superseded)
        assertEquals(2, repo.streamAttempts)
    }

    @Test
    fun `a transport without a stream endpoint is never subscribed`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("DRIVER_ACCEPTED", 5L),
            canonical = snapshot("DRIVER_ACCEPTED", 5L),
            streams = listOf({ flow { throw UnsupportedOperationException("not wired") } }),
            streamAvailable = false
        )
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceUntilIdle()

        assertEquals("no subscription may be attempted", 0, repo.streamAttempts)
        advanceTimeBy(60_000)
        assertEquals(0, repo.streamAttempts)
        assertTrue(vm.uiState.value is DriverTripUiState.Accepted)
    }

    @Test
    fun `a stream that reports itself available but throws stops instead of spinning`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("DRIVER_ACCEPTED", 5L),
            canonical = snapshot("DRIVER_ACCEPTED", 5L),
            streams = listOf({ flow { throw UnsupportedOperationException("not wired") } }),
            failSynchronously = true
        )
        val vm = DriverTripViewModel("trip-stream", "driver-a", "res-1", repo)
        advanceUntilIdle()

        val attemptsAfterLoad = repo.streamAttempts
        assertTrue("the stream must be attempted", attemptsAfterLoad >= 1)
        assertTrue(
            "the runaway guard must never be reached, got $attemptsAfterLoad attempts",
            attemptsAfterLoad < GUARDED_RETRY_BOUND
        )
        advanceTimeBy(60_000)
        assertEquals(
            "a permanently absent stream must not spin",
            attemptsAfterLoad,
            repo.streamAttempts
        )
    }
}
