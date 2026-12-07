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
    private var unrelatedGlobalResult: DriverAcceptResult? = null
    private var explicitRetries = 0
    private val commands = object : DriverAcceptCommands {
        override val dispatchCount = MutableStateFlow(0)
        val submitted = mutableListOf<DriverAcceptContext>()
        override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult {
            dispatchCount.value++
            submitted += context
            hold?.await()
            pending = next
            return next
        }
        override suspend fun reconcile() = unrelatedGlobalResult ?: pending
        override suspend fun reconcileFor(context: DriverAcceptContext) = pending
        override suspend fun retryPending(context: DriverAcceptContext): DriverAcceptResult {
            explicitRetries++
            return pending
        }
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
    @Test fun explicitRetryIsUserOwnedAndFencedByCurrentContext() = runTest {
        pending = DriverAcceptResult.Unknown(attempt)
        val vm = viewModel(); advanceUntilIdle()
        assertEquals(0, explicitRetries)
        vm.retryPendingAccept(); advanceUntilIdle()
        assertEquals(1, explicitRetries)
        assertEquals(DriverAcceptUiState.Outcome(pending, retryAvailable = false), vm.acceptState.value)
        current = context.copy(matchingRound = 3)
        vm.retryPendingAccept(); advanceUntilIdle()
        assertEquals(1, explicitRetries)
        assertEquals(DriverAcceptUiState.Outcome(pending, retryAvailable = false), vm.acceptState.value)
        vm.reconcileAccept(); advanceUntilIdle()
        vm.retryPendingAccept(); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Outcome(DriverAcceptResult.ContextUnavailable), vm.acceptState.value)
    }
    @Test fun incompleteProductionOfferCannotDispatch() = runTest {
        current = null
        val vm = viewModel(); advanceUntilIdle(); vm.accept(); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Unavailable, vm.acceptState.value)
        assertEquals(0, commands.dispatchCount.value)
    }
    @Test fun aChangedOfferBeforeTheTapDispatchesTheSheetContextExactlyOnce() = runTest {
        // The tap no longer re-reads the current offer. That pre-flight was a GET plus two
        // grant resolutions per tap (measured ~2 s each) spent on a staleness question the
        // accept transaction answers authoritatively - and one it could not answer for the
        // gap it opened. A superseded reservation is refused there with 409 Conflict, which
        // maps to the same offer-superseded exit. This pins the client half: one tap is one
        // dispatch carrying the context the sheet showed. The severities themselves
        // (reservation / round / version / trip) are refused at the authoritative layer and
        // covered by RealDriverAcceptCommandsTest
        // `staleContextIsRefusedByTheAuthoritativeServerInOnePost`.
        current = context
        val vm = viewModel(); advanceUntilIdle()

        current = context.copy(matchingRound = 3)
        vm.accept(); advanceUntilIdle()

        assertEquals("one tap is exactly one dispatch", 1, commands.dispatchCount.value)
        assertEquals(
            "the command must carry the context the sheet showed",
            listOf(context),
            commands.submitted
        )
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
    @Test fun acceptReconcilesOnlyItsReservation() = runTest {
        next = DriverAcceptResult.Acknowledged(attempt, 7, false)
        val unrelated = DriverAcceptAttempt(UUID.randomUUID().toString(), context.copy(
            tripId = UUID.randomUUID().toString(), reservationId = UUID.randomUUID().toString()))
        unrelatedGlobalResult = DriverAcceptResult.Confirmed(unrelated)
        val vm = viewModel(); advanceUntilIdle(); vm.accept(); advanceUntilIdle()
        assertEquals(DriverAcceptUiState.Outcome(next), vm.acceptState.value)
    }
    @Test fun queryOnlyOfferWithDifferentTripCannotEnableAccept() = runTest {
        offer = DriverOfferRef(UUID.randomUUID().toString())
        val vm = viewModel(); advanceUntilIdle(); vm.accept(); advanceUntilIdle()
        assertEquals(0, commands.dispatchCount.value)
    }
}
