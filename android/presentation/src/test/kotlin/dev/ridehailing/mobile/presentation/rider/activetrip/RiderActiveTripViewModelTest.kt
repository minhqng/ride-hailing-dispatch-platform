package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.chat.ChatUnread
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.chat.TestChatRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ViewModel tests for the active-trip flow (refetch, recovery,
 * stale-response and failure correctness). The repository fake never issues
 * CreateRide: any create call throws, so a duplicate-booking regression fails
 * loudly instead of silently.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderActiveTripViewModelTest {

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
        tripId: String = "trip-active-1",
        state: String = "MATCHING",
        statusVersion: Long = 3L,
        matchingRound: Int = 0,
        assignedDriverId: String? = null,
        reservationId: String? = null
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = statusVersion,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        matchingRound = matchingRound,
        assignedDriverId = assignedDriverId,
        reservationId = reservationId,
        isPaymentAuthorized = false,
        createdAt = "2026-10-11T00:00:00Z",
        lastUpdatedAt = "2026-10-11T00:01:00Z"
    )

    private class FakeTripRepository : TripRepository {
        var byIdHandler: (String) -> Result<TripSnapshot?> = { Result.success(null) }
        var activeResult: Result<TripSnapshot?> = Result.success(null)
        val byIdCalls = mutableListOf<String>()
        var cancelCalls = 0
        var cancelHandler: (String, Long) -> Result<TripSnapshot> = { _, _ -> Result.failure(java.io.IOException("lost response")) }
        override suspend fun cancelTrip(tripId: String, expectedVersion: Long): Result<TripSnapshot> {
            cancelCalls++
            return cancelHandler(tripId, expectedVersion)
        }
        var activeCalls = 0
        var createCalls = 0
        val profileCalls = mutableListOf<String>()
        var profileResult: Result<dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot?> =
            Result.success(null)

        override suspend fun getDriverProfile(
            tripId: String
        ): Result<dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot?> {
            profileCalls.add(tripId)
            return profileResult
        }

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            activeCalls++
            return activeResult
        }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            byIdCalls.add(tripId)
            return byIdHandler(tripId)
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createCalls++
            throw UnsupportedOperationException("Active-trip flow never issues CreateRide")
        }
    }

    @Test
    fun cancelUnknownRefetchesSameTripAndNeverCreates() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        var value = snapshot()
        repo.byIdHandler = { Result.success(value) }
        repo.cancelHandler = { id, version ->
            assertEquals(value.tripId, id)
            assertEquals(value.statusVersion, version)
            value = value.copy(state = "CANCELLED", statusVersion = version + 1)
            Result.failure(java.io.IOException("committed response lost"))
        }
        val vm = RiderActiveTripViewModel(value.tripId, repo)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderActiveTripUiAction.RequestCancel)
        assertTrue(vm.uiState.value is RiderActiveTripUiState.CancelConfirm)
        vm.onAction(RiderActiveTripUiAction.ConfirmCancel)
        vm.onAction(RiderActiveTripUiAction.ConfirmCancel)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Cancelled)
        assertEquals(1, repo.cancelCalls)
        assertEquals(0, repo.createCalls)
        assertEquals(listOf(value.tripId, value.tripId), repo.byIdCalls)
    }

    @Test
    fun dismissCancelDoesNotSendCommand() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.success(snapshot()) }
        val vm = RiderActiveTripViewModel("trip-active-1", repo)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderActiveTripUiAction.RequestCancel)
        vm.onAction(RiderActiveTripUiAction.DismissCancel)
        assertTrue(vm.uiState.value is RiderActiveTripUiState.Matching)
        assertEquals(0, repo.cancelCalls)
    }

    @Test
    fun cancellationConflictShowsAdvancedCanonicalState() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        var value = snapshot()
        repo.byIdHandler = { Result.success(value) }
        repo.cancelHandler = { _, _ ->
            value = snapshot(state = "DRIVER_RESERVED", statusVersion = 4,
                assignedDriverId = "driver", reservationId = "reservation")
            Result.failure(AppErrorException(AppError.Conflict("Ride advanced", retryDirective = RetryDirective.REFRESH_RESOURCE)))
        }
        val vm = RiderActiveTripViewModel(value.tripId, repo)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderActiveTripUiAction.RequestCancel)
        vm.onAction(RiderActiveTripUiAction.ConfirmCancel)
        testDispatcher.scheduler.advanceUntilIdle()
        val conflict = vm.uiState.value as RiderActiveTripUiState.CancelConflict
        assertEquals("driver", conflict.lastKnown.trip.assignedDriverId)
        assertEquals(4L, conflict.lastKnown.trip.statusVersion)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun notificationIsOnlyAScopedRefetchHint() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        var value = snapshot().copy(matchingStage = "S0", matchingStatus = "EXHAUSTED")
        repo.byIdHandler = { Result.success(value) }
        val vm = RiderActiveTripViewModel(value.tripId, repo)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderActiveTripUiAction.ResourceInvalidated("foreign-trip"))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.byIdCalls.size)
        value = value.copy(statusVersion = 4, matchingStage = "S1", matchingStatus = "OPEN")
        vm.onAction(RiderActiveTripUiAction.ResourceInvalidated(value.tripId))
        testDispatcher.scheduler.advanceUntilIdle()
        val matching = vm.uiState.value as RiderActiveTripUiState.Matching
        assertEquals("S1", matching.trip.matchingStage)
        assertEquals(2, repo.byIdCalls.size)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `chat unread badge polls only for chat-eligible trips and clears on demand`() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        repo.byIdHandler = {
            Result.success(
                snapshot(
                    state = "DRIVER_ACCEPTED",
                    statusVersion = 5L,
                    assignedDriverId = "driver-assigned",
                    reservationId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
                )
            )
        }
        val chat = TestChatRepository {
            Result.success(ChatUnread(unreadCount = 3, lastMessageId = "m9"))
        }
        val vm = RiderActiveTripViewModel(
            "trip-active-1",
            repo,
            chatRepository = chat
        )
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderActiveTripUiAction.PollChatUnread)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, chat.unreadCalls)
        assertEquals(3, vm.chatUnreadCount.value)

        vm.onAction(RiderActiveTripUiAction.ClearChatUnread)
        assertEquals(0, vm.chatUnreadCount.value)
    }

    @Test
    fun `matching trip never polls the chat unread endpoint`() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.success(snapshot(state = "MATCHING")) }
        val chat = TestChatRepository()
        val vm = RiderActiveTripViewModel(
            "trip-active-1",
            repo,
            chatRepository = chat
        )
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderActiveTripUiAction.PollChatUnread)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, chat.unreadCalls)
        assertEquals(0, vm.chatUnreadCount.value)
    }

    @Test
    fun `closed chat unread clears the badge`() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        repo.byIdHandler = {
            Result.success(
                snapshot(
                    state = "IN_PROGRESS",
                    statusVersion = 6L,
                    assignedDriverId = "driver-assigned",
                    reservationId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
                )
            )
        }
        var closed = false
        val chat = TestChatRepository {
            if (closed) {
                Result.failure(
                    AppErrorException(
                        error = AppError.Terminal("Chat is closed."),
                        wireCode = "CHAT_CLOSED"
                    )
                )
            } else {
                Result.success(ChatUnread(unreadCount = 2, lastMessageId = "m2"))
            }
        }
        val vm = RiderActiveTripViewModel(
            "trip-active-1",
            repo,
            chatRepository = chat
        )
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderActiveTripUiAction.PollChatUnread)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, vm.chatUnreadCount.value)

        closed = true
        vm.onAction(RiderActiveTripUiAction.PollChatUnread)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, vm.chatUnreadCount.value)
    }

    @Test
    fun `driver profile is read on entry and state change, never on repeated polls`() =
        runTest(testDispatcher) {
            val repo = FakeTripRepository()
            var value = snapshot(
                state = "DRIVER_ACCEPTED",
                statusVersion = 5L,
                assignedDriverId = "driver-assigned",
                reservationId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
            )
            repo.byIdHandler = { Result.success(value) }
            repo.profileResult = Result.success(
                dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot(
                    driverId = "driver-assigned",
                    displayName = "Nguyễn Minh",
                    vehicleModel = "Toyota Vios",
                    vehicleColor = "Trắng",
                    vehiclePlate = "51A-123.45",
                    ratingAverage = 4.8,
                    ratingCount = 12
                )
            )
            val vm = RiderActiveTripViewModel("trip-active-1", repo)
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(listOf("trip-active-1"), repo.profileCalls)
            val loaded = vm.driverProfile.value as DriverProfileUiState.Loaded
            assertEquals("Nguyễn Minh", loaded.profile.displayName)

            // Same canonical state polled repeatedly: no extra profile read.
            vm.onAction(RiderActiveTripUiAction.Poll)
            testDispatcher.scheduler.advanceUntilIdle()
            vm.onAction(RiderActiveTripUiAction.Poll)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(1, repo.profileCalls.size)

            // A real state change triggers exactly one new read.
            value = value.copy(state = "DRIVER_ARRIVED", statusVersion = 6L)
            vm.onAction(RiderActiveTripUiAction.Poll)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(2, repo.profileCalls.size)
        }

    @Test
    fun `404 profile hides the card without inventing identity`() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        repo.byIdHandler = {
            Result.success(
                snapshot(
                    state = "DRIVER_ACCEPTED",
                    statusVersion = 5L,
                    assignedDriverId = "driver-assigned",
                    reservationId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
                )
            )
        }
        repo.profileResult = Result.success(null)
        val vm = RiderActiveTripViewModel("trip-active-1", repo)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(DriverProfileUiState.Unavailable, vm.driverProfile.value)
        assertTrue(!vm.driverProfile.value.isVisible)
    }

    @Test
    fun `profile is not requested for matching or terminal states`() = runTest(testDispatcher) {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.success(snapshot(state = "MATCHING")) }
        val vm = RiderActiveTripViewModel("trip-active-1", repo)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(repo.profileCalls.isEmpty())
        assertEquals(DriverProfileUiState.Unknown, vm.driverProfile.value)
    }

    private class FakeRecoveryPreferencesRepository(
        initialTripId: String? = null
    ) : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow(initialTripId)
        var cleared = false
        val setCalls = mutableListOf<String?>()

        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) {
            setCalls.add(tripId)
            tripIdFlow.value = tripId
        }

        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}

        override suspend fun clearActiveTripId() {
            cleared = true
            tripIdFlow.value = null
        }

        override suspend fun clearAll() {
            cleared = true
            tripIdFlow.value = null
        }
    }

    private fun authFailure() = AppErrorException(
        AppError.Auth(
            message = "Authentication required.",
            retryDirective = RetryDirective.REAUTH_OR_USER_ACTION
        )
    )

    private fun networkFailure() = AppErrorException(
        AppError.NetworkUnavailable(message = "Network connection is unavailable.")
    )

    @Test
    fun `marker trip is refetched by stable id and mapped`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.success(snapshot()) }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-active-1")
        val viewModel = RiderActiveTripViewModel("trip-active-1", repo, recovery)

        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("trip-active-1"), repo.byIdCalls)
        val state = viewModel.uiState.value
        assertTrue(state is RiderActiveTripUiState.Matching)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `no marker falls back to active lookup`() = runTest {
        val repo = FakeTripRepository()
        repo.activeResult = Result.success(snapshot(tripId = "trip-active-9"))
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = null)
        val viewModel = RiderActiveTripViewModel("", repo, recovery)

        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(1, repo.activeCalls)
        val state = viewModel.uiState.value
        assertTrue(state is RiderActiveTripUiState.Matching)
        assertEquals("trip-active-9", (state as RiderActiveTripUiState.Matching).trip.tripId)
    }

    @Test
    fun `stale marker reconciles to server-confirmed active trip`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.success(null) }
        repo.activeResult = Result.success(snapshot(tripId = "trip-active-new"))
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-stale")
        val viewModel = RiderActiveTripViewModel("trip-stale", repo, recovery)

        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is RiderActiveTripUiState.Matching)
        assertEquals("trip-active-new", (state as RiderActiveTripUiState.Matching).trip.tripId)
        assertEquals(listOf("trip-active-new"), recovery.setCalls)
    }

    @Test
    fun `no trip anywhere reports not found and clears stale marker`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.success(null) }
        repo.activeResult = Result.success(null)
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-gone")
        val viewModel = RiderActiveTripViewModel("trip-gone", repo, recovery)

        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.TripNotFound)
        assertTrue(recovery.cleared)
    }

    @Test
    fun `network failure during refresh preserves last known assignment`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = {
            Result.success(
                snapshot(
                    state = "DRIVER_RESERVED",
                    statusVersion = 5L,
                    matchingRound = 1,
                    assignedDriverId = "driver-assigned",
                    reservationId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
                )
            )
        }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-active-1")
        val viewModel = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Assigned)

        repo.byIdHandler = { Result.failure(networkFailure()) }
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is RiderActiveTripUiState.NetworkUnavailable)
        val lastKnown = (state as RiderActiveTripUiState.NetworkUnavailable).lastKnown
        assertTrue(lastKnown is RiderActiveTripUiState.Assigned)
        assertEquals("driver-assigned", (lastKnown as RiderActiveTripUiState.Assigned).trip.assignedDriverId)
        // Timeout-class failures never clear the recovery marker.
        assertTrue(!recovery.cleared)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `delayed older response never overwrites newer confirmed snapshot`() = runTest {
        val repo = FakeTripRepository()
        var version = 7L
        repo.byIdHandler = {
            Result.success(
                snapshot(
                    state = "DRIVER_ACCEPTED",
                    statusVersion = version,
                    assignedDriverId = "driver-assigned",
                    reservationId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
                )
            )
        }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-active-1")
        val viewModel = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(7L, (viewModel.uiState.value as RiderActiveTripUiState.Accepted).trip.statusVersion)

        version = 5L
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is RiderActiveTripUiState.Accepted)
        assertEquals(
            7L,
            (state as RiderActiveTripUiState.Accepted).trip.statusVersion
        )
    }

    @Test
    fun `auth failure surfaces unauthorized without trip data`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.failure(authFailure()) }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-active-1")
        val viewModel = RiderActiveTripViewModel("trip-active-1", repo, recovery)

        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Unauthorized)
        assertTrue(!recovery.cleared)
    }

    @Test
    fun `terminal snapshot readback renders terminal and clears marker`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.success(snapshot(state = "CANCELLED", statusVersion = 9L)) }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-active-1")
        val viewModel = RiderActiveTripViewModel("trip-active-1", repo, recovery)

        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Cancelled)
        assertTrue(recovery.cleared)
    }

    @Test
    fun `process recovery reuses marker trip id on fresh viewmodel`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = { id ->
            Result.success(snapshot(tripId = id, state = "READY_TO_START", statusVersion = 11L,
                assignedDriverId = "driver-assigned",
                reservationId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"))
        }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-recovered-7")

        val first = RiderActiveTripViewModel("ignored-route-arg", repo, recovery)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(first.uiState.value is RiderActiveTripUiState.ReadyToStart)

        // Simulated process restart: a new ViewModel reuses the same marker.
        val second = RiderActiveTripViewModel("ignored-route-arg", repo, recovery)
        testDispatcher.scheduler.advanceUntilIdle()
        val state = second.uiState.value
        assertTrue(state is RiderActiveTripUiState.ReadyToStart)
        assertEquals("trip-recovered-7", (state as RiderActiveTripUiState.ReadyToStart).trip.tripId)
        assertEquals(listOf("trip-recovered-7", "trip-recovered-7"), repo.byIdCalls)
    }

    @Test
    fun `factory creates viewmodel bound to trip id`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = { id -> Result.success(snapshot(tripId = id)) }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-factory-3")
        val factory = RiderActiveTripViewModel.Factory("trip-factory-3", repo, recovery)

        val viewModel = factory.create(RiderActiveTripViewModel::class.java)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is RiderActiveTripUiState.Matching)
        assertEquals("trip-factory-3", (state as RiderActiveTripUiState.Matching).trip.tripId)
    }

    @Test
    fun `refresh action re-reads canonical state`() = runTest {
        val repo = FakeTripRepository()
        repo.byIdHandler = { Result.success(snapshot()) }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-active-1")
        val viewModel = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.byIdCalls.size)

        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, repo.byIdCalls.size)
        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Matching)
    }

    @Test
    fun `older overlapping failure never overlays newer success`() = runTest {
        // L-01 repair test: the initial load gates on a slow backend while an
        // overlapping refresh succeeds; when the older load finally fails, its
        // stale failure must not replace the newer authoritative success.
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val repo = object : TripRepository {
            override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

            override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
                return if (calls.incrementAndGet() == 1) {
                    gate.await()
                    Result.failure(networkFailure())
                } else {
                    Result.success(snapshot())
                }
            }

            override suspend fun createRide(
                pickup: GeoPoint,
                dropoff: GeoPoint,
                idempotencyKey: String
            ): Result<TripSnapshot> {
                throw UnsupportedOperationException("Active-trip flow never issues CreateRide")
            }
        }
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-active-1")
        val viewModel = RiderActiveTripViewModel("trip-active-1", repo, recovery)
        viewModel.onAction(RiderActiveTripUiAction.Refresh)
        testScheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value is RiderActiveTripUiState.Matching)

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(
            "A stale overlapping failure must not overlay the newer success.",
            viewModel.uiState.value is RiderActiveTripUiState.Matching
        )
    }
}
