package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptAttempt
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
import org.junit.Before
import org.junit.Test

/**
 * The server-owned deadline can pass while Accept already owns the single
 * command mutex.
 *
 * The screen fires `expire()` exactly once per deadline value, so an Expire
 * dropped by `tryLock` is never re-issued: the offer would be neither expired
 * nor reconciled, and the next discovery can stay blocked. A due expiry must
 * therefore always end up either reported to the server or conclusively
 * reconciled, without ever racing Accept into a duplicate submission for the
 * same offer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverOfferExpiryDuringAcceptTest {

    private val dispatcher = StandardTestDispatcher()
    private val session = DriverAcceptSession("driver", UUID.randomUUID().toString(), 1, 1)
    private val context = DriverAcceptContext(
        UUID.randomUUID().toString(), UUID.randomUUID().toString(), 2, 6, "flow", session
    )
    private val observedAt = Instant.now()
    /** Swappable so one case can start from a window that has already closed. */
    private var offer = CurrentDriverOffer(
        context,
        observedAt.plusSeconds(30),
        serverTime = observedAt,
        observedAt = observedAt
    )

    /** Accept blocks here, holding the command mutex, until the test releases it. */
    private val acceptGate = CompletableDeferred<Unit>()
    private var acceptResult: DriverAcceptResult =
        DriverAcceptResult.Confirmed(DriverAcceptAttempt("attempt", context))
    private var reconcileResult: DriverAcceptResult = DriverAcceptResult.NoPendingOperation
    private var expireResult: Result<DriverOfferActionResult> =
        Result.success(DriverOfferActionResult.Expired)

    private var expireCalls = 0
    private var acceptSubmits = 0

    private val authority = object : DriverOfferAuthority {
        override suspend fun currentOffer(): Result<DriverOfferQuery> =
            Result.success(DriverOfferQuery.Current(offer))

        override suspend fun reject(offer: CurrentDriverOffer): Result<DriverOfferActionResult> =
            Result.success(DriverOfferActionResult.Rejected)

        override suspend fun expire(offer: CurrentDriverOffer): Result<DriverOfferActionResult> {
            expireCalls++
            return expireResult
        }
    }

    private val commands = object : DriverAcceptCommands {
        override val dispatchCount = MutableStateFlow(0)
        override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult {
            acceptSubmits++
            dispatchCount.value = acceptSubmits
            acceptGate.await()
            // The post-submit reconcile read sees the same outcome, exactly as
            // the durable command layer reports it.
            reconcileResult = acceptResult
            return acceptResult
        }

        override suspend fun reconcile() = reconcileResult
        override suspend fun reconcileFor(context: DriverAcceptContext) = reconcileResult
        override suspend fun retryPending(context: DriverAcceptContext) = DriverAcceptResult.NoPendingOperation
        override fun addSessionInvalidationListener(listener: () -> Unit): () -> Unit = {}
    }

    private fun viewModel() = DriverOfferViewModel(
        driverOfferRepository = object : DriverOfferRepository {
            override suspend fun getCurrentOffer(): Result<DriverOfferRef?> =
                Result.success(DriverOfferRef(context.tripId))
        },
        acceptCommands = commands,
        acceptContextRepository = DriverAcceptContextRepository { context },
        offerAuthority = authority
    )

    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    @Test
    fun `a refused Accept on a closed window releases the command lock`() = runTest {
        // Scope, stated precisely so this is never mistaken for a guard on the
        // stranded-expiry property: this case proves only that the refusal does not
        // HOLD the command exclusion domain. The window is already provably closed,
        // so Accept refuses without issuing a command, and the Expire that follows
        // must be able to take the lock and reach the server on its own - which it
        // does on the pre-repair code too, because the old branch also unlocked
        // before returning. The discriminating proof for the deferred-drain repair
        // is `a refused Accept drains an expiry that is already pending` below.
        offer = CurrentDriverOffer(
            context,
            observedAt.minusSeconds(1),
            serverTime = observedAt,
            observedAt = observedAt
        )
        val vm = viewModel()
        advanceUntilIdle()

        vm.accept()
        advanceUntilIdle()
        assertEquals(0, acceptSubmits)
        assertEquals(
            DriverAcceptUiState.Outcome(DriverAcceptResult.ContextUnavailable),
            vm.acceptState.value
        )

        vm.expire()
        advanceUntilIdle()

        assertEquals(
            "the refusal must leave the lock free, so the expiry reports immediately",
            1,
            expireCalls
        )
        assertEquals(DriverOfferActionUiState.Expired, vm.actionState.value)
    }

    @Test
    fun `a refused Accept drains an expiry that is already pending`() = runTest {
        offer = CurrentDriverOffer(
            context,
            observedAt.minusSeconds(1),
            serverTime = observedAt,
            observedAt = observedAt
        )
        val vm = viewModel()
        advanceUntilIdle()

        // White box, deliberately: the intent is only ever set inside accept()'s
        // three synchronous statements when a concurrent Expire loses tryLock, so
        // a single-threaded test cannot schedule that interleave. Setting the
        // intent directly proves the one release path that used to drop it now
        // drains it through the same tail as every other command.
        val pendingIntent = DriverOfferViewModel::class.java.getDeclaredField("dueExpiryPending")
        pendingIntent.isAccessible = true
        pendingIntent.setBoolean(vm, true)

        vm.accept()
        advanceUntilIdle()

        assertEquals(
            DriverAcceptUiState.Outcome(DriverAcceptResult.ContextUnavailable),
            vm.acceptState.value
        )
        assertEquals("the refusal must not dispatch Accept", 0, acceptSubmits)
        assertEquals("the refusal must drain the pending expiry", 1, expireCalls)
        assertEquals(DriverOfferActionUiState.Expired, vm.actionState.value)
    }

    @Test
    fun `a deadline reached while Accept is in flight is still reported`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.accept()
        advanceUntilIdle()
        assertEquals("Accept must hold the mutex", 1, acceptSubmits)

        // The server-owned deadline passes now; the screen calls expire() once.
        vm.expire()
        advanceUntilIdle()
        assertEquals("the lock is held, so nothing may be sent yet", 0, expireCalls)

        acceptGate.complete(Unit)
        advanceUntilIdle()

        assertEquals("the due expiry must reach the server exactly once", 1, expireCalls)
        assertEquals(DriverOfferActionUiState.Expired, vm.actionState.value)
        assertEquals("one offer never has two submissions", 1, commands.dispatchCount.value)
    }

    @Test
    fun `a due expiry is not re-issued after it has been reported`() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.accept()
        advanceUntilIdle()
        vm.expire()
        advanceUntilIdle()
        acceptGate.complete(Unit)
        advanceUntilIdle()

        // Any later idle pass must not produce a second Expire for this offer.
        advanceUntilIdle()
        assertEquals(1, expireCalls)
    }

    @Test
    fun `the server still decides and a deferred expiry can answer NotExpired`() = runTest {
        expireResult = Result.success(DriverOfferActionResult.NotExpired)
        val vm = viewModel()
        advanceUntilIdle()

        vm.accept()
        advanceUntilIdle()
        vm.expire()
        advanceUntilIdle()
        acceptGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, expireCalls)
        assertEquals(DriverOfferActionUiState.NotExpired, vm.actionState.value)
    }

    @Test
    fun `an acknowledged Accept resolves the offer so no expiry is reported`() = runTest {
        acceptResult = DriverAcceptResult.Acknowledged(DriverAcceptAttempt("attempt", context), 7, false)
        val vm = viewModel()
        advanceUntilIdle()

        vm.accept()
        advanceUntilIdle()
        vm.expire()
        advanceUntilIdle()
        acceptGate.complete(Unit)
        advanceUntilIdle()

        // The Trip now belongs to this Driver: an expiry report for the same
        // offer would be a contradictory command.
        assertEquals(0, expireCalls)
        assertEquals(1, commands.dispatchCount.value)
    }

    @Test
    fun `a conflicted Accept leaves the due expiry to the server`() = runTest {
        acceptResult = DriverAcceptResult.Conflict
        val vm = viewModel()
        advanceUntilIdle()

        vm.accept()
        advanceUntilIdle()
        vm.expire()
        advanceUntilIdle()
        acceptGate.complete(Unit)
        advanceUntilIdle()

        // Conflict means the reservation is not ours; the expiry must still be
        // reported so the server can release/reconcile it.
        assertEquals(DriverAcceptUiState.Outcome(DriverAcceptResult.Conflict), vm.acceptState.value)
        assertEquals(1, expireCalls)
    }
}
