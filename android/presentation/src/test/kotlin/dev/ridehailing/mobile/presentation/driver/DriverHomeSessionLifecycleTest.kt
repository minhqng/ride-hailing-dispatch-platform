package dev.ridehailing.mobile.presentation.driver

import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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


@OptIn(ExperimentalCoroutinesApi::class)
class DriverHomeSessionLifecycleTest {

    private val testDispatcher = StandardTestDispatcher()

    private class ScriptedDriverRepository : DriverRepository {
        var stateResult: Result<DriverState> = Result.failure(IllegalStateException("No state scripted"))
        var recoveryGate: CompletableDeferred<Unit>? = null
        /** Scripted outcomes consumed LIFO→first-first by subsequent recover attempts. */
        private val recoveryResults = ArrayDeque<Result<DriverState>>()
        val callLog = mutableListOf<String>()

        fun scriptRecovery(results: List<Result<DriverState>>) {
            recoveryResults.addAll(results)
        }

        /** Unconsumed scripted outcomes left after the flow settles. */
        fun scriptedRecoveryLeft(): Int = recoveryResults.size

        override suspend fun getDriverState(): Result<DriverState> {
            callLog.add("getDriverState")
            return stateResult
        }

        override suspend fun goOnline(): Result<DriverState> {
            callLog.add("goOnline")
            return stateResult
        }

        override suspend fun goOffline(): Result<DriverState> {
            callLog.add("goOffline")
            return stateResult
        }

        override suspend fun recoverSession(): Result<DriverState> {
            callLog.add("recoverSession")
            recoveryGate?.await()
            return if (recoveryResults.isNotEmpty()) {
                recoveryResults.removeFirst()
            } else {
                Result.failure(IllegalStateException("No recovery scripted"))
            }
        }

        fun recoverCalls(): Int = callLog.count { it == "recoverSession" }
    }

    private class FakeDriverLocationUploader : DriverLocationUploader {
        val enqueuedSamples = mutableListOf<LocationSample>()
        var clearSamplesCalls = 0
            private set
        private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()

        override fun enqueueSample(sample: LocationSample): Boolean {
            enqueuedSamples.add(sample)
            return true
        }

        override fun clearSamples() {
            clearSamplesCalls++
            enqueuedSamples.clear()
        }
    }

    /** Real coordinator needs a live (non-completing) source so Running is stable. */
    private class LiveLocationSource : DriverLocationSource {
        val samples = MutableSharedFlow<LocationSample>(extraBufferCapacity = 16)
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = samples
    }

    private class FakeSessionGrants : DriverSessionGrants {
        var persistedEpoch: Long? = null
        var authorizationGate: CompletableDeferred<Unit>? = null
        var epochGate: CompletableDeferred<Unit>? = null
        val retired = mutableSetOf<Long>()
        override suspend fun persistedSessionEpoch(): Long? {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { epochGate?.await() }
            return persistedEpoch
        }
        override suspend fun isCurrentGrantAuthorized(state: DriverState): Boolean {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { authorizationGate?.await() }
            return super.isCurrentGrantAuthorized(state)
        }
        override suspend fun retiredSessionEpochs(): Set<Long> = retired.toSet()
    }

    private class FakeAuthRepository(
        private val events: MutableList<String>,
        private val logoutGate: CompletableDeferred<Unit>?
    ) : AuthRepository {
        override suspend fun getSessionState(): SessionState =
            SessionState.Authenticated(UserRole.DRIVER)

        override suspend fun login(accountIdentifier: String): Result<UserRole> =
            Result.success(UserRole.DRIVER)

        override suspend fun logout() {
            events.add("logout")
            logoutGate?.await()
        }
    }

