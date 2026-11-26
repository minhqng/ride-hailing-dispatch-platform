package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class DriverAcceptInteractionTest {
    private val dispatcher = StandardTestDispatcher()
    private val session = DriverAcceptSession("driver", UUID.randomUUID().toString(), 1, 1)
    private val context = DriverAcceptContext(UUID.randomUUID().toString(), UUID.randomUUID().toString(), 2, 6, "flow", session)
    private var current: DriverAcceptContext? = context
    private var offer: DriverOfferRef? = DriverOfferRef(context.tripId)
    private var invalidation: (() -> Unit)? = null
    private var hold: CompletableDeferred<Unit>? = null
    private val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
    private var next: DriverAcceptResult = DriverAcceptResult.Unknown(attempt)
    private var pending: DriverAcceptResult = DriverAcceptResult.NoPendingOperation
    private var retryCount = 0
    private var retryResult: DriverAcceptResult = DriverAcceptResult.NoPendingOperation
    private val commands = object : DriverAcceptCommands {
        override val dispatchCount = MutableStateFlow(0)
        override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult {
            dispatchCount.value++
            hold?.await()
            pending = next
            return next
        }
        override suspend fun retryPending(context: DriverAcceptContext): DriverAcceptResult {
            retryCount++
            dispatchCount.value++
            return retryResult
        }
        override suspend fun reconcile() = pending
        override fun addSessionInvalidationListener(listener: () -> Unit): () -> Unit {
            invalidation = listener
            return { invalidation = null }
        }
    }
    private fun viewModel() = DriverOfferViewModel(object : DriverOfferRepository {
        override suspend fun getCurrentOffer() = Result.success(offer)
    }, commands, DriverAcceptContextRepository { current })
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    @Test fun doubleTapAndConcurrentCheckProduceOneDispatch() = runTest {
        val vm = viewModel(); advanceUntilIdle()
        hold = CompletableDeferred()
        vm.accept(); vm.accept(); vm.reconcileAccept(); runCurrent()
        assertEquals(1, commands.dispatchCount.value)
        assertEquals(DriverAcceptUiState.Submitting, vm.acceptState.value)
        hold!!.complete(Unit); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Outcome(next), vm.acceptState.value)
    }
    @Test fun retryReconcilesSameUnknownOperationWithoutAnotherDispatch() = runTest {
        val vm = viewModel(); advanceUntilIdle(); vm.accept(); advanceUntilIdle()
        repeat(3) { vm.reconcileAccept(); advanceUntilIdle() }
        assertEquals(1, commands.dispatchCount.value)
        assertEquals(DriverAcceptUiState.Outcome(DriverAcceptResult.Unknown(attempt)), vm.acceptState.value)
    }
    @Test fun incompleteProductionOfferCannotDispatch() = runTest {
        current = null
        val vm = viewModel(); advanceUntilIdle(); vm.accept(); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Unavailable, vm.acceptState.value)
        assertEquals(0, commands.dispatchCount.value)
    }
    @Test fun changedReservationRoundVersionOrSessionBeforeTapCannotDispatch() = runTest {
        for (replacement in listOf(context.copy(reservationId = UUID.randomUUID().toString()),
            context.copy(matchingRound = 3), context.copy(driverVersion = 7), context.copy(session = session.copy(generation = 2)))) {
            current = context
            val vm = viewModel(); advanceUntilIdle()
            current = replacement
            vm.accept(); advanceUntilIdle()
            assertEquals(DriverAcceptUiState.Outcome(DriverAcceptResult.ContextUnavailable), vm.acceptState.value)
        }
        assertEquals(0, commands.dispatchCount.value)
    }
    @Test fun logoutFencesLateCommandCompletion() = runTest {
        val vm = viewModel(); advanceUntilIdle()
        hold = CompletableDeferred()
        next = DriverAcceptResult.Acknowledged(attempt, 7, false)
        vm.accept(); runCurrent(); invalidation!!.invoke()
        hold!!.complete(Unit); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Outcome(DriverAcceptResult.SessionChanged), vm.acceptState.value)
    }
    @Test fun relaunchReconcilesPendingOperationWithoutResending() = runTest {
        pending = DriverAcceptResult.Unknown(attempt)
        val relaunched = viewModel(); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Outcome(pending), relaunched.acceptState.value)
        relaunched.accept(); advanceUntilIdle()
        assertEquals(0, commands.dispatchCount.value)
        pending = DriverAcceptResult.Confirmed(attempt)
        relaunched.reconcileAccept(); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Outcome(pending), relaunched.acceptState.value)
    }
    @Test fun acknowledgementIsDistinctFromUnconfirmedTrip() = runTest {
        next = DriverAcceptResult.Acknowledged(attempt, 7, false)
        val vm = viewModel(); advanceUntilIdle(); vm.accept(); advanceUntilIdle()
        assertTrue((vm.acceptState.value as DriverAcceptUiState.Outcome).result is DriverAcceptResult.Acknowledged)
    }
    @Test fun explicitRetryResendsTheSamePendingOperationAndSettlesCanonically() = runTest {
        val vm = viewModel(); advanceUntilIdle(); vm.accept(); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Outcome(DriverAcceptResult.Unknown(attempt)), vm.acceptState.value)
        retryResult = DriverAcceptResult.Acknowledged(attempt, 7, true)
        pending = DriverAcceptResult.Confirmed(attempt)
        vm.retryAccept(); advanceUntilIdle()
        assertEquals(1, retryCount)
        assertEquals(DriverAcceptUiState.Outcome(DriverAcceptResult.Confirmed(attempt)), vm.acceptState.value)
    }
    @Test fun retryWithoutAnUncertainPendingOperationDoesNothing() = runTest {
        val vm = viewModel(); advanceUntilIdle()
        vm.retryAccept(); advanceUntilIdle()
        assertEquals(0, retryCount)
        assertEquals(0, commands.dispatchCount.value)
    }
    @Test fun queryOnlyOfferWithDifferentTripCannotEnableAccept() = runTest {
        offer = DriverOfferRef(UUID.randomUUID().toString())
        val vm = viewModel(); advanceUntilIdle(); vm.accept(); advanceUntilIdle()
        assertEquals(0, commands.dispatchCount.value)
    }
}
