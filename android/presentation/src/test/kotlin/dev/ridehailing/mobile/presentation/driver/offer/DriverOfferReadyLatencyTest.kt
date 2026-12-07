package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptCommands
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferActionResult
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
 * Failing-first coverage for the acceptance blocker.
 *
 * Measured on trip `6925ff58`: the offer sheet rendered at booking **+14.5 s**
 * and the Accept control stayed **disabled until +21.7 s** — a 7.2 s dead
 * period that consumed most of the 30 s reservation TTL, so the accept landed
 * 0.9 s after the round was superseded.
 *
 * Mechanism: `executeFetch` published the card from the presence-only read and
 * then awaited a SECOND `GET /driver-offers/current` (`currentContext()`) before
 * it could set [DriverAcceptUiState.Ready], plus a third in `syncActionOffer`.
 * One authoritative reply is now sufficient, and identity, acceptance context
 * and deadline are published in the same pass.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverOfferReadyLatencyTest {

    private val dispatcher = StandardTestDispatcher()
    private val session = DriverAcceptSession("driver-ready", UUID.randomUUID().toString(), 2, 0)
    private val context = DriverAcceptContext(
        tripId = UUID.randomUUID().toString(),
        reservationId = UUID.randomUUID().toString(),
        matchingRound = 0,
        driverVersion = 3,
        correlationId = "offer-correlation",
        session = session
    )

    /** A reply that is genuinely current: 30 s of window observed right now. */
    private fun offer(): CurrentDriverOffer {
        val observed = Instant.now()
        return CurrentDriverOffer(
            context,
            expiresAt = observed.plusSeconds(30),
            serverTime = observed,
            observedAt = observed
        )
    }

    private class CountingAuthority(private val offer: CurrentDriverOffer) : DriverOfferAuthority {
        var currentOfferCalls = 0
        override suspend fun currentOffer(): Result<DriverOfferQuery> {
            currentOfferCalls++
            return Result.success(DriverOfferQuery.Current(offer))
        }
        override suspend fun reject(offer: CurrentDriverOffer) =
            Result.success(DriverOfferActionResult.Rejected)
        override suspend fun expire(offer: CurrentDriverOffer) =
            Result.success(DriverOfferActionResult.Expired)
    }

    private class CountingContextRepository(private val context: DriverAcceptContext) :
        DriverAcceptContextRepository {
        var calls = 0
        override suspend fun currentContext(): DriverAcceptContext {
            calls++
            return context
        }
    }

    private class NoPendingCommands : DriverAcceptCommands {
        override val dispatchCount = MutableStateFlow(0)
        var submits = 0
        override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult {
            submits++
            return DriverAcceptResult.Confirmed(
                dev.ridehailing.mobile.domain.driver.offer.DriverAcceptAttempt(
                    UUID.randomUUID().toString(),
                    context
                )
            )
        }
        override suspend fun reconcile(): DriverAcceptResult = DriverAcceptResult.NoPendingOperation
        override suspend fun reconcileFor(context: DriverAcceptContext): DriverAcceptResult =
            DriverAcceptResult.NoPendingOperation
    }

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun build(
        authority: DriverOfferAuthority,
        contexts: DriverAcceptContextRepository,
        commands: DriverAcceptCommands = NoPendingCommands()
    ) = DriverOfferViewModel(
        driverOfferRepository = object : DriverOfferRepository {
            override suspend fun getCurrentOffer() = Result.success(DriverOfferRef(context.tripId))
        },
        acceptCommands = commands,
        acceptContextRepository = contexts,
        offerAuthority = authority
    )

    @Test
    fun `acceptance is ready from the same reply that shows the offer`() = runTest {
        val offer = offer()
        val authority = CountingAuthority(offer)
        val contexts = CountingContextRepository(context)
        val viewModel = build(authority, contexts)
        advanceUntilIdle()

        assertEquals(
            "no second offer query may stand between the sheet and its Accept",
            0,
            contexts.calls
        )
        assertEquals(DriverAcceptUiState.Ready(context), viewModel.acceptState.value)
        assertEquals(DriverOfferActionUiState.Available(offer), viewModel.actionState.value)
        assertEquals(DriverOfferRef(context.tripId), (viewModel.uiState.value as DriverOfferUiState.OfferReady).offer)
    }

    @Test
    fun `one authoritative reply supplies identity acceptance and deadline`() = runTest {
        val offer = offer()
        val authority = CountingAuthority(offer)
        val viewModel = build(authority, CountingContextRepository(context))
        advanceUntilIdle()

        assertEquals(
            "the load must not cost a second offer query to become actionable",
            1,
            authority.currentOfferCalls
        )
    }

    @Test
    fun `an accept can be dispatched immediately after the offer is shown`() = runTest {
        val commands = NoPendingCommands()
        val viewModel = build(CountingAuthority(offer()), CountingContextRepository(context), commands)
        advanceUntilIdle()

        // No further pump of the dispatcher: the control is live the moment the
        // sheet is.
        assertTrue(viewModel.acceptState.value is DriverAcceptUiState.Ready)
        viewModel.accept()
        advanceUntilIdle()

        assertEquals(1, commands.submits)
    }

    @Test
    fun `an accept submits the context the sheet holds without re-reading the offer`() = runTest {
        // The pre-submit `currentContext()` re-read cost a GET plus two ~2 s grant
        // resolutions (measured four resolutions per tap), all to answer a staleness
        // question the accept transaction already answers with 409 Conflict.
        val commands = NoPendingCommands()
        val contexts = CountingContextRepository(context)
        val viewModel = build(CountingAuthority(offer()), contexts, commands)
        advanceUntilIdle()
        assertEquals(0, contexts.calls)

        viewModel.accept()
        advanceUntilIdle()

        assertEquals(1, commands.submits)
        assertEquals(
            "accept must not spend a second offer query on a check the server owns",
            0,
            contexts.calls
        )
    }

    @Test
    fun `a slow detail enrichment never delays the acceptance surface`() = runTest {
        // A Trip read that never completes models a slow link. The offer sheet
        // and Accept must still be live.
        val gate = CompletableDeferred<Unit>()
        val trips = object : dev.ridehailing.mobile.domain.trip.TripRepository {
            override suspend fun getActiveTrip() =
                Result.failure<dev.ridehailing.mobile.domain.trip.TripSnapshot?>(IllegalStateException("unused"))
            override suspend fun getTripById(tripId: String) =
                Result.failure<dev.ridehailing.mobile.domain.trip.TripSnapshot?>(IllegalStateException("unused"))
            override suspend fun getDriverTripById(tripId: String):
                Result<dev.ridehailing.mobile.domain.trip.TripSnapshot?> {
                gate.await()
                return Result.success(null)
            }

            // Rider-side creation is irrelevant here; only the Driver reads above
            // participate in the timing under test.
            override suspend fun createRide(
                pickup: dev.ridehailing.mobile.domain.map.GeoPoint,
                dropoff: dev.ridehailing.mobile.domain.map.GeoPoint,
                idempotencyKey: String
            ): Result<dev.ridehailing.mobile.domain.trip.TripSnapshot> =
                Result.failure(IllegalStateException("unused"))
        }
        val viewModel = DriverOfferViewModel(
            driverOfferRepository = object : DriverOfferRepository {
                override suspend fun getCurrentOffer() = Result.success(DriverOfferRef(context.tripId))
            },
            acceptCommands = NoPendingCommands(),
            acceptContextRepository = CountingContextRepository(context),
            offerAuthority = CountingAuthority(offer()),
            tripRepository = trips
        )
        dispatcher.scheduler.runCurrent()

        assertTrue(
            "an enrichment read must never gate the offer or its Accept",
            viewModel.uiState.value is DriverOfferUiState.OfferReady
        )
        assertEquals(DriverAcceptUiState.Ready(context), viewModel.acceptState.value)

        gate.complete(Unit)
        advanceUntilIdle()
    }
}