    private lateinit var repository: ScriptedDriverRepository
    private lateinit var uploader: FakeDriverLocationUploader
    private lateinit var grants: FakeSessionGrants
    private lateinit var locationSource: LiveLocationSource
    private val events = mutableListOf<String>()
    private var logoutGate: CompletableDeferred<Unit>? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = ScriptedDriverRepository()
        uploader = FakeDriverLocationUploader()
        grants = FakeSessionGrants()
        locationSource = LiveLocationSource()
        events.clear()
        logoutGate = null
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        recoveryAttempts: Int = 2,
        withAuth: Boolean = true,
        source: DriverLocationSource = locationSource
    ): DriverHomeViewModel {
        return DriverHomeViewModel(
            driverRepository = repository,
            driverLocationUploader = uploader,
            trackingCoordinator = DriverTrackingCoordinator(source),
            permissionCoordinator = PermissionCoordinator(),
            sessionGrants = grants,
            authRepository = if (withAuth) FakeAuthRepository(events, logoutGate) else null,
            recoveryAttempts = recoveryAttempts
        )
    }

    private fun grantPermissionsAndEnableGps(viewModel: DriverHomeViewModel) {
        viewModel.onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()
    }

    private fun content(viewModel: DriverHomeViewModel): DriverHomeUiState.Content =
        viewModel.uiState.value as DriverHomeUiState.Content

    private fun availableState(sessionEpoch: Long, version: Int = 1) = DriverState(
        driverId = "driver-1",
        status = DriverStatus.AVAILABLE,
        version = version,
        sessionEpoch = sessionEpoch
    )


    private fun arrangeResumedTracking(viewModel: DriverHomeViewModel, sessionEpoch: Long = 5) {
        grants.persistedEpoch = sessionEpoch
        repository.stateResult = Result.success(availableState(sessionEpoch = sessionEpoch))
        grantPermissionsAndEnableGps(viewModel)
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `server-observed rotation requires explicit recovery before capture`() = runTest {
        grants.persistedEpoch = 3L
        repository.stateResult = Result.success(availableState(sessionEpoch = 5, version = 4))
        repository.scriptRecovery(listOf(Result.success(availableState(sessionEpoch = 5, version = 5))))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, repository.recoverCalls())
        assertTrue(content(viewModel).trackingState is TrackingState.RecoveryRequired)
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "Explicit recovery dispatches one bounded operation",
            1,
            repository.recoverCalls()
        )
        val refreshed = content(viewModel)
        assertEquals(availableState(sessionEpoch = 5, version = 5), refreshed.driverState)
        assertTrue(
            "A confirmed recovery must clear the visible interruption and resume capture",
            refreshed.trackingState is TrackingState.Running
        )
    }

    @Test
    fun `no persisted grant means epoch mismatch is never claimed as rotation`() = runTest {
        grants.persistedEpoch = null
        repository.stateResult = Result.success(availableState(sessionEpoch = 5))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, repository.recoverCalls())
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
    }

    @Test
    fun `legacy zero epoch never claims a server rotation`() = runTest {
        grants.persistedEpoch = 3L
        repository.stateResult = Result.success(availableState(sessionEpoch = 0))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, repository.recoverCalls())
        val content = content(viewModel)
        assertTrue(content.trackingState !is TrackingState.RecoveryRequired)
        assertTrue(
            "Continuity requires positive authoritative epoch evidence",
            content.trackingState is TrackingState.Stopped
        )
    }

    @Test
    fun `rotation while running tears down capture until the gated recovery resolves`() = runTest {
        val viewModel = createViewModel()
        arrangeResumedTracking(viewModel)
        assertTrue(
            "Setup: matching epoch + AVAILABLE + prerequisites must resume via continuity",
            content(viewModel).trackingState is TrackingState.Running
        )

        // Server rotates while capture is live; recovery is gated mid-flight so
        // the state observed here is pre-resolution.
        repository.stateResult = Result.success(availableState(sessionEpoch = 7, version = 2))
        repository.scriptRecovery(listOf(Result.success(availableState(sessionEpoch = 7, version = 3))))
        repository.recoveryGate = CompletableDeferred()
        viewModel.onAction(DriverHomeUiAction.Refresh)
        // Drains everything runnable; the gated recovery coroutine stays parked.
        testDispatcher.scheduler.advanceUntilIdle()

        val interrupted = content(viewModel)
        assertTrue(
            "Capture must be torn down (no longer running) while recovery is unresolved",
            interrupted.trackingState !is TrackingState.Running &&
                interrupted.trackingState !is TrackingState.Starting
        )

        assertEquals(0, repository.recoverCalls())
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.runCurrent()

        repository.recoveryGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            "Explicit recovery dispatches exactly once",
            1,
            repository.recoverCalls()
        )
        val resolved = content(viewModel)
        assertTrue(
            "A confirmed recovery must clear the interruption and restore capture",
            resolved.trackingState is TrackingState.Running
        )
        assertEquals(
            "Recovered authoritative state must reflect the rotated server grant",
            availableState(sessionEpoch = 7, version = 3),
            resolved.driverState
        )
    }

    @Test
    fun `converging recovery failures are retried only within the attempt budget`() = runTest {
        val convergingFailure = AppErrorException(
            AppError.UnknownOutcome(
                message = "Driver session recovery outcome is unconfirmed. Retry recovery to check the same operation.",
                resourceId = "r-1"
            )
        )
        repository.scriptRecovery(listOf(
            Result.failure(convergingFailure),
            Result.failure(convergingFailure),
            Result.success(availableState(sessionEpoch = 4)) // stays unconsumed — proves the budget
        ))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "Default budget is 2 attempts; the third outcome remaining proves exhaustion",
            2,
            repository.recoverCalls()
        )
        assertEquals(
            "The scripted success was never allocated an attempt",
            1,
            repository.scriptedRecoveryLeft()
        )
        val exhausted = content(viewModel)
        assertTrue(
            "Exhausted budget must leave the visible interrupt boundary for the user",
            exhausted.trackingState is TrackingState.RecoveryRequired
        )
        assertTrue(exhausted.errorMessage != null)
    }

    @Test
    fun `typed converging failure then success adopts the grant and resumes capture`() = runTest {
        repository.scriptRecovery(listOf(
            Result.failure(
                AppErrorException(
                    AppError.UnknownOutcome(message = "Reconcile the same operation.", resourceId = "r-1")
                )
            ),
            Result.success(availableState(sessionEpoch = 4))
        ))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, repository.recoverCalls())
        val recovered = content(viewModel)
        assertNull("Converged recovery leaves no error residue", recovered.errorMessage)
        assertTrue(recovered.trackingState is TrackingState.Running)
        assertEquals(availableState(sessionEpoch = 4), recovered.driverState)
    }

    @Test
    fun `DO_NOT_RETRY verdict refuses to spend the recovery budget`() = runTest {
        repository.scriptRecovery(listOf(
            Result.failure(
                AppErrorException(
                    AppError.Validation(message = "Recovery cannot proceed from this state.")
                )
            ),
            Result.success(availableState(sessionEpoch = 4)) // must remain unconsumed
        ))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, repository.recoverCalls())
        assertEquals("No attempt may follow a DO_NOT_RETRY verdict", 1, repository.scriptedRecoveryLeft())
        val surfaced = content(viewModel)
        assertTrue(surfaced.trackingState is TrackingState.RecoveryRequired)
        assertTrue(surfaced.errorMessage != null)
    }

    @Test
    fun `persisted grant plus AVAILABLE state resumes capture without recovery`() = runTest {
        val viewModel = createViewModel()
        arrangeResumedTracking(viewModel)
        assertEquals(
            "Continuity resume must not dispatch any recovery and must not re-rotate",
            0,
            repository.recoverCalls()
        )
        assertTrue(content(viewModel).trackingState is TrackingState.Running)
    }

    @Test fun `failed recovery restores tracking only after current authority confirms valid grant`() = runTest {
        val viewModel = createViewModel()
        arrangeResumedTracking(viewModel)
        repository.scriptRecovery(listOf(Result.failure(java.io.IOException("temporarily unavailable"))))
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repository.recoverCalls())
        assertTrue(content(viewModel).trackingState is TrackingState.Running)
        assertTrue(content(viewModel).errorMessage != null)
    }

    @Test fun `failed recovery with unreachable authority stays visibly suspended`() = runTest {
        val viewModel = createViewModel()
        arrangeResumedTracking(viewModel)
        repository.stateResult = Result.failure(java.io.IOException("offline"))
        repository.scriptRecovery(listOf(Result.failure(java.io.IOException("offline"))))
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.RecoveryRequired)
    }

    @Test fun `nonavailable statuses and missing permission never resume capture`() = runTest {
        grants.persistedEpoch = 5
        val viewModel = createViewModel()
        repository.stateResult = Result.success(availableState(5))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        grantPermissionsAndEnableGps(viewModel)
        for (status in listOf(DriverStatus.OFFLINE, DriverStatus.RESERVED, DriverStatus.ON_TRIP)) {
            repository.stateResult = Result.success(availableState(5).copy(status = status))
            viewModel.onAction(DriverHomeUiAction.Refresh)
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        }
        assertEquals(0, repository.recoverCalls())
    }

    @Test
    fun `no persisted grant blocks continuity resume`() = runTest {
        grants.persistedEpoch = null
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, repository.recoverCalls())
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
    }

    @Test fun `logout during suspended grant validation cannot restart capture`() = runTest {
        grants.persistedEpoch = 5
        grants.authorizationGate = CompletableDeferred()
        repository.stateResult = Result.success(availableState(5))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.runCurrent()
        grants.authorizationGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.sessionEnded.value)
        assertNull(content(viewModel).driverState)
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
    }

    @Test fun `late old account rotation read cannot stop new account collector`() = runTest {
        grants.persistedEpoch = 3
        grants.epochGate = CompletableDeferred()
        repository.stateResult = Result.success(availableState(5))
        val coordinator = DriverTrackingCoordinator(locationSource)
        val viewModel = DriverHomeViewModel(repository, uploader, coordinator,
            sessionGrants = grants, authRepository = FakeAuthRepository(events, null))
        testDispatcher.scheduler.runCurrent()
        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.runCurrent()
        coordinator.startTracking(backgroundScope, "new-account")
        testDispatcher.scheduler.runCurrent()
        grants.epochGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        val running = coordinator.trackingState.value as TrackingState.Running
        assertEquals("new-account", running.sessionId)
    }

    @Test
    fun `endSession stops capture clears samples and signals navigation after auth logout`() = runTest {
        logoutGate = CompletableDeferred()
        val viewModel = createViewModel()
        arrangeResumedTracking(viewModel)
        assertTrue(content(viewModel).trackingState is TrackingState.Running)
        events.clear()

        viewModel.onAction(DriverHomeUiAction.EndSession)

        // Logout is invoked immediately (local cleanup happens synchronously
        // first), but the navigation signal waits for the auth logout to finish:
        testDispatcher.scheduler.runCurrent()
        assertFalse(
            "Capture must be stopped by the logout action itself",
            content(viewModel).trackingState is TrackingState.Running
        )
        assertEquals(
            "Buffered samples of the dead session must be invalidated exactly once",
            1,
            uploader.clearSamplesCalls
        )
        assertTrue("Samples must not survive the logout", uploader.enqueuedSamples.isEmpty())
        assertTrue(
            "Logout must have been invoked after local cleanup",
            events.contains("logout")
        )
        assertFalse(
            "sessionEnded may not fire while the auth logout is still in flight",
            viewModel.sessionEnded.value
        )

        logoutGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue("Navigation signal must fire after auth logout completes", viewModel.sessionEnded.value)
        assertNull("Authoritative driver state must drop with the dead session", content(viewModel).driverState)
    }

    @Test
    fun `endSession without bound auth repository is a complete no-op`() = runTest {
        val viewModel = createViewModel(withAuth = false)
        arrangeResumedTracking(viewModel)
        assertTrue(content(viewModel).trackingState is TrackingState.Running)

        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, uploader.clearSamplesCalls)
        assertTrue("No auth seam bound means no lifecycle change", content(viewModel).trackingState is TrackingState.Running)
        assertFalse(viewModel.sessionEnded.value)
    }

    @Test
    fun `logout during recovery fences its late completion`() = runTest {
        logoutGate = CompletableDeferred()
        val viewModel = createViewModel()
        arrangeResumedTracking(viewModel)
        assertTrue(content(viewModel).trackingState is TrackingState.Running)

        // Hold an authority mutation in flight (a recovery gate marks the shared
        // mutation lock synchronously) and only then attempt EndSession.
        repository.recoveryGate = CompletableDeferred()
        repository.scriptRecovery(listOf(Result.success(availableState(sessionEpoch = 5, version = 3))))
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.runCurrent()
        assertTrue("Setup: authority mutation must be in flight", content(viewModel).isMutatingState)

        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, uploader.clearSamplesCalls)
        assertFalse(viewModel.sessionEnded.value)
        assertTrue(events.contains("logout"))
        repository.recoveryGate!!.complete(Unit)
        logoutGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.sessionEnded.value)
        assertNull(content(viewModel).driverState)
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
    }
}
