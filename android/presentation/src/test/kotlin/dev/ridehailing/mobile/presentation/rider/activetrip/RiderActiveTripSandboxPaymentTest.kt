package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.SandboxPayment
import dev.ridehailing.mobile.domain.trip.SandboxPaymentStatus
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/**
 * ViewModel proofs for the internal mock PSP flow: start → poll → PAID
 * refreshes the canonical Trip, while CANCELLED/EXPIRED and the 5-minute local
 * window stop polling without ever claiming money moved.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripSandboxPaymentTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun snapshot(
        version: Long = 3L,
        onlinePaid: Boolean = false,
        paymentReceiptState: PaymentReceiptState = PaymentReceiptState.CashPendingCollection
    ) = TripSnapshot(
        tripId = "trip-sb",
        state = "COMPLETED",
        statusVersion = version,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 156545L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = "driver-1",
        reservationId = "res-1",
        isPaymentAuthorized = true,
        createdAt = "2026-12-08T11:50:00Z",
        lastUpdatedAt = "2026-12-08T11:55:00Z",
        paymentMethod = "CASH",
        cashCollected = false,
        onlinePaid = onlinePaid,
        onlinePaidAt = if (onlinePaid) "2026-12-08T12:00:00Z" else null,
        paymentReceiptState = paymentReceiptState
    )

    private fun payment(
        status: SandboxPaymentStatus,
        paidAt: String? = null
    ) = SandboxPayment(
        sessionId = "sess-1",
        status = status,
        amountMinor = 156545L,
        currency = "VND",
        expiresAt = "2026-12-08T12:00:00Z",
        checkoutUrl = "https://host/sandbox/checkout/sess-1",
        paidAt = paidAt
    )

    private class FakeSandboxRepository : TripRepository {
        var byIdHandler: (String) -> Result<TripSnapshot?> = { Result.success(null) }
        var startResult: Result<SandboxPayment> =
            Result.failure(UnsupportedOperationException("not stubbed"))
        var startGate: CompletableDeferred<Result<SandboxPayment>>? = null
        val statusResults = ArrayDeque<Result<SandboxPayment>>()
        var statusCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            byIdHandler(tripId)

        override suspend fun startSandboxPayment(tripId: String): Result<SandboxPayment> =
            startGate?.await() ?: startResult

        override suspend fun sandboxPaymentStatus(tripId: String): Result<SandboxPayment> {
            statusCalls++
            return statusResults.removeFirstOrNull()
                ?: Result.failure(UnsupportedOperationException("no status stubbed"))
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = throw UnsupportedOperationException("not used")
    }

    @Test
    fun `start then poll paid refreshes the trip and never invents a session`() = runTest(testDispatcher) {
        val repo = FakeSandboxRepository()
        var trip = snapshot()
        repo.byIdHandler = { Result.success(trip) }
        repo.startResult = Result.success(payment(SandboxPaymentStatus.PENDING))
        repo.statusResults.addLast(
            Result.success(payment(SandboxPaymentStatus.PAID, paidAt = "2026-12-08T12:00:00Z"))
        )
        val vm = RiderActiveTripViewModel("trip-sb", repo)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse((vm.uiState.value as RiderActiveTripUiState.Completed).trip.onlinePaid)

        vm.onAction(RiderActiveTripUiAction.StartSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()
        val awaiting = vm.sandboxPayment.value as SandboxPaymentUiState.AwaitingPayment
        assertTrue(awaiting.startedAtMillis > 0L)

        trip = snapshot(
            version = 4L,
            onlinePaid = true,
            paymentReceiptState = PaymentReceiptState.OnlinePaid("2026-12-08T12:00:00Z")
        )
        vm.onAction(RiderActiveTripUiAction.PollSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SandboxPaymentUiState.Paid, vm.sandboxPayment.value)
        assertEquals(1, repo.statusCalls)
        val completed = vm.uiState.value as RiderActiveTripUiState.Completed
        assertTrue(completed.trip.onlinePaid)
        assertEquals("Trực tuyến (Sandbox)", RiderActiveTripPresentation.paymentLabel(completed.trip))
    }

    @Test
    fun `cancelled session stops polling with an honest state`() = runTest(testDispatcher) {
        val repo = FakeSandboxRepository()
        repo.byIdHandler = { Result.success(snapshot()) }
        repo.startResult = Result.success(payment(SandboxPaymentStatus.PENDING))
        repo.statusResults.addLast(
            Result.success(payment(SandboxPaymentStatus.CANCELLED))
        )
        val vm = RiderActiveTripViewModel("trip-sb", repo)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderActiveTripUiAction.StartSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderActiveTripUiAction.PollSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SandboxPaymentUiState.Cancelled, vm.sandboxPayment.value)
        // A terminal answer stops the loop: repeated ticks are no-ops.
        vm.onAction(RiderActiveTripUiAction.PollSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.statusCalls)
        assertFalse((vm.uiState.value as RiderActiveTripUiState.Completed).trip.onlinePaid)
    }

    @Test
    fun `expired session stops polling with an honest state`() = runTest(testDispatcher) {
        val repo = FakeSandboxRepository()
        repo.byIdHandler = { Result.success(snapshot()) }
        repo.startResult = Result.success(payment(SandboxPaymentStatus.PENDING))
        repo.statusResults.addLast(
            Result.success(payment(SandboxPaymentStatus.EXPIRED))
        )
        val vm = RiderActiveTripViewModel("trip-sb", repo)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderActiveTripUiAction.StartSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderActiveTripUiAction.PollSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SandboxPaymentUiState.Expired, vm.sandboxPayment.value)
        vm.onAction(RiderActiveTripUiAction.PollSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.statusCalls)
    }

    @Test
    fun `five minute window times out without another status read`() = runTest(testDispatcher) {
        val repo = FakeSandboxRepository()
        var clock = 1_000L
        repo.byIdHandler = { Result.success(snapshot()) }
        repo.startResult = Result.success(payment(SandboxPaymentStatus.PENDING))
        val vm = RiderActiveTripViewModel(
            tripId = "trip-sb",
            tripRepository = repo,
            nowEpochMillis = { clock }
        )
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderActiveTripUiAction.StartSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            1_000L,
            (vm.sandboxPayment.value as SandboxPaymentUiState.AwaitingPayment).startedAtMillis
        )

        clock += 5 * 60 * 1_000L
        vm.onAction(RiderActiveTripUiAction.PollSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SandboxPaymentUiState.TimedOut, vm.sandboxPayment.value)
        assertEquals(0, repo.statusCalls)
        assertTrue(
            RiderActiveTripPresentation.sandboxNotice(vm.sandboxPayment.value)!!
                .text.contains("hết thời gian")
        )
    }

    @Test
    fun `screen stop resets a pending observation and no later tick polls`() = runTest(testDispatcher) {
        val repo = FakeSandboxRepository()
        repo.byIdHandler = { Result.success(snapshot()) }
        repo.startResult = Result.success(payment(SandboxPaymentStatus.PENDING))
        val vm = RiderActiveTripViewModel("trip-sb", repo)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderActiveTripUiAction.StartSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.sandboxPayment.value is SandboxPaymentUiState.AwaitingPayment)

        // ON_STOP happens when the Rider leaves for the browser.
        vm.onAction(RiderActiveTripUiAction.SandboxScreenStopped)
        assertEquals(SandboxPaymentUiState.Idle, vm.sandboxPayment.value)

        // Returning must not resume a stale cadence: there is nothing pending.
        vm.onAction(RiderActiveTripUiAction.PollSandboxPayment)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, repo.statusCalls)
    }

    @Test
    fun `a start answer landing after screen stop never revives the spinner`() =
        runTest(testDispatcher) {
            val repo = FakeSandboxRepository()
            repo.byIdHandler = { Result.success(snapshot()) }
            val gate = CompletableDeferred<Result<SandboxPayment>>()
            repo.startGate = gate
            val vm = RiderActiveTripViewModel("trip-sb", repo)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.onAction(RiderActiveTripUiAction.StartSandboxPayment)
            testDispatcher.scheduler.runCurrent()
            assertEquals(SandboxPaymentUiState.Starting, vm.sandboxPayment.value)

            vm.onAction(RiderActiveTripUiAction.SandboxScreenStopped)
            assertEquals(SandboxPaymentUiState.Idle, vm.sandboxPayment.value)

            gate.complete(Result.success(payment(SandboxPaymentStatus.PENDING)))
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                "a late start answer must not leave a spinner after ON_STOP",
                SandboxPaymentUiState.Idle,
                vm.sandboxPayment.value
            )
            assertEquals(0, repo.statusCalls)
        }

    @Test
    fun `a paid canonical snapshot clears the pending sandbox spinner`() =
        runTest(testDispatcher) {
            val repo = FakeSandboxRepository()
            var trip = snapshot()
            repo.byIdHandler = { Result.success(trip) }
            repo.startResult = Result.success(payment(SandboxPaymentStatus.PENDING))
            val vm = RiderActiveTripViewModel("trip-sb", repo)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.onAction(RiderActiveTripUiAction.StartSandboxPayment)
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(vm.sandboxPayment.value is SandboxPaymentUiState.AwaitingPayment)

            // Server truth changes while the screen was away: the trip is paid.
            trip = snapshot(
                version = 4L,
                onlinePaid = true,
                paymentReceiptState = PaymentReceiptState.OnlinePaid("2026-12-08T12:00:00Z")
            )
            vm.onAction(RiderActiveTripUiAction.Refresh)
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue((vm.uiState.value as RiderActiveTripUiState.Completed).trip.onlinePaid)
            assertEquals(SandboxPaymentUiState.Idle, vm.sandboxPayment.value)
            assertFalse(
                RiderActiveTripPresentation.sandboxActionVisible(
                    vm.uiState.value as RiderActiveTripUiState.Canonical,
                    vm.sandboxPayment.value
                )
            )
        }

    @Test
    fun `sandbox status tick is bounded by the five minute window`() {
        assertTrue(SANDBOX_PAYMENT_POLL_INTERVAL_MS > 0L)
        assertEquals(150, SANDBOX_PAYMENT_MAX_POLLS)
        assertTrue(
            SANDBOX_PAYMENT_MAX_POLLS * SANDBOX_PAYMENT_POLL_INTERVAL_MS >= 5 * 60 * 1_000L
        )
    }
}
