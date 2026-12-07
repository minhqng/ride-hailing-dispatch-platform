package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import java.io.IOException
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Streamed snapshots are notifications; the canonical read is the authority.
 *
 * Two failures are pinned here:
 * 1. a reconnect used to resubscribe without ever re-reading the Trip, so a
 *    subscription that was down across a state change resumed into a stale view;
 * 2. a transport that reports itself as an event source but holds no stream
 *    endpoint was retried with backoff for the life of the screen instead of
 *    leaving the polling fallback in charge.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripEventStreamRecoveryTest {

    private companion object {
        /** Upper bound on retries the fakes will serve before cancelling the loop. */
        const val GUARDED_RETRY_BOUND = 5
    }

    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun snapshot(
        state: String = "IN_PROGRESS",
        version: Long = 3L
    ) = TripSnapshot(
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
        isPaymentAuthorized = true,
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

    /**
     * Reads return [initial] first (the screen's own load) and [canonical] for
     * every later read, so an authoritative refetch is distinguishable from the
     * initial load.
     */
    private class RecoveryTripRepository(
        private val initial: TripSnapshot,
        private val canonical: TripSnapshot,
        private val streams: List<() -> Flow<TripStreamEvent>>,
        private val streamAvailable: Boolean = true
    ) : TripRepository, TripEventSource {

        var tripReads = 0
            private set
        var streamAttempts = 0
            private set

        override val isEventStreamAvailable: Boolean get() = streamAvailable

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(initial)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            tripReads++
            return Result.success(if (tripReads == 1) initial else canonical)
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())

        override fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent> {
            streamAttempts++
            // A runaway retry loop would otherwise keep this test scheduling work
            // forever: refuse to be retried beyond the guard so the loop under
            // test terminates and its attempt count can be asserted.
            if (streamAttempts > GUARDED_RETRY_BOUND) {
                throw kotlinx.coroutines.CancellationException("runaway retry loop")
            }
            if (!streamAvailable) throw UnsupportedOperationException("Trip events are not wired.")
            val stream = streams.getOrNull(streamAttempts - 1) ?: streams.last()
            return stream()
        }
    }

    @Test
    fun `a reconnect re-reads the canonical snapshot before resubscribing`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("IN_PROGRESS", 3),
            canonical = snapshot("DRIVER_ARRIVED", 9),
            streams = listOf(
                { flow { throw IOException("stream dropped") } },
                { flow { emit(TripStreamEvent.Heartbeat) } }
            )
        )
        val vm = RiderActiveTripViewModel("trip-stream", repo, prefs)
        advanceUntilIdle()

        assertEquals("a reconnect must re-read the Trip", 2, repo.tripReads)
        assertEquals(9L, (vm.uiState.value as RiderActiveTripUiState.Canonical).trip.statusVersion)
    }

    @Test
    fun `a delayed event never overwrites the newer refetched snapshot`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("IN_PROGRESS", 3),
            canonical = snapshot("DRIVER_ARRIVED", 9),
            streams = listOf(
                { flow { throw IOException("stream dropped") } },
                // A frame produced before the refetch, delivered after it.
                { flow { emit(TripStreamEvent.Snapshot(snapshot("IN_PROGRESS", 4))) } }
            )
        )
        val vm = RiderActiveTripViewModel("trip-stream", repo, prefs)
        advanceUntilIdle()

        val state = vm.uiState.value as RiderActiveTripUiState.Canonical
        assertEquals("the StatusVersion fence must keep the newer snapshot", 9L, state.trip.statusVersion)
        assertEquals(2, repo.tripReads)
    }

    @Test
    fun `a transport without a stream endpoint never spins and stays on polling`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("IN_PROGRESS", 3),
            canonical = snapshot("IN_PROGRESS", 3),
            streams = listOf({ flow { throw UnsupportedOperationException("not wired") } }),
            streamAvailable = false
        )
        val vm = RiderActiveTripViewModel("trip-stream", repo, prefs)
        advanceUntilIdle()

        assertFalse("polling fallback must own the screen", vm.eventStreamActive.value)
        assertEquals("no subscription may be attempted", 0, repo.streamAttempts)

        // A bounded virtual window: a retry loop would have attempted by now.
        advanceTimeBy(60_000)
        assertEquals(0, repo.streamAttempts)
    }

    @Test
    fun `a stream that reports itself available but throws is not retried forever`() = runTest {
        val repo = RecoveryTripRepository(
            initial = snapshot("IN_PROGRESS", 3),
            canonical = snapshot("IN_PROGRESS", 3),
            streams = listOf({ flow { throw UnsupportedOperationException("not wired") } })
        )
        val vm = RiderActiveTripViewModel("trip-stream", repo, prefs)
        advanceUntilIdle()

        val attemptsAfterLoad = repo.streamAttempts
        assertEquals(1, attemptsAfterLoad)
        // A bounded virtual window is enough: a retry loop would reschedule itself
        // every 1-15 s, so any growth here is the spin under test.
        advanceTimeBy(60_000)
        assertEquals("a permanently absent stream must not spin", attemptsAfterLoad, repo.streamAttempts)
        assertFalse(vm.eventStreamActive.value)
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Canonical)
    }
}
