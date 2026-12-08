package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferActionResult
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshController
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import java.time.Instant
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Foreground automatic Driver-offer discovery on Driver Home.
 *
 * Failing-first intent: at HEAD, DriverHomeViewModel had no offer dependency and
 * DriverOfferViewModel.refresh() was caller-driven only, so a Driver who stayed on
 * Home never issued a second GET /driver-offers/current and never discovered a
 * server-created offer. These tests pin the repaired contract:
 *
 * - discovery is driven by the existing [AutoRefreshController] polling loop (the
 *   mechanism [AutoRefreshEffect] uses on screen), never by a manual refresh;
 * - one in-flight query at a time;
 * - eligibility is derived from authoritative Driver state, not a local flag;
 * - identity (trip + reservation + round) deduplicates state and navigation;
 * - a failure never fabricates presence, and a stale reply is never acceptance;
 * - expiry/absence comes only from the server reply.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverHomeOfferDiscoveryTest {

    private val testDispatcher = StandardTestDispatcher()

    private companion object {
        const val DRIVER_ID = "driver-1"
        const val TRIP_ONE = "11111111-1111-1111-1111-111111111111"
        const val TRIP_TWO = "33333333-3333-3333-3333-333333333333"
        const val RESERVATION_ONE = "22222222-2222-2222-2222-222222222222"
        const val RESERVATION_TWO = "44444444-4444-4444-4444-444444444444"
        const val SESSION_ID = "55555555-5555-5555-5555-555555555555"
        val EXPIRES_AT: Instant = Instant.parse("2030-01-01T00:00:30Z")
    }

    private class FakeDriverRepository : DriverRepository {
        var stateResult: Result<DriverState> =
            Result.failure(IllegalStateException("No state configured"))

        override suspend fun getDriverState(): Result<DriverState> = stateResult
        override suspend fun goOnline(): Result<DriverState> = stateResult
        override suspend fun goOffline(): Result<DriverState> = stateResult
    }

    private class FakeUploader : DriverLocationUploader {
        override val uploadState: StateFlow<LocationUploadState> =
            MutableStateFlow<LocationUploadState>(LocationUploadState.Idle).asStateFlow()

        override fun enqueueSample(sample: LocationSample): Boolean = true
        override fun clearSamples() = Unit
    }

    private class EmptySource : DriverLocationSource {
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = emptyFlow()
    }

    /** One production object serving both offer ports, exactly like RealDriverOfferRepository. */
    private class FakeOfferSurface : DriverOfferRepository, DriverOfferAuthority {
        var reply: Result<DriverOfferQuery> = Result.success(DriverOfferQuery.None)
        var queryCalls = 0
        var peakConcurrency = 0
        var gate: CompletableDeferred<Unit>? = null
        private var inFlight = 0

        override suspend fun getCurrentOffer(): Result<DriverOfferRef?> =
            currentOffer().map { query ->
                (query as? DriverOfferQuery.Current)?.let { DriverOfferRef(it.offer.context.tripId) }
            }

        override suspend fun currentOffer(): Result<DriverOfferQuery> {
            queryCalls++
            inFlight++
            peakConcurrency = maxOf(peakConcurrency, inFlight)
            try {
                gate?.await()
                return reply
            } finally {
                inFlight--
            }
        }

        override suspend fun reject(offer: CurrentDriverOffer): Result<DriverOfferActionResult> =
            Result.success(DriverOfferActionResult.Unavailable)

        override suspend fun expire(offer: CurrentDriverOffer): Result<DriverOfferActionResult> =
            Result.success(DriverOfferActionResult.Unavailable)
    }

    /** A repository that only implements the thin presence port (no reservation identity). */
    private class ThinOfferRepository : DriverOfferRepository {
        var reply: Result<DriverOfferRef?> = Result.success(null)
        var calls = 0

        override suspend fun getCurrentOffer(): Result<DriverOfferRef?> {
            calls++
            return reply
        }
    }

    private lateinit var driverRepository: FakeDriverRepository
    private lateinit var trackingCoordinator: DriverTrackingCoordinator

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        driverRepository = FakeDriverRepository()
        trackingCoordinator = DriverTrackingCoordinator(EmptySource())
    }

    @After
    fun tearDown() {
        trackingCoordinator.stopTracking()
        Dispatchers.resetMain()
    }

    private fun driverState(
        status: DriverStatus,
        version: Int = 1,
        currentTripId: String? = null,
        currentReservationId: String? = null
    ) = DriverState(
        driverId = DRIVER_ID,
        status = status,
        version = version,
        currentTripId = currentTripId,
        currentReservationId = currentReservationId
    )

    private fun currentOfferQuery(
        tripId: String = TRIP_ONE,
        reservationId: String = RESERVATION_ONE,
        round: Int = 0,
        expiresAt: Instant = EXPIRES_AT
    ): DriverOfferQuery = DriverOfferQuery.Current(
        CurrentDriverOffer(
            context = DriverAcceptContext(
                tripId = tripId,
                reservationId = reservationId,
                matchingRound = round,
                driverVersion = 2,
                correlationId = "offer:$reservationId",
                session = DriverAcceptSession(
                    driverId = DRIVER_ID,
                    sessionId = SESSION_ID,
                    epoch = 1,
                    generation = 0
                )
            ),
            expiresAt = expiresAt
        )
    )

    private fun createViewModel(
        offerSurface: DriverOfferRepository? = null
    ) = DriverHomeViewModel(
        driverRepository = driverRepository,
        driverLocationUploader = FakeUploader(),
        trackingCoordinator = trackingCoordinator,
        permissionCoordinator = PermissionCoordinator(),
        driverOfferRepository = offerSurface
    )

    private fun DriverHomeViewModel.content(): DriverHomeUiState.Content =
        uiState.value as? DriverHomeUiState.Content
            ?: error("Expected DriverHomeUiState.Content, was ${uiState.value}")

    private fun DriverHomeViewModel.offer(): DriverHomeOfferUiState = content().offer

    // ---------------------------------------------------------------- discovery

    @Test
    fun `foreground polling surfaces a server offer without any manual refresh`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface()
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        assertTrue(viewModel.content().canDiscoverOffers)

        // Nothing has been asked yet: Home never claims an absence it did not read.
        assertEquals(DriverHomeOfferUiState.Unavailable, viewModel.offer())

        // The loop's immediate run confirms an honest, server-owned absence.
        val controller = AutoRefreshController()
        controller.start(
            scope = backgroundScope,
            interval = DriverHomeViewModel.OFFER_DISCOVERY_INTERVAL,
            key = "driver-offer-discovery"
        ) { viewModel.refreshOfferPresence() }
        runCurrent()
        assertEquals(DriverHomeOfferUiState.None, viewModel.offer())

        // Server creates the offer. Only the existing polling loop runs.
        surface.reply = Result.success(currentOfferQuery())
        val startedAt = testScheduler.currentTime
        advanceTimeBy(DriverHomeViewModel.OFFER_DISCOVERY_INTERVAL.inWholeMilliseconds + 1)
        runCurrent()
        val elapsed = testScheduler.currentTime - startedAt
        controller.stop()
        advanceUntilIdle()

        val discovered = viewModel.offer()
        assertTrue("Expected Incoming, was $discovered", discovered is DriverHomeOfferUiState.Incoming)
        discovered as DriverHomeOfferUiState.Incoming
        assertEquals(TRIP_ONE, discovered.tripId)
        assertEquals(RESERVATION_ONE, discovered.reservationId)
        assertEquals(0, discovered.matchingRound)
        assertEquals(EXPIRES_AT, discovered.expiresAt)
        assertTrue("no query was issued", surface.queryCalls >= 2)

        // Discovery latency bound: one poll interval (+1 ms scheduler granularity),
        // far inside the 5 s target. Virtual time, not a wall-clock sleep.
        val interval = DriverHomeViewModel.OFFER_DISCOVERY_INTERVAL.inWholeMilliseconds
        assertTrue("discovered after ${elapsed}ms", elapsed in 1L..5_000L)
        assertTrue(
            "elapsed=$elapsed must stay within one interval (+1ms), interval=$interval",
            elapsed <= interval + 1
        )
    }

    @Test
    fun `discovery never runs for an offline driver`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.OFFLINE))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        assertFalse(viewModel.content().canDiscoverOffers)

        viewModel.refreshOfferPresence()
        advanceUntilIdle()

        assertEquals("an offline Driver must not poll the offer surface", 0, surface.queryCalls)
        assertEquals(DriverHomeOfferUiState.Unavailable, viewModel.offer())
        assertNull(viewModel.offerNavigation.value)
    }

    @Test
    fun `discovery never runs while on a trip`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.ON_TRIP))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()

        viewModel.refreshOfferPresence()
        advanceUntilIdle()

        assertEquals(0, surface.queryCalls)
        assertEquals(DriverHomeOfferUiState.Unavailable, viewModel.offer())
    }

    @Test
    fun `a reserved driver keeps discovering because the reservation is the offer`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.RESERVED))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        assertTrue(viewModel.content().canDiscoverOffers)

        viewModel.refreshOfferPresence()
        advanceUntilIdle()

        assertEquals(1, surface.queryCalls)
        assertTrue(viewModel.offer() is DriverHomeOfferUiState.Incoming)
    }

    @Test
    fun `a reservation without a projected trip id still opens the accepted trip`() = runTest {
        val reservationId = RESERVATION_ONE
        driverRepository.stateResult = Result.success(
            driverState(
                DriverStatus.RESERVED,
                currentReservationId = reservationId
            )
        )
        val surface = FakeOfferSurface().apply {
            reply = Result.success(currentOfferQuery(reservationId = reservationId))
        }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()

        val unresolved = viewModel.content()
        assertNull(unresolved.activeTripId)
        assertTrue("the sheet must say the trip is opening", unresolved.isOpeningTrip)

        viewModel.refreshOfferPresence()
        advanceUntilIdle()

        val resolved = viewModel.content()
        assertEquals(TRIP_ONE, resolved.activeTripId)
        assertFalse("the accepted trip is no longer opening", resolved.isOpeningTrip)
    }

    @Test
    fun `becoming offline withdraws a previously discovered offer`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        viewModel.refreshOfferPresence()
        advanceUntilIdle()
        assertTrue(viewModel.offer() is DriverHomeOfferUiState.Incoming)

        driverRepository.stateResult = Result.success(driverState(DriverStatus.OFFLINE, version = 2))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        advanceUntilIdle()

        assertEquals(DriverHomeOfferUiState.Unavailable, viewModel.offer())
        assertTrue("the authority reply is untouched", surface.queryCalls >= 1)
    }

    // ------------------------------------------------------------- single-flight

    @Test
    fun `concurrent discovery requests never overlap and never double-query`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface().apply {
            reply = Result.success(currentOfferQuery())
            gate = CompletableDeferred()
        }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()

        val first = async { viewModel.refreshOfferPresence() }
        advanceUntilIdle()
        val second = async { viewModel.refreshOfferPresence() }
        advanceUntilIdle()

        assertEquals("the second request must be dropped, not queued", 1, surface.queryCalls)

        surface.gate?.complete(Unit)
        advanceUntilIdle()
        first.await()
        second.await()

        assertEquals(1, surface.queryCalls)
        assertEquals("requests overlapped", 1, surface.peakConcurrency)
    }

    // ---------------------------------------------------------------- dedup/nav

    @Test
    fun `the same authoritative offer navigates exactly once`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()

        viewModel.refreshOfferPresence()
        advanceUntilIdle()
        val pending = viewModel.offerNavigation.value
        assertTrue(pending != null)

        viewModel.onOfferNavigationHandled(pending!!)
        assertNull(viewModel.offerNavigation.value)

        // Repeated discovery of the same (trip, reservation, round) is silent.
        repeat(3) {
            viewModel.refreshOfferPresence()
            advanceUntilIdle()
        }
        assertEquals("repeated polls must not re-navigate", null, viewModel.offerNavigation.value)
        assertTrue(viewModel.offer() is DriverHomeOfferUiState.Incoming)
    }

    @Test
    fun `a new matching round navigates again`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        viewModel.refreshOfferPresence()
        advanceUntilIdle()
        viewModel.onOfferNavigationHandled(viewModel.offerNavigation.value!!)

        surface.reply = Result.success(currentOfferQuery(round = 1))
        viewModel.refreshOfferPresence()
        advanceUntilIdle()

        val second = viewModel.offerNavigation.value
        assertTrue("a new round is a new offer", second != null)
        assertEquals(1, (viewModel.offer() as DriverHomeOfferUiState.Incoming).matchingRound)
    }

    @Test
    fun `a different reservation for the same trip navigates again`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        viewModel.refreshOfferPresence()
        advanceUntilIdle()
        viewModel.onOfferNavigationHandled(viewModel.offerNavigation.value!!)

        surface.reply = Result.success(currentOfferQuery(reservationId = RESERVATION_TWO))
        viewModel.refreshOfferPresence()
        advanceUntilIdle()

        assertTrue(viewModel.offerNavigation.value != null)
        assertEquals(
            RESERVATION_TWO,
            (viewModel.offer() as DriverHomeOfferUiState.Incoming).reservationId
        )
    }

    // ------------------------------------------------------------------ expiry

    @Test
    fun `a server EXPIRED reply clears the offer and never navigates`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.RESERVED))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        viewModel.refreshOfferPresence()
        advanceUntilIdle()
        viewModel.onOfferNavigationHandled(viewModel.offerNavigation.value!!)

        surface.reply = Result.success(DriverOfferQuery.Expired)
        viewModel.refreshOfferPresence()
        advanceUntilIdle()

        assertEquals(
            "EXPIRED is its own outcome, not 'no offer is coming'",
            DriverHomeOfferUiState.Expired,
            viewModel.offer()
        )
        assertNull(viewModel.offerNavigation.value)
    }

    // ----------------------------------------------------------------- failure

    @Test
    fun `a failed poll withdraws the banner instead of showing cached presence`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface()
        val viewModel = createViewModel(surface)
        advanceUntilIdle()

        surface.reply = Result.failure(IllegalStateException("offer surface unavailable"))
        var failure: Throwable? = null
        try {
            viewModel.refreshOfferPresence()
        } catch (error: Throwable) {
            failure = error
        }
        advanceUntilIdle()

        assertTrue("failure must surface to the caller so backoff applies", failure != null)
        assertEquals(DriverHomeOfferUiState.Unavailable, viewModel.offer())
        assertNull(viewModel.offerNavigation.value)
    }

    @Test
    fun `a failure after a confirmed offer withdraws it and never re-navigates`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        viewModel.refreshOfferPresence()
        advanceUntilIdle()
        viewModel.onOfferNavigationHandled(viewModel.offerNavigation.value!!)

        surface.reply = Result.failure(IllegalStateException("transient outage"))
        runCatching { viewModel.refreshOfferPresence() }
        advanceUntilIdle()

        assertEquals(
            "a failed query must not keep rendering cached presence",
            DriverHomeOfferUiState.Unavailable,
            viewModel.offer()
        )
        assertNull("a retry of the same identity never re-navigates", viewModel.offerNavigation.value)
    }

    @Test
    fun `backgrounding withdraws the banner and resume re-confirms it once`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val surface = FakeOfferSurface().apply { reply = Result.success(currentOfferQuery()) }
        val viewModel = createViewModel(surface)
        advanceUntilIdle()
        viewModel.refreshOfferPresence()
        advanceUntilIdle()
        viewModel.onOfferNavigationHandled(viewModel.offerNavigation.value!!)
        assertTrue(viewModel.offer() is DriverHomeOfferUiState.Incoming)

        // Background: the pre-background value is no longer presented as current.
        viewModel.onForegroundStopped()
        advanceUntilIdle()
        assertEquals(DriverHomeOfferUiState.Unavailable, viewModel.offer())

        // Foreground: the loop's immediate fresh query re-confirms it, and the
        // consumed identity cannot navigate a second time.
        viewModel.onForegroundResumed()
        viewModel.refreshOfferPresence()
        advanceUntilIdle()
        assertTrue(viewModel.offer() is DriverHomeOfferUiState.Incoming)
        assertNull("the same offer must not navigate twice", viewModel.offerNavigation.value)
    }

    // ------------------------------------------------------ thin presence path

    @Test
    fun `a presence-only repository reports an offer without inventing identity`() = runTest {
        driverRepository.stateResult = Result.success(driverState(DriverStatus.AVAILABLE))
        val repository = ThinOfferRepository().apply { reply = Result.success(DriverOfferRef(TRIP_TWO)) }
        val viewModel = createViewModel(repository)
        advanceUntilIdle()

        viewModel.refreshOfferPresence()
        advanceUntilIdle()

        val offer = viewModel.offer()
        assertTrue(offer is DriverHomeOfferUiState.Incoming)
        offer as DriverHomeOfferUiState.Incoming
        assertEquals(TRIP_TWO, offer.tripId)
        assertNull("no reservation identity was supplied", offer.reservationId)
        assertNull("no server deadline was supplied", offer.expiresAt)
        assertNull("no round was supplied", offer.matchingRound)
        assertTrue(viewModel.offerNavigation.value != null)
    }

    // ------------------------------------------------------------- projection

    @Test
    fun `offer eligibility follows authoritative driver state only`() {
        fun content(
            status: DriverStatus?,
            backendAvailable: Boolean = true,
            sessionActionRequired: Boolean = false
        ) = DriverHomeUiState.Content(
            driverState = status?.let { driverState(it) },
            isBackendAvailable = backendAvailable,
            isSessionActionRequired = sessionActionRequired
        )

        assertTrue(content(DriverStatus.AVAILABLE).canDiscoverOffers)
        assertTrue(content(DriverStatus.RESERVED).canDiscoverOffers)
        assertFalse(content(DriverStatus.OFFLINE).canDiscoverOffers)
        assertFalse(content(DriverStatus.ON_TRIP).canDiscoverOffers)
        assertFalse(content(null).canDiscoverOffers)
        assertFalse(content(DriverStatus.AVAILABLE, backendAvailable = false).canDiscoverOffers)
        assertFalse(content(DriverStatus.AVAILABLE, sessionActionRequired = true).canDiscoverOffers)
    }

    @Test
    fun `identity keys separate trip, reservation and round`() {
        fun incoming(trip: String, reservation: String?, round: Int?) = DriverHomeOfferUiState.Incoming(
            tripId = trip,
            reservationId = reservation,
            matchingRound = round,
            expiresAt = null
        )

        assertEquals(incoming(TRIP_ONE, RESERVATION_ONE, 0), incoming(TRIP_ONE, RESERVATION_ONE, 0))
        assertEquals(
            incoming(TRIP_ONE, RESERVATION_ONE, 0).identityKey,
            incoming(TRIP_ONE, RESERVATION_ONE, 0).identityKey
        )
        assertTrue(
            incoming(TRIP_ONE, RESERVATION_ONE, 0).identityKey !=
                incoming(TRIP_ONE, RESERVATION_ONE, 1).identityKey
        )
        assertTrue(
            incoming(TRIP_ONE, RESERVATION_ONE, 0).identityKey !=
                incoming(TRIP_ONE, RESERVATION_TWO, 0).identityKey
        )
        assertTrue(
            incoming(TRIP_ONE, RESERVATION_ONE, 0).identityKey !=
                incoming(TRIP_TWO, RESERVATION_ONE, 0).identityKey
        )
        assertTrue(
            incoming(TRIP_ONE, null, null).identityKey !=
                incoming(TRIP_ONE, RESERVATION_ONE, 0).identityKey
        )
    }
}
