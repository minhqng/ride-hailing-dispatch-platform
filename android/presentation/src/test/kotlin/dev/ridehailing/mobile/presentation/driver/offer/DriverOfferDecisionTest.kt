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
 * Regression coverage for the two offer-decision defects found at source.
 *
 * 1. Accept and Reject were guarded by two different mutexes
 *    (`commandLock` vs `actionLock`), so one reservation could carry two
 *    contradictory commands at once.
 * 2. `accept()` never consulted the server-owned window, so an offer whose
 *    30 s deadline had already passed still offered an enabled Accept that
 *    burned a round trip and came back as a generic refusal.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverOfferDecisionTest {

    private val dispatcher = StandardTestDispatcher()
    private val session = DriverAcceptSession("driver-decision", UUID.randomUUID().toString(), 1, 0)

    private fun context(tripId: String = UUID.randomUUID().toString()) = DriverAcceptContext(
        tripId = tripId,
        reservationId = UUID.randomUUID().toString(),
        matchingRound = 1,
        driverVersion = 4,
        correlationId = "offer-correlation",
        session = session
    )

    private class FakeAuthority(var current: CurrentDriverOffer) : DriverOfferAuthority {
        var rejectGate: CompletableDeferred<Unit>? = null
        var rejectCalls = 0
        var expireCalls = 0
        override suspend fun currentOffer(): Result<DriverOfferQuery> =
            Result.success(DriverOfferQuery.Current(current))
        override suspend fun reject(offer: CurrentDriverOffer): Result<DriverOfferActionResult> {
            rejectCalls++
            rejectGate?.await()
            return Result.success(DriverOfferActionResult.Rejected)
        }
        override suspend fun expire(offer: CurrentDriverOffer): Result<DriverOfferActionResult> {
            expireCalls++
            return Result.success(DriverOfferActionResult.Expired)
        }
    }

    private class FakeCommands : DriverAcceptCommands {
        override val dispatchCount = MutableStateFlow(0)
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult {
            dispatchCount.value++
            gate?.await()
            return DriverAcceptResult.ContextUnavailable
        }
        override suspend fun reconcile(): DriverAcceptResult = DriverAcceptResult.NoPendingOperation
        override suspend fun reconcileFor(context: DriverAcceptContext): DriverAcceptResult =
            DriverAcceptResult.NoPendingOperation
    }

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    private fun newViewModel(offer: CurrentDriverOffer, commands: FakeCommands): Pair<DriverOfferViewModel, FakeAuthority> {
        val authority = FakeAuthority(offer)
        val viewModel = DriverOfferViewModel(
            driverOfferRepository = object : DriverOfferRepository {
                override suspend fun getCurrentOffer() = Result.success(DriverOfferRef(offer.context.tripId))
            },
            acceptCommands = commands,
            acceptContextRepository = DriverAcceptContextRepository { offer.context },
            offerAuthority = authority
        )
        return viewModel to authority
    }

    private fun openOffer(): CurrentDriverOffer {
        // Observed just now, 30 s of server window still available.
        val observed = Instant.now()
        return CurrentDriverOffer(
            context = context(),
            expiresAt = observed.plusSeconds(30),
            serverTime = observed,
            observedAt = observed
        )
    }

    private fun closedOffer(): CurrentDriverOffer {
        // Observed 40 s ago and the server owned 30 s at that moment, so its
        // whole window has gone by.
        val observed = Instant.now().minusSeconds(40)
        return CurrentDriverOffer(
            context = context(),
            expiresAt = observed.plusSeconds(30),
            serverTime = observed,
            observedAt = observed
        )
    }

    @Test
    fun `reject is dropped while an accept command owns the offer`() = runTest {
        val commands = FakeCommands()
        commands.gate = CompletableDeferred()
        val (viewModel, authority) = newViewModel(openOffer(), commands)
        advanceUntilIdle()

        viewModel.accept()
        dispatcher.scheduler.runCurrent()
        assertEquals(DriverAcceptUiState.Submitting, viewModel.acceptState.value)

        viewModel.reject()
        viewModel.expire()
        advanceUntilIdle()

        assertEquals("one offer never carries two contradictory decisions", 0, authority.rejectCalls)
        assertEquals(0, authority.expireCalls)
        assertEquals(DriverOfferActionUiState.Available(authority.current), viewModel.actionState.value)

        commands.gate?.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `accept is dropped while a reject command owns the offer`() = runTest {
        val commands = FakeCommands()
        val (viewModel, authority) = newViewModel(openOffer(), commands)
        advanceUntilIdle()
        authority.rejectGate = CompletableDeferred()

        viewModel.reject()
        dispatcher.scheduler.runCurrent()
        assertEquals(DriverOfferActionUiState.Rejecting, viewModel.actionState.value)

        viewModel.accept()
        advanceUntilIdle()

        assertEquals("accept must not race a reject for the same offer", 0, commands.dispatchCount.value)

        authority.rejectGate?.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `accept is not dispatched once the server window has provably closed`() = runTest {
        val commands = FakeCommands()
        val (viewModel, _) = newViewModel(closedOffer(), commands)
        advanceUntilIdle()
        assertTrue(
            "precondition: the surface still offers Accept",
            viewModel.acceptState.value is DriverAcceptUiState.Ready
        )

        viewModel.accept()
        advanceUntilIdle()

        assertEquals("an expired offer must never reach the accept endpoint", 0, commands.dispatchCount.value)
        assertEquals(
            DriverAcceptUiState.Outcome(DriverAcceptResult.ContextUnavailable),
            viewModel.acceptState.value
        )
    }

    @Test
    fun `accept is dispatched while the server window is still open`() = runTest {
        val commands = FakeCommands()
        val (viewModel, _) = newViewModel(openOffer(), commands)
        advanceUntilIdle()

        viewModel.accept()
        advanceUntilIdle()

        assertEquals(1, commands.dispatchCount.value)
    }

    @Test
    fun `a duplicate accept click still produces exactly one operation`() = runTest {
        val commands = FakeCommands()
        commands.gate = CompletableDeferred()
        val (viewModel, _) = newViewModel(openOffer(), commands)
        advanceUntilIdle()

        viewModel.accept()
        viewModel.accept()
        viewModel.accept()
        dispatcher.scheduler.runCurrent()

        assertEquals(1, commands.dispatchCount.value)
        commands.gate?.complete(Unit)
        advanceUntilIdle()
    }
}
