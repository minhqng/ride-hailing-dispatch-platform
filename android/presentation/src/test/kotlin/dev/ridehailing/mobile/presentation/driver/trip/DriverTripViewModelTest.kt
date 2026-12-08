package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.chat.ChatUnread
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.CashCollectionRecord
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import dev.ridehailing.mobile.presentation.chat.TestChatRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverTripViewModelTest {

    @Test
    fun `failed refresh retains last confirmed Trip without inventing progress`() = runTest {
        val base = FakeTripRepo(sampleTrip("READY_TO_START"))
        var failRead = false
        val repo = object : TripRepository by base {
            override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> =
                if (failRead) Result.failure(java.io.IOException("Network unavailable")) else base.getTripById(tripId)
        }
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "res-101", repo)
        advanceUntilIdle()
        failRead = true
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()
        val error = viewModel.uiState.value as DriverTripUiState.Error
        assertEquals("trip-case-a", error.lastKnownTrip!!.tripId)
        assertEquals(10L, error.lastKnownTrip.statusVersion)
        assertEquals(0, base.startCalls)
        assertFalse(viewModel.canStartTrip)
    }

    @Test
    fun `session invalidation suppresses a late Trip response and all further commands`() = runTest {
        val pending = kotlinx.coroutines.CompletableDeferred<Result<TripSnapshot?>>()
        val base = FakeTripRepo(sampleTrip("IN_PROGRESS"))
        val repo = object : TripRepository by base {
            override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> =
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { pending.await() }
        }
        var invalidate: ((String?) -> Unit)? = null
        val grants = object : dev.ridehailing.mobile.domain.driver.DriverSessionGrants {
            override fun addInvalidationListener(listener: (String?) -> Unit): () -> Unit {
                invalidate = listener
                return { invalidate = null }
            }
            override suspend fun persistedSessionEpoch(): Long? = 1
            override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
        }
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "res-101", repo,
            sessionGrants = grants)
        testScheduler.runCurrent()
        invalidate!!.invoke("different-account")
        pending.complete(Result.success(sampleTrip("IN_PROGRESS")))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is DriverTripUiState.Error)
        assertTrue((viewModel.uiState.value as DriverTripUiState.Error).message.contains("Session changed"))
        viewModel.completeRide()
        advanceUntilIdle()
        assertEquals(0, base.completeCalls)
        assertFalse(viewModel.canStartTrip)
    }

    @Test
    fun `session invalidation prevents a late identity lookup from loading another Trip`() = runTest {
        val pending = kotlinx.coroutines.CompletableDeferred<Result<DriverState>>()
        val driver = object : DriverRepository by FakeDriverRepo() {
            override suspend fun getDriverState(): Result<DriverState> =
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { pending.await() }
        }
        val base = FakeTripRepo(sampleTrip("IN_PROGRESS"))
        var reads = 0
        val repo = object : TripRepository by base {
            override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> {
                reads++
                return base.getTripById(tripId)
            }
        }
        var invalidate: ((String?) -> Unit)? = null
        val grants = object : dev.ridehailing.mobile.domain.driver.DriverSessionGrants {
            override fun addInvalidationListener(listener: (String?) -> Unit): () -> Unit {
                invalidate = listener
                return { invalidate = null }
            }
            override suspend fun persistedSessionEpoch(): Long? = 1
            override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
        }
        val viewModel = DriverTripViewModel("trip-case-a", tripRepository = repo, driverRepository = driver, sessionGrants = grants)
        testScheduler.runCurrent()
        invalidate!!.invoke("different-account")
        pending.complete(Result.success(DriverState("driver-101", DriverStatus.ON_TRIP, 6, "trip-case-a", "res-101")))
        advanceUntilIdle()
        assertEquals(0, reads)
        assertEquals("", viewModel.driverId)
        assertTrue((viewModel.uiState.value as DriverTripUiState.Error).message.contains("Session changed"))
    }

    @Test
    fun `session invalidation suppresses a late offline navigation callback`() = runTest {
        val pending = kotlinx.coroutines.CompletableDeferred<Result<DriverState>>()
        val driver = object : DriverRepository by FakeDriverRepo() {
            override suspend fun goOffline(): Result<DriverState> =
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { pending.await() }
        }
        var invalidate: ((String?) -> Unit)? = null
        val grants = object : dev.ridehailing.mobile.domain.driver.DriverSessionGrants {
            override fun addInvalidationListener(listener: (String?) -> Unit): () -> Unit {
                invalidate = listener
                return { invalidate = null }
            }
            override suspend fun persistedSessionEpoch(): Long? = 1
            override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
        }
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "res-101",
            FakeTripRepo(sampleTrip("COMPLETED")), driver, sessionGrants = grants)
        advanceUntilIdle()
        var navigations = 0
        viewModel.driverGoOffline { navigations++ }
        testScheduler.runCurrent()
        invalidate!!.invoke("different-account")
        pending.complete(Result.success(DriverState("driver-101", DriverStatus.OFFLINE, 7, null, null)))
        advanceUntilIdle()
        assertEquals(0, navigations)
        assertTrue((viewModel.uiState.value as DriverTripUiState.Error).message.contains("Session changed"))
    }

    @Test
    fun `completed Trip renders the server Payment review projection`() = runTest {
        val repo = FakeTripRepo(sampleTrip("COMPLETED").copy(paymentReceiptState = PaymentReceiptState.PendingReview()))
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "res-101", repo)
        advanceUntilIdle()
        val completed = viewModel.uiState.value as DriverTripUiState.Completed
        assertTrue(completed.paymentState is PaymentReceiptState.PendingReview)
        assertEquals("Đang chờ duyệt thanh toán", completed.paymentStatusText)
        assertFalse(completed.paymentState.isSettled)
    }

    @Test
    fun `prepaid online trip hides the cash card and refuses cash confirmation`() = runTest {
        val repo = FakeTripRepo(
            sampleTrip("COMPLETED").copy(
                paymentMethod = "CASH",
                onlinePaid = true,
                onlinePaidAt = "2026-12-08T12:00:00Z",
                paymentReceiptState = PaymentReceiptState.OnlinePaid("2026-12-08T12:00:00Z")
            )
        )
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "res-101", repo)
        advanceUntilIdle()

        val completed = viewModel.uiState.value as DriverTripUiState.Completed
        assertTrue(completed.trip.onlinePaid)
        assertTrue(completed.paymentState is PaymentReceiptState.OnlinePaid)
        assertNull(completed.cashCollection)
        assertEquals("Đã thanh toán online", completed.paymentStatusText)

        viewModel.onAction(DriverTripUiAction.RequestCashCollectionConfirm)
        viewModel.onAction(DriverTripUiAction.ConfirmCashCollection)
        advanceUntilIdle()
        assertEquals(0, repo.cashOperations.size)
    }

    @Test
    fun cashConfirmationRequiresDeliberateActionAndRecoversACommittedUnknownOutcome() = runTest {
        val repo = FakeTripRepo(sampleTrip("COMPLETED").copy(
            paymentMethod = "CASH",
            paymentReceiptState = PaymentReceiptState.CashPendingCollection
        ))
        repo.failCashAfterCommit = true
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "", repo)
        advanceUntilIdle()
        viewModel.onAction(DriverTripUiAction.ConfirmCashCollection)
        assertTrue(repo.cashOperations.isEmpty())

        viewModel.onAction(DriverTripUiAction.RequestCashCollectionConfirm)
        viewModel.onAction(DriverTripUiAction.ConfirmCashCollection)
        viewModel.onAction(DriverTripUiAction.ConfirmCashCollection)
        advanceUntilIdle()
        assertEquals(1, repo.cashOperations.size)
        val completed = viewModel.uiState.value as DriverTripUiState.Completed
        val confirmed = completed.cashCollection as DriverTripUiState.CashCollectionUiState.Confirmed
        assertEquals(120000L, confirmed.collectedAmountMinor)
        assertEquals(PaymentReceiptState.CashCollected(120000L, "2026-10-25T10:15:00Z", "driver-101"), completed.paymentState)

        val reopened = DriverTripViewModel("trip-case-a", "driver-101", "", repo)
        advanceUntilIdle()
        assertEquals(completed.paymentState, (reopened.uiState.value as DriverTripUiState.Completed).paymentState)
    }

    @Test
    fun cashConfirmationRetriesTheTripScopedEndpointAfterAnUnconfirmedOutcome() = runTest {
        val repo = FakeTripRepo(sampleTrip("COMPLETED").copy(
            paymentMethod = "CASH",
            paymentReceiptState = PaymentReceiptState.CashPendingCollection
        ))
        repo.failCashBeforeCommit = true
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "", repo)
        advanceUntilIdle()

        repeat(2) {
            viewModel.onAction(DriverTripUiAction.RequestCashCollectionConfirm)
            viewModel.onAction(DriverTripUiAction.ConfirmCashCollection)
            advanceUntilIdle()
        }

        assertEquals(2, repo.cashOperations.size)
        assertEquals("trip-case-a", repo.cashOperations.first())
        assertEquals(repo.cashOperations.first(), repo.cashOperations.last())
        assertTrue((viewModel.uiState.value as DriverTripUiState.Completed).paymentState is PaymentReceiptState.CashCollected)
    }

    @Test
    fun alreadyCollectedCashTripRendersConfirmationAndNoConfirmAffordance() = runTest {
        val repo = FakeTripRepo(sampleTrip("COMPLETED").copy(
            paymentMethod = "CASH",
            cashCollected = true,
            cashCollectedAt = "2026-10-25T10:15:00Z",
            paymentReceiptState = PaymentReceiptState.CashCollected(120000L, "2026-10-25T10:15:00Z", "driver-101")
        ))
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "", repo)
        advanceUntilIdle()

        val completed = viewModel.uiState.value as DriverTripUiState.Completed
        assertTrue(completed.trip.cashCollected)
        val confirmed = completed.cashCollection as DriverTripUiState.CashCollectionUiState.Confirmed
        assertEquals(120000L, confirmed.collectedAmountMinor)
        assertEquals("2026-10-25T10:15:00Z", confirmed.confirmedAt)
        assertEquals("Đã thu tiền mặt", completed.paymentStatusText)

        // Already collected: the deliberate dialog cannot reopen.
        viewModel.onAction(DriverTripUiAction.RequestCashCollectionConfirm)
        assertFalse(
            (viewModel.uiState.value as DriverTripUiState.Completed).cashCollection
                is DriverTripUiState.CashCollectionUiState.AwaitingConfirmation
        )
        assertEquals(0, repo.cashOperations.size)
    }

    @Test
    fun nonCashCompletedTripHasNoCashCollectionAffordance() = runTest {
        val repo = FakeTripRepo(sampleTrip("COMPLETED").copy(
            paymentMethod = "CARD",
            paymentReceiptState = PaymentReceiptState.Captured()
        ))
        val viewModel = DriverTripViewModel("trip-case-a", "driver-101", "", repo)
        advanceUntilIdle()

        val completed = viewModel.uiState.value as DriverTripUiState.Completed
        assertNull(completed.cashCollection)
        viewModel.onAction(DriverTripUiAction.RequestCashCollectionConfirm)
        assertNull((viewModel.uiState.value as DriverTripUiState.Completed).cashCollection)
        assertEquals(0, repo.cashOperations.size)
    }

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val pickup = GeoPoint(10.772, 106.698)
    private val dropoff = GeoPoint(10.818, 106.652)

    private fun sampleTrip(
        state: String = "READY_TO_START",
        version: Long = 10L,
        isPaymentAuthorized: Boolean = true,
        driverId: String? = "driver-101",
        reservationId: String? = "res-101"
    ) = TripSnapshot(
        tripId = "trip-case-a",
        state = state,
        statusVersion = version,
        pickup = pickup,
        dropoff = dropoff,
        fareAmountMinor = 120000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = driverId,
        reservationId = reservationId,
        isPaymentAuthorized = isPaymentAuthorized,
        createdAt = "2026-10-25T10:00:00Z",
        lastUpdatedAt = "2026-10-25T10:05:00Z"
    )

    @Test
    fun `chat unread badge polls while the active Trip screen is started and clears`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val chat = TestChatRepository {
            Result.success(ChatUnread(unreadCount = 2, lastMessageId = "m5"))
        }
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            chatRepository = chat
        )
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.PollChatUnread)
        advanceUntilIdle()

        assertEquals(1, chat.unreadCalls)
        assertEquals(2, viewModel.chatUnreadCount.value)

        viewModel.onAction(DriverTripUiAction.ClearChatUnread)
        assertEquals(0, viewModel.chatUnreadCount.value)
    }

    private class FakeDriverLocationSource : DriverLocationSource {
        val sampleFlow = kotlinx.coroutines.flow.MutableSharedFlow<LocationSample>()
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = sampleFlow
    }

    private class FakeDriverRepo(
        var state: DriverState = DriverState("driver-101", DriverStatus.RESERVED, 5, "trip-case-a", "res-101")
    ) : DriverRepository {
        var goOfflineCalls = 0
        override suspend fun getDriverState(): Result<DriverState> = Result.success(state)
        override suspend fun goOnline(): Result<DriverState> = Result.success(state)
        override suspend fun goOffline(): Result<DriverState> {
            goOfflineCalls++
            state = state.copy(status = DriverStatus.OFFLINE, currentTripId = null, currentReservationId = null)
            return Result.success(state)
        }
    }

    private class FakeTripRepo(
        var snapshot: TripSnapshot?
    ) : TripRepository {
        var startCalls = 0
        var completeCalls = 0
        var getByIdCalls = 0
        var failNextStartWithUnknown = false
        var failNextCompleteWithUnknown = false

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(snapshot)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            getByIdCalls++
            return Result.success(snapshot)
        }
        override suspend fun createRide(pickup: GeoPoint, dropoff: GeoPoint, idempotencyKey: String) = throw NotImplementedError()

        override suspend fun startTrip(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
            pickupChallengeId: String?
        ): Result<TripSnapshot> {
            startCalls++
            if (failNextStartWithUnknown) {
                failNextStartWithUnknown = false
                return Result.failure(AppErrorException(AppError.UnknownOutcome("Network timeout", tripId)))
            }
            val current = snapshot ?: return Result.failure(AppErrorException(AppError.Conflict("Not found", tripId)))
            if (current.state == "IN_PROGRESS") return Result.success(current)
            val updated = current.copy(state = "IN_PROGRESS", statusVersion = current.statusVersion + 1L)
            snapshot = updated
            return Result.success(updated)
        }

        override suspend fun completeTrip(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String
        ): Result<TripSnapshot> {
            completeCalls++
            if (failNextCompleteWithUnknown) {
                failNextCompleteWithUnknown = false
                return Result.failure(AppErrorException(AppError.UnknownOutcome("Network timeout", tripId)))
            }
            val current = snapshot ?: return Result.failure(AppErrorException(AppError.Conflict("Not found", tripId)))
            if (current.state == "COMPLETED") return Result.success(current)
            val updated = current.copy(state = "COMPLETED", statusVersion = current.statusVersion + 1L)
            snapshot = updated
            return Result.success(updated)
        }

        var failCashAfterCommit = false
        var failCashBeforeCommit = false
        val cashOperations = mutableListOf<String>()

        override suspend fun confirmCashCollected(tripId: String): Result<TripSnapshot> {
            cashOperations += tripId
            val unknown = AppErrorException(AppError.UnknownOutcome("Connection lost", tripId))
            if (failCashBeforeCommit) {
                failCashBeforeCommit = false
                return Result.failure(unknown)
            }
            val current = snapshot
                ?: return Result.failure(AppErrorException(AppError.Conflict("Not found", tripId)))
            if (current.cashCollected) return Result.success(current)
            val confirmedAt = "2026-10-25T10:15:00Z"
            val updated = current.copy(
                cashCollected = true,
                cashCollectedAt = confirmedAt,
                paymentReceiptState = PaymentReceiptState.CashCollected(
                    collectedAmountMinor = 120000L,
                    confirmedAt = confirmedAt,
                    confirmedByDriverId = current.assignedDriverId ?: "driver-101"
                )
            )
            snapshot = updated
            return if (failCashAfterCommit) Result.failure(unknown) else Result.success(updated)
        }

        override suspend fun confirmCashCollection(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
            matchingRound: Int,
            operationId: String,
            collectedAmountMinor: Long?
        ): Result<CashCollectionRecord> {
            cashOperations += operationId
            val unknown = AppErrorException(AppError.UnknownOutcome("Connection lost", tripId))
            if (failCashBeforeCommit) {
                failCashBeforeCommit = false
                return Result.failure(unknown)
            }
            val record = CashCollectionRecord(tripId, 120000L, "VND", "2026-10-25T10:15:00Z", driverId)
            snapshot = snapshot?.copy(paymentReceiptState = PaymentReceiptState.CashCollected(
                record.collectedAmountMinor, record.confirmedAt, record.confirmedByDriverId
            ))
            return if (failCashAfterCommit) Result.failure(unknown) else Result.success(record)
        }

        var rescueCalls = 0
        var lastRescueDriverId = ""
        var lastRescueReservationId = ""
        var failNextRescueWithUnknown = false
        var failNextRescueWithConflict = false

        override suspend fun reportUnableToPickup(
            tripId: String,
            expectedVersion: Long,
            driverId: String,
            reservationId: String,
            matchingRound: Int
        ): Result<TripSnapshot> {
            rescueCalls++
            lastRescueDriverId = driverId
            lastRescueReservationId = reservationId
            if (failNextRescueWithUnknown) {
                failNextRescueWithUnknown = false
                return Result.failure(AppErrorException(AppError.UnknownOutcome("Network timeout during rescue", tripId)))
            }
            if (failNextRescueWithConflict) {
                failNextRescueWithConflict = false
                return Result.failure(AppErrorException(AppError.Conflict("Reservation superseded", tripId)))
            }
            val current = snapshot ?: return Result.failure(AppErrorException(AppError.Conflict("Not found", tripId)))
            val updated = current.copy(
                state = "RECOVERING",
                statusVersion = current.statusVersion + 1L,
                assignedDriverId = null,
                reservationId = null
            )
            snapshot = updated
            return Result.success(updated)
        }
    }

    @Test
    fun `initial load maps READY_TO_START to ReadyToStart state (D-W10-01)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val driverRepo = FakeDriverRepo()

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverTripUiState.ReadyToStart)
        val ready = state as DriverTripUiState.ReadyToStart
        assertEquals("trip-case-a", ready.trip.tripId)
        assertTrue(ready.trip.isPaymentAuthorized)
        assertEquals("READY_TO_START", ready.trip.state)
    }

    @Test
    fun `pickup verification contract blocks start until verified (D-W10-02)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val driverRepo = FakeDriverRepo()

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        var state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(PickupVerificationState.Unverified, state.pickupVerificationState)
        assertFalse(viewModel.canStartTrip)

        // Attempting to start without verification is rejected
        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(0, tripRepo.startCalls)

        // Setting verified pickup state via test seam unlocks start capability (D-W10-02)
        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-sample-123", "pin-1234"))
        advanceUntilIdle()

        state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertTrue(state.pickupVerificationState.isVerified)
        assertTrue(viewModel.canStartTrip)
    }

    @Test
    fun `startRide successfully advances to InProgress and updates driver state (D-W10-03, D-W10-05)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val driverRepo = FakeDriverRepo()
        val trackingCoordinator = DriverTrackingCoordinator(FakeDriverLocationSource())

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo,
            trackingCoordinator = trackingCoordinator
        )
        advanceUntilIdle()

        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-sample-123", "pin-1234"))
        advanceUntilIdle()

        viewModel.startRide()
        advanceUntilIdle()

        assertEquals(1, tripRepo.startCalls)
        val state = viewModel.uiState.value
        assertTrue(state is DriverTripUiState.InProgress)
        val inProgress = state as DriverTripUiState.InProgress
        assertEquals("IN_PROGRESS", inProgress.trip.state)
        assertEquals(11L, inProgress.trip.statusVersion)
        assertEquals(DriverStatus.ON_TRIP, inProgress.driverStatus)
    }

    @Test
    fun `start duplicate replay returns canonical InProgress idempotently (D-W10-04)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("IN_PROGRESS", 11L, true))
        val driverRepo = FakeDriverRepo(DriverState("driver-101", DriverStatus.ON_TRIP, 6, "trip-case-a", "res-101"))

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is DriverTripUiState.InProgress)

        // Calling start on already IN_PROGRESS trip is idempotent
        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-1", "pin-1"))
        viewModel.startRide()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverTripUiState.InProgress)
        assertEquals("IN_PROGRESS", (state as DriverTripUiState.InProgress).trip.state)
    }

    @Test
    fun `start network timeout reconciles canonical state without blind retry (D-W10-04)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        tripRepo.failNextStartWithUnknown = true
        val driverRepo = FakeDriverRepo()

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-1", "pin-1"))
        advanceUntilIdle()

        viewModel.startRide()
        advanceUntilIdle()

        assertEquals(1, tripRepo.startCalls)
        val state = viewModel.uiState.value
        assertTrue(state is DriverTripUiState.UnknownOutcome)

        // Reconcile checks canonical state (does NOT re-execute startTrip blindly)
        tripRepo.snapshot = sampleTrip("IN_PROGRESS", 11L, true)
        viewModel.onAction(DriverTripUiAction.ReconcileUnknown)
        advanceUntilIdle()

        assertEquals(1, tripRepo.startCalls) // No additional start call made!
        assertTrue(tripRepo.getByIdCalls >= 2)
        assertTrue(viewModel.uiState.value is DriverTripUiState.InProgress)
    }

    @Test
    fun `completeRide transitions InProgress to Completed with payment receipt (D-W10-06, D-W10-08)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("IN_PROGRESS", 11L, true))
        val driverRepo = FakeDriverRepo(DriverState("driver-101", DriverStatus.ON_TRIP, 6, "trip-case-a", "res-101"))

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is DriverTripUiState.InProgress)
        viewModel.completeRide()
        advanceUntilIdle()

        assertEquals(1, tripRepo.completeCalls)
        val state = viewModel.uiState.value
        assertTrue(state is DriverTripUiState.Completed)
        val completed = state as DriverTripUiState.Completed
        assertEquals("COMPLETED", completed.trip.state)
        // D-W10-08: Truthful payment presentation
        assertEquals("Chuyến đi đã hoàn tất.", completed.rideCompletionText)
        assertNotNull(completed.paymentState)
        assertTrue(completed.paymentState is PaymentReceiptState.Unavailable)
        assertFalse(completed.paymentState.isSettled)
    }

    @Test
    fun `complete duplicate replay returns canonical Completed idempotently (D-W10-07)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("COMPLETED", 12L, true))
        val driverRepo = FakeDriverRepo(DriverState("driver-101", DriverStatus.AVAILABLE, 7, null, null))

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is DriverTripUiState.Completed)
        viewModel.completeRide()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is DriverTripUiState.Completed)
    }

    @Test
    fun `completed trip is never rolled back on payment capture delay or review (RHI-023, D-W10-08)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("COMPLETED", 12L, true))
        val driverRepo = FakeDriverRepo()

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.Completed
        assertEquals("COMPLETED", state.trip.state)
        assertTrue(state.paymentState is PaymentReceiptState.Unavailable)
        assertFalse(state.paymentState.isSettled)
    }

    @Test
    fun `completed trip without payment result reports unavailable`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("COMPLETED", 12L, false))
        val driverRepo = FakeDriverRepo()

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.Completed
        assertEquals("COMPLETED", state.trip.state)
        assertTrue(state.paymentState is PaymentReceiptState.Unavailable)
        assertEquals("Không có thông tin thanh toán", state.paymentStatusText)
    }

    @Test
    fun `unverified or failed pickup challenge strictly fails closed in startRide`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val driverRepo = FakeDriverRepo()

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo
        )
        advanceUntilIdle()

        // 1. Unverified initially
        assertFalse(viewModel.canStartTrip)
        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(0, tripRepo.startCalls)

        // 2. Failed verification
        viewModel.setPickupVerificationForTesting(PickupVerificationState.Failed("PIN mismatch"))
        advanceUntilIdle()
        assertFalse(viewModel.canStartTrip)
        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(0, tripRepo.startCalls)

        // 3. Verifying state (in-flight)
        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verifying)
        advanceUntilIdle()
        assertFalse(viewModel.canStartTrip)
        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(0, tripRepo.startCalls)
    }

    @Test
    fun `inProgress uiState dynamically reflects tracking coordinator state`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("IN_PROGRESS", 11L, true))
        val driverRepo = FakeDriverRepo(DriverState("driver-101", DriverStatus.ON_TRIP, 6, "trip-case-a", "res-101"))
        val trackingCoordinator = DriverTrackingCoordinator(FakeDriverLocationSource())

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo,
            trackingCoordinator = trackingCoordinator
        )
        advanceUntilIdle()

        // Initial state before tracking started: Stopped
        var inProgress = viewModel.uiState.value as DriverTripUiState.InProgress
        assertTrue(inProgress.trackingState is TrackingState.Stopped)

        // Start tracking
        trackingCoordinator.startTracking(this)
        advanceUntilIdle()

        inProgress = viewModel.uiState.value as DriverTripUiState.InProgress
        assertTrue(inProgress.trackingState is TrackingState.Running)

        // Stop tracking
        trackingCoordinator.stopTracking()
        advanceUntilIdle()

        inProgress = viewModel.uiState.value as DriverTripUiState.InProgress
        assertTrue(inProgress.trackingState is TrackingState.Stopped)
    }

    @Test
    fun `tracking policy maintains tracking during ON_TRIP and stops on OFFLINE (D-W10-09, D-W10-10)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("IN_PROGRESS", 11L, true))
        val driverRepo = FakeDriverRepo(DriverState("driver-101", DriverStatus.ON_TRIP, 6, "trip-case-a", "res-101"))
        val trackingCoordinator = DriverTrackingCoordinator(FakeDriverLocationSource())
        trackingCoordinator.startTracking(this)

        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo,
            trackingCoordinator = trackingCoordinator
        )
        advanceUntilIdle()

        // Tracking must stay running during ON_TRIP (D-W10-09)
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Running)

        // After trip completion and driver going offline, tracking must be stopped (D-W10-10)
        viewModel.completeRide()
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.DriverGoOffline())
        advanceUntilIdle()

        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Stopped)
    }
    @Test
    fun offlineFailureKeepsTheDriverOnTheTripScreen() = runTest {
        val unknown = AppErrorException(AppError.UnknownOutcome(
            message = "Offline outcome unknown",
            retryDirective = RetryDirective.RECONCILE_EXISTING
        ))
        val driverRepo = object : DriverRepository {
            override suspend fun getDriverState() = Result.success(
                DriverState("driver-101", DriverStatus.ON_TRIP, 6, "trip-case-a", "res-101"))
            override suspend fun goOnline() = getDriverState()
            override suspend fun goOffline(): Result<DriverState> = Result.failure(unknown)
        }
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a", driverId = "driver-101", reservationId = "res-101",
            tripRepository = FakeTripRepo(sampleTrip("IN_PROGRESS")), driverRepository = driverRepo
        )
        advanceUntilIdle()
        var navigated = false
        viewModel.driverGoOffline { navigated = true }
        advanceUntilIdle()
        assertFalse(navigated)
        assertTrue(viewModel.uiState.value is DriverTripUiState.UnknownOutcome)
    }

    @Test
    fun offlineReconciliationQueriesDriverAuthority() = runTest {
        val unknown = AppErrorException(AppError.UnknownOutcome(message = "Driver outcome unknown"))
        var driverReads = 0
        val driverRepo = object : DriverRepository {
            override suspend fun getDriverState(): Result<DriverState> {
                driverReads++
                return Result.failure(unknown)
            }
            override suspend fun goOnline() = getDriverState()
            override suspend fun goOffline(): Result<DriverState> = Result.failure(unknown)
        }
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a", driverId = "driver-101", reservationId = "res-101",
            tripRepository = FakeTripRepo(sampleTrip("COMPLETED")), driverRepository = driverRepo
        )
        advanceUntilIdle()
        viewModel.driverGoOffline()
        advanceUntilIdle()
        viewModel.onAction(DriverTripUiAction.ReconcileUnknown)
        advanceUntilIdle()
        assertEquals(1, driverReads)
        assertTrue(viewModel.uiState.value is DriverTripUiState.UnknownOutcome)
    }

    @Test
    fun `canReportUnableToPickup is true in pre-start states DRIVER_ACCEPTED and READY_TO_START (D-W11-01)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("DRIVER_ACCEPTED", 10L, false))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        assertTrue(viewModel.canReportUnableToPickup)
        assertTrue(viewModel.uiState.value is DriverTripUiState.Accepted)

        // Now test READY_TO_START
        tripRepo.snapshot = sampleTrip("READY_TO_START", 10L, true)
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        assertTrue(viewModel.canReportUnableToPickup)
        assertTrue(viewModel.uiState.value is DriverTripUiState.ReadyToStart)
    }

    @Test
    fun `canReportUnableToPickup is false in IN_PROGRESS, COMPLETED, or when identity mismatched (D-W11-01)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("IN_PROGRESS", 11L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        assertFalse(viewModel.canReportUnableToPickup)

        // Completed
        tripRepo.snapshot = sampleTrip("COMPLETED", 12L, true)
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        assertFalse(viewModel.canReportUnableToPickup)

        // Mismatched driver
        tripRepo.snapshot = sampleTrip("READY_TO_START", 10L, true, driverId = "other-driver")
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        assertFalse(viewModel.canReportUnableToPickup)
    }

    @Test
    fun `canReportUnableToPickup fails closed when canonical assignedDriverId or reservationId is null (HIGH-01)`() = runTest {
        // Null assignedDriverId in canonical snapshot
        val tripRepoNullDriver = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true, driverId = null, reservationId = "res-101"))
        val vmNullDriver = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepoNullDriver,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()
        assertFalse("Must fail closed when canonical assignedDriverId is null", vmNullDriver.canReportUnableToPickup)

        // Null reservationId in canonical snapshot
        val tripRepoNullRes = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true, driverId = "driver-101", reservationId = null))
        val vmNullRes = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepoNullRes,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()
        assertFalse("Must fail closed when canonical reservationId is null", vmNullRes.canReportUnableToPickup)

        // Blank authenticated driverId or reservationId
        val tripRepoValid = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true, driverId = "driver-101", reservationId = "res-101"))
        val vmBlankDriver = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "",
            reservationId = "res-101",
            tripRepository = tripRepoValid,
            driverRepository = null
        )
        advanceUntilIdle()
        assertFalse("Must fail closed when authenticated driverId is blank", vmBlankDriver.canReportUnableToPickup)

        val vmBlankRes = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "",
            tripRepository = tripRepoValid,
            driverRepository = null
        )
        advanceUntilIdle()
        assertFalse("Must fail closed when authenticated reservationId is blank", vmBlankRes.canReportUnableToPickup)
    }

    @Test
    fun `ConfirmUnableToPickup without prior Request is a no-op and generates zero rescue calls (MEDIUM-01)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        // Directly invoke Confirm without prior Request
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        assertEquals("Zero rescue calls when Confirm is invoked without prior Request", 0, tripRepo.rescueCalls)
        assertTrue("UI state must remain ReadyToStart", viewModel.uiState.value is DriverTripUiState.ReadyToStart)
    }

    @Test
    fun `ConfirmUnableToPickup after Dismiss is a no-op and generates zero rescue calls (MEDIUM-02)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        // Request opens confirmation
        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        assertTrue((viewModel.uiState.value as DriverTripUiState.ReadyToStart).showUnableConfirmation)

        // Dismiss closes confirmation
        viewModel.onAction(DriverTripUiAction.DismissUnableToPickupConfirmation)
        assertFalse((viewModel.uiState.value as DriverTripUiState.ReadyToStart).showUnableConfirmation)

        // Subsequent Confirm must be a no-op
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        assertEquals("Zero rescue calls when Confirm is invoked after Dismiss", 0, tripRepo.rescueCalls)
        assertTrue("UI state must remain ReadyToStart", viewModel.uiState.value is DriverTripUiState.ReadyToStart)
    }

    @Test
    fun `completeRide generates zero calls when assignedDriverId or reservationId is mismatched or null (HIGH-02)`() = runTest {
        // Mismatched driver (e.g. Driver B is assigned)
        val tripRepoMismatched = FakeTripRepo(sampleTrip("IN_PROGRESS", 11L, true, driverId = "driver-B", reservationId = "res-B"))
        val vmDriverA = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-A",
            reservationId = "res-A",
            tripRepository = tripRepoMismatched,
            driverRepository = null
        )
        advanceUntilIdle()

        // Driver A directly calls completeRide()
        vmDriverA.completeRide()
        advanceUntilIdle()

        assertEquals("Driver A must generate exactly zero completeTrip calls when Driver B is assigned", 0, tripRepoMismatched.completeCalls)

        // Null driver on IN_PROGRESS snapshot
        val tripRepoNullDriver = FakeTripRepo(sampleTrip("IN_PROGRESS", 11L, true, driverId = null, reservationId = "res-A"))
        val vmNullDriver = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-A",
            reservationId = "res-A",
            tripRepository = tripRepoNullDriver,
            driverRepository = null
        )
        advanceUntilIdle()

        vmNullDriver.completeRide()
        advanceUntilIdle()

        assertEquals("Must generate zero completeTrip calls when assignedDriverId is null", 0, tripRepoNullDriver.completeCalls)
    }

    @Test
    fun `RequestUnableToPickup opens confirmation and Dismiss closes it without mutation (D-W11-02)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        var state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertFalse(state.showUnableConfirmation)

        // Request opens confirmation
        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertTrue(state.showUnableConfirmation)

        // Dismiss closes confirmation without dispatching mutation
        viewModel.onAction(DriverTripUiAction.DismissUnableToPickupConfirmation)
        state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertFalse(state.showUnableConfirmation)
        assertEquals(0, tripRepo.rescueCalls)
    }

    @Test
    fun `ConfirmUnableToPickup executes rescue mutation and transitions to Superseded (D-W11-03, D-W11-04)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        assertEquals(1, tripRepo.rescueCalls)
        val state = viewModel.uiState.value
        assertTrue("Expected Superseded but was $state", state is DriverTripUiState.Superseded)
        val superseded = state as DriverTripUiState.Superseded
        assertEquals("trip-case-a", superseded.trip.tripId)
        assertTrue("Expected the ride-rescue supersede path", superseded.recovering)
        assertTrue(superseded.reason.isNotBlank())
    }

    @Test
    fun `rescue becomes available from the authenticated Driver authority when navigation omits identity (D-W11-01)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "",
            reservationId = "",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        assertTrue(viewModel.canReportUnableToPickup)
        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()
        assertEquals(1, tripRepo.rescueCalls)
        assertTrue(viewModel.uiState.value is DriverTripUiState.Superseded)
    }

    @Test
    fun `rescue uses authenticated authority when navigation supplies a driver but omits the reservation`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        assertTrue(viewModel.canReportUnableToPickup)
        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        assertEquals(1, tripRepo.rescueCalls)
        assertEquals("driver-101", tripRepo.lastRescueDriverId)
        assertEquals("res-101", tripRepo.lastRescueReservationId)
        assertTrue(viewModel.uiState.value is DriverTripUiState.Superseded)
    }

    @Test
    fun `ConfirmUnableToPickup enforces anti-double-tap fencing (D-W11-02)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        // Call twice consecutively before advanceUntilIdle
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        // Only one mutation call dispatched
        assertEquals(1, tripRepo.rescueCalls)
    }

    @Test
    fun `ConfirmUnableToPickup immediately invalidates local pickup verification (D-W11-06)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        // Set test pickup verification
        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-101", "2026-10-25T10:00:00Z"))
        assertTrue(viewModel.canStartTrip)

        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        // In Superseded state, verification is cleared and cannot start trip
        assertFalse(viewModel.canStartTrip)
        assertTrue(viewModel.uiState.value is DriverTripUiState.Superseded)
    }

    @Test
    fun `superseded driver cannot start ride and has mutation controls removed (D-W11-04, D-W11-08)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("RECOVERING", 11L, true, driverId = null, reservationId = null))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        // Automatically maps canonical RECOVERING to Superseded
        assertTrue(viewModel.uiState.value is DriverTripUiState.Superseded)
        assertFalse(viewModel.canStartTrip)
        assertFalse(viewModel.canReportUnableToPickup)

        // Attempting start or complete has zero effect
        viewModel.startRide()
        viewModel.completeRide()
        advanceUntilIdle()

        assertEquals(0, tripRepo.startCalls)
        assertEquals(0, tripRepo.completeCalls)
    }

    @Test
    fun `Rescue unknown outcome maps to UnknownOutcome and ReconcileUnknown refetches canonical state (D-W11-07)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        tripRepo.failNextRescueWithUnknown = true
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        // Must transition to UnknownOutcome, NOT blindly replay mutation
        val state = viewModel.uiState.value
        assertTrue("Expected UnknownOutcome but was $state", state is DriverTripUiState.UnknownOutcome)
        val unknown = state as DriverTripUiState.UnknownOutcome
        assertEquals("REPORT_UNABLE_TO_PICKUP", unknown.pendingAction)

        // Reconcile unknown refetches canonical state
        tripRepo.snapshot = sampleTrip("RECOVERING", 11L, true, driverId = null, reservationId = null)
        val getCallsBefore = tripRepo.getByIdCalls
        viewModel.onAction(DriverTripUiAction.ReconcileUnknown)
        advanceUntilIdle()

        assertTrue(tripRepo.getByIdCalls > getCallsBefore)
        assertEquals(1, tripRepo.rescueCalls) // NO replay of rescue!
        assertTrue(viewModel.uiState.value is DriverTripUiState.Superseded)
    }

    @Test
    fun `Rescue conflict maps to Conflict state (D-W11-08)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        tripRepo.failNextRescueWithConflict = true
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        viewModel.onAction(DriverTripUiAction.RequestUnableToPickup)
        viewModel.onAction(DriverTripUiAction.ConfirmUnableToPickup)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue("Expected Conflict but was $state", state is DriverTripUiState.Conflict)
        val conflict = state as DriverTripUiState.Conflict
        assertTrue(conflict.message.contains("superseded"))
    }

    @Test
    fun `pre-accept reservation is not a conflict and refresh opens the accepted trip`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("DRIVER_RESERVED", 10L, false))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        val pending = viewModel.uiState.value
        assertTrue("Expected AwaitingAcceptance but was $pending", pending is DriverTripUiState.AwaitingAcceptance)
        assertEquals("DRIVER_RESERVED", (pending as DriverTripUiState.AwaitingAcceptance).trip.state)
        assertFalse(viewModel.uiState.value is DriverTripUiState.Conflict)

        // The offer is accepted elsewhere; "Đối soát trạng thái" must perform
        // a real canonical re-read and the screen must leave the pending view.
        tripRepo.snapshot = sampleTrip("DRIVER_ACCEPTED", 11L, true)
        val readsBefore = tripRepo.getByIdCalls
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        assertTrue(tripRepo.getByIdCalls > readsBefore)
        assertTrue(viewModel.uiState.value is DriverTripUiState.Accepted)
    }

    @Test
    fun `unknown canonical state uses Vietnamese conflict copy and reconciliation leaves it`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("FUTURE_TRIP_STATE", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue("Expected Conflict but was $state", state is DriverTripUiState.Conflict)
        val conflict = state as DriverTripUiState.Conflict
        assertTrue(conflict.message.startsWith("Chuyến đang ở trạng thái"))
        assertTrue(conflict.message.contains("Chưa xác định"))
        assertFalse(conflict.message.contains("FUTURE_TRIP_STATE"))
        assertFalse(conflict.message.contains("Trip entered state"))

        tripRepo.snapshot = sampleTrip("READY_TO_START", 11L, true)
        val readsBefore = tripRepo.getByIdCalls
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        assertTrue(tripRepo.getByIdCalls > readsBefore)
        assertTrue(viewModel.uiState.value is DriverTripUiState.ReadyToStart)
    }

    @Test
    fun `terminal cancelled trip is a clear superseded exit not a conflict trap`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("CANCELLED", 11L, false))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue("Expected Superseded but was $state", state is DriverTripUiState.Superseded)
        assertTrue((state as DriverTripUiState.Superseded).reason.contains("bị huỷ"))
    }

    @Test
    fun `AcknowledgeSuperseded stops tracking and invokes completion callback (D-W11-04)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("RECOVERING", 11L, true, driverId = null, reservationId = null))
        val trackingCoordinator = DriverTrackingCoordinator(FakeDriverLocationSource())
        trackingCoordinator.startTracking(this)

        val driverRepo = FakeDriverRepo()
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = driverRepo,
            trackingCoordinator = trackingCoordinator
        )
        advanceUntilIdle()

        var callbackInvoked = false
        viewModel.onAction(DriverTripUiAction.AcknowledgeSuperseded(onComplete = { callbackInvoked = true }))
        advanceUntilIdle()

        assertTrue(callbackInvoked)
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Stopped)
        // Returning from a superseded assignment must not take the Driver
        // offline; they remain eligible for a new ride.
        assertEquals(0, driverRepo.goOfflineCalls)
        assertEquals(DriverStatus.RESERVED, driverRepo.state.status)
    }

    @Test
    fun `verified pickup state is invalidated when the same Driver receives a different reservation (D-W12-07, RHI-029)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-round1", "2026-10-25T10:00:00Z"))
        assertTrue(viewModel.canStartTrip)

        // Same Driver, same Trip, but the canonical assignment now carries a
        // different reservation: the old challenge is bound to the old
        // reservation and must not survive (RHI-029).
        tripRepo.snapshot = sampleTrip("READY_TO_START", 11L, true, reservationId = "res-202")
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(PickupVerificationState.Unverified, state.pickupVerificationState)
        assertFalse(viewModel.canStartTrip)
        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(0, tripRepo.startCalls)
    }

    @Test
    fun `verified pickup state is invalidated when a newer matching round supersedes the challenge (D-W12-06, D-W12-07, RHI-030)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-round1", "2026-10-25T10:00:00Z"))
        assertTrue(viewModel.canStartTrip)

        // Same Driver, same reservation, newer matching round: a replayed or
        // superseded challenge cannot authorize StartTrip (RHI-030).
        tripRepo.snapshot = sampleTrip("READY_TO_START", 11L, true).copy(matchingRound = 2)
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        assertFalse(viewModel.canStartTrip)
        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertEquals(PickupVerificationState.Unverified, state.pickupVerificationState)
        viewModel.startRide()
        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(0, tripRepo.startCalls)
    }

    @Test
    fun `refresh with unchanged assignment context retains verified pickup state (D-W12-06)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-round1", "2026-10-25T10:00:00Z"))
        assertTrue(viewModel.canStartTrip)

        tripRepo.snapshot = sampleTrip("READY_TO_START", 11L, true)
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        val state = viewModel.uiState.value as DriverTripUiState.ReadyToStart
        assertTrue(state.pickupVerificationState.isVerified)
        assertTrue(viewModel.canStartTrip)
    }

    @Test
    fun `verified pickup state is cleared when another Driver takes over the assignment (D-W12-07, RHI-029)`() = runTest {
        val tripRepo = FakeTripRepo(sampleTrip("READY_TO_START", 10L, true))
        val viewModel = DriverTripViewModel(
            tripId = "trip-case-a",
            driverId = "driver-101",
            reservationId = "res-101",
            tripRepository = tripRepo,
            driverRepository = FakeDriverRepo()
        )
        advanceUntilIdle()

        viewModel.setPickupVerificationForTesting(PickupVerificationState.Verified("ch-round1", "2026-10-25T10:00:00Z"))
        assertTrue(viewModel.canStartTrip)

        tripRepo.snapshot = sampleTrip("READY_TO_START", 11L, true, driverId = "driver-999")
        viewModel.onAction(DriverTripUiAction.Refresh)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is DriverTripUiState.Superseded)
        assertFalse(viewModel.canStartTrip)
        viewModel.startRide()
        advanceUntilIdle()
        assertEquals(0, tripRepo.startCalls)
    }
}
