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
import kotlinx.coroutines.CancellationException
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

    private class ScriptedDriverRepository(private val grants: FakeSessionGrants) : DriverRepository {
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

        val recoveryForces = mutableListOf<Boolean>()

        /** Automatic paths use the 0-arg form and must stay non-forcing. */
        override suspend fun recoverSession(): Result<DriverState> = recoverSession(force = false)

        override suspend fun recoverSession(force: Boolean): Result<DriverState> {
            callLog.add("recoverSession")
            recoveryForces.add(force)
            recoveryGate?.await()
            val outcome = if (recoveryResults.isNotEmpty()) {
                recoveryResults.removeFirst()
            } else {
                Result.failure(IllegalStateException("No recovery scripted"))
            }
            // Real recovery binds the authenticated Driver and adopts the
            // server grant before reporting success. Model that durable
            // boundary so post-recovery continuity checks are not bypassed.
            outcome.getOrNull()?.let { state ->
                grants.boundOwner = state.driverId
                grants.persistedEpoch = state.sessionEpoch
            }
            return outcome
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
        var boundOwner: String = "driver-1"
        var authorizationChecks = 0
        var authorizationGate: CompletableDeferred<Unit>? = null
        var epochGate: CompletableDeferred<Unit>? = null
        val retired = mutableSetOf<Long>()
        override suspend fun persistedSessionEpoch(): Long? {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { epochGate?.await() }
            return persistedEpoch
        }
        override suspend fun isCurrentGrantAuthorized(state: DriverState): Boolean {
            authorizationChecks++
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { authorizationGate?.await() }
            return state.driverId == boundOwner && super.isCurrentGrantAuthorized(state)
        }
        override suspend fun retiredSessionEpochs(): Set<Long> = retired.toSet()
    }

    private class FakeAuthRepository(
        private val events: MutableList<String>,
        private val logoutGate: CompletableDeferred<Unit>?,
        private val failure: () -> Throwable? = { null }
    ) : AuthRepository {
        override suspend fun getSessionState(): SessionState =
            SessionState.Authenticated(UserRole.DRIVER)

        override suspend fun login(accountIdentifier: String): Result<UserRole> =
            Result.success(UserRole.DRIVER)

        override suspend fun logout() {
            events.add("logout")
            logoutGate?.await()
            failure()?.let { throw it }
        }
    }

    private lateinit var repository: ScriptedDriverRepository
    private lateinit var uploader: FakeDriverLocationUploader
    private lateinit var grants: FakeSessionGrants
    private lateinit var locationSource: LiveLocationSource
    private val events = mutableListOf<String>()
    private var logoutGate: CompletableDeferred<Unit>? = null
    private var logoutFailure: Throwable? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        grants = FakeSessionGrants()
        repository = ScriptedDriverRepository(grants)
        uploader = FakeDriverLocationUploader()
        locationSource = LiveLocationSource()
        events.clear()
        logoutGate = null
        logoutFailure = null
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        recoveryAttempts: Int = 2,
        withAuth: Boolean = true,
        source: DriverLocationSource = locationSource,
        coordinator: DriverTrackingCoordinator = DriverTrackingCoordinator(source)
    ): DriverHomeViewModel {
        return DriverHomeViewModel(
            driverRepository = repository,
            driverLocationUploader = uploader,
            trackingCoordinator = coordinator,
            permissionCoordinator = PermissionCoordinator(),
            sessionGrants = grants,
            authRepository = if (withAuth) FakeAuthRepository(events, logoutGate) { logoutFailure } else null,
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

    private fun activeState(status: DriverStatus, sessionEpoch: Long, version: Int = 1) = DriverState(
        driverId = "driver-1",
        status = status,
        version = version,
        currentTripId = "trip-1",
        currentReservationId = "reservation-1",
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
    fun `fresh client binds exactly one grant instead of claiming rotation`() = runTest {
        grants.persistedEpoch = null
        repository.stateResult = Result.success(availableState(sessionEpoch = 5))
        repository.scriptRecovery(listOf(Result.success(availableState(sessionEpoch = 6))))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, repository.recoverCalls())
        assertEquals(6L, grants.persistedEpoch)
        assertTrue(
            "The bootstrapped grant must unlock continuity capture",
            content(viewModel).trackingState is TrackingState.Running
        )
    }

    @Test
    fun `automatic bootstrap recovery never forces a takeover`() = runTest {
        grants.persistedEpoch = null
        repository.stateResult = Result.success(availableState(sessionEpoch = 5))
        repository.scriptRecovery(listOf(Result.success(availableState(sessionEpoch = 6))))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "startup recovery must keep the idempotent short-circuit",
            listOf(false),
            repository.recoveryForces
        )
        assertEquals(6L, grants.persistedEpoch)
    }

    @Test
    fun `explicit recover action forces the takeover even when the grant already matches`() = runTest {
        // The persisted epoch already equals the server's. That is exactly the state the
        // automatic short-circuit returns from - and exactly the state in which a sequence
        // fence written by a previous build still has to be re-based by a real recovery.
        grants.persistedEpoch = 5L
        repository.stateResult = Result.success(availableState(sessionEpoch = 5, version = 4))
        repository.scriptRecovery(listOf(Result.success(availableState(sessionEpoch = 6, version = 5))))
        val viewModel = createViewModel()
        grantPermissionsAndEnableGps(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "continuity must not rotate a matching grant on its own",
            0,
            repository.recoverCalls()
        )

        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "the explicit action must force the server takeover",
            listOf(true),
            repository.recoveryForces
        )
        assertEquals(6L, grants.persistedEpoch)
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

    @Test fun `OFFLINE and missing permission never resume capture`() = runTest {
        grants.persistedEpoch = 5
        val viewModel = createViewModel()
        repository.stateResult = Result.success(availableState(5))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        grantPermissionsAndEnableGps(viewModel)
        repository.stateResult = Result.success(
            availableState(5).copy(status = DriverStatus.OFFLINE)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "OFFLINE must never auto-resume tracking even with a valid grant",
            content(viewModel).trackingState is TrackingState.Stopped
        )
        assertEquals(0, locationSource.samples.subscriptionCount.value)
        assertEquals(0, repository.recoverCalls())
    }

    @Test fun `RESERVED with a valid grant resumes exactly one collector`() =
        activeContinuity(DriverStatus.RESERVED)

    @Test fun `ON_TRIP with a valid grant resumes exactly one collector`() =
        activeContinuity(DriverStatus.ON_TRIP)

    private fun activeContinuity(status: DriverStatus) = runTest {
        grants.persistedEpoch = 5
        repository.stateResult = Result.success(activeState(status, sessionEpoch = 5))
        val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
        val viewModel = createViewModel(coordinator = coordinator)
        grantPermissionsAndEnableGps(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()

        val running = content(viewModel).trackingState as TrackingState.Running
        assertEquals(1, locationSource.samples.subscriptionCount.value)

        // A resume storm (foreground + repeated readiness callbacks) must reuse
        // the same local session instead of minting another collector.
        viewModel.onForegroundResumed()
        viewModel.onAction(DriverHomeUiAction.SyncPermissionState(true, true, false))
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, locationSource.samples.subscriptionCount.value)
        assertEquals(
            running.sessionId,
            (content(viewModel).trackingState as TrackingState.Running).sessionId
        )
        coordinator.stopTracking()
    }

    @Test fun `RESERVED resumes only after permission restoration`() = runTest {
        grants.persistedEpoch = 5
        repository.stateResult = Result.success(activeState(DriverStatus.RESERVED, sessionEpoch = 5))
        val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
        val viewModel = createViewModel(coordinator = coordinator)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "Location services alone cannot resume without permission",
            content(viewModel).trackingState is TrackingState.Stopped
        )
        assertEquals(0, locationSource.samples.subscriptionCount.value)

        viewModel.onAction(DriverHomeUiAction.UpdatePermissionResult(true, true, false))
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "An authorized RESERVED Driver must resume capture once permission returns",
            content(viewModel).trackingState is TrackingState.Running
        )
        assertEquals(1, locationSource.samples.subscriptionCount.value)
        coordinator.stopTracking()
    }

    @Test fun `ON_TRIP resumes after location services restoration`() = runTest {
        grants.persistedEpoch = 5
        repository.stateResult = Result.success(activeState(DriverStatus.ON_TRIP, sessionEpoch = 5))
        val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
        val viewModel = createViewModel(coordinator = coordinator)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.UpdatePermissionResult(true, true, false))
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "Permission alone cannot resume while location services stay disabled",
            content(viewModel).trackingState is TrackingState.Stopped
        )

        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "An authorized ON_TRIP Driver must resume capture once services return",
            content(viewModel).trackingState is TrackingState.Running
        )
        assertEquals(1, locationSource.samples.subscriptionCount.value)
        coordinator.stopTracking()
    }

    @Test fun `recovery success resumes an active RESERVED assignment`() = runTest {
        repository.scriptRecovery(listOf(Result.success(activeState(DriverStatus.RESERVED, sessionEpoch = 7))))
        val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
        val viewModel = createViewModel(coordinator = coordinator)
        grantPermissionsAndEnableGps(viewModel)
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, repository.recoverCalls())
        assertEquals(activeState(DriverStatus.RESERVED, sessionEpoch = 7), content(viewModel).driverState)
        assertTrue(
            "Confirmed recovery of an active assignment must resume capture",
            content(viewModel).trackingState is TrackingState.Running
        )
        assertEquals(1, locationSource.samples.subscriptionCount.value)
        coordinator.stopTracking()
    }

    @Test fun `active assignments never resume without a current authorized grant`() = runTest {
        for (boundary in listOf("no-grant", "retired", "foreign")) {
            grants = FakeSessionGrants().apply {
                persistedEpoch = if (boundary == "no-grant") null else 5
                if (boundary == "retired") retired.add(5)
                if (boundary == "foreign") boundOwner = "another-driver"
            }
            repository = ScriptedDriverRepository(grants).apply {
                stateResult = Result.success(activeState(DriverStatus.ON_TRIP, sessionEpoch = 5))
            }
            val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
            val viewModel = createViewModel(coordinator = coordinator)
            grantPermissionsAndEnableGps(viewModel)
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(
                "$boundary must never resume an active assignment",
                content(viewModel).trackingState is TrackingState.Stopped
            )
            assertEquals(0, locationSource.samples.subscriptionCount.value)
            assertEquals(0, repository.recoverCalls())
        }
    }

    @Test fun `changed session epoch interrupts an active assignment until recovery`() = runTest {
        grants.persistedEpoch = 5
        repository.stateResult = Result.success(activeState(DriverStatus.RESERVED, sessionEpoch = 6))
        val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
        val viewModel = createViewModel(coordinator = coordinator)
        grantPermissionsAndEnableGps(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(
            "A rotated epoch must require explicit recovery, not resume the old session",
            content(viewModel).trackingState is TrackingState.RecoveryRequired
        )
        assertEquals(0, locationSource.samples.subscriptionCount.value)
        assertEquals(0, repository.recoverCalls())
    }

    @Test fun `logout during an active assignment stops the collector`() = runTest {
        grants.persistedEpoch = 5
        repository.stateResult = Result.success(activeState(DriverStatus.ON_TRIP, sessionEpoch = 5))
        val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
        val viewModel = createViewModel(coordinator = coordinator)
        grantPermissionsAndEnableGps(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.Running)
        assertEquals(1, locationSource.samples.subscriptionCount.value)

        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        assertEquals(0, locationSource.samples.subscriptionCount.value)
        assertEquals(1, uploader.clearSamplesCalls)
    }

    @Test
    fun `GET first permission then GPS resumes the existing grant without another GET`() = readyAfterGet(gpsFirst = false)

    @Test
    fun `GET first GPS then permission sync resumes exactly one collector`() = readyAfterGet(gpsFirst = true)

    private fun readyAfterGet(gpsFirst: Boolean) = runTest {
        grants.persistedEpoch = 5
        repository.stateResult = Result.success(availableState(5))
        val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
        val viewModel = createViewModel(coordinator = coordinator)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        val oldSample = LocationSample("before-ready", "old-grant", 1, 10.0, 106.0, 1, sessionEpoch = 4)
        locationSource.samples.emit(oldSample)
        val permission = if (gpsFirst) {
            DriverHomeUiAction.SyncPermissionState(true, true, false)
        } else {
            DriverHomeUiAction.UpdatePermissionResult(true, true, false)
        }
        val gps = DriverHomeUiAction.UpdateLocationServiceState(true)
        viewModel.onAction(if (gpsFirst) gps else permission)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        viewModel.onAction(if (gpsFirst) permission else gps)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.Running)
        viewModel.onAction(permission)
        viewModel.onAction(gps)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, locationSource.samples.subscriptionCount.value)
        val currentSample = oldSample.copy(messageId = "current", deviceSessionId = "persisted-grant", sessionEpoch = 5)
        locationSource.samples.emit(currentSample)
        testDispatcher.scheduler.runCurrent()
        assertEquals(listOf(currentSample), uploader.enqueuedSamples)
        assertEquals(5L, grants.persistedEpoch)
        assertEquals(listOf("getDriverState"), repository.callLog)
        coordinator.stopTracking()
    }

    @Test
    fun `ready callbacks cannot bypass retired foreign or recovery-required authority`() = runTest {
        for (boundary in listOf("retired", "foreign", "recovery", "offline")) {
            grants = FakeSessionGrants().apply {
                persistedEpoch = 5
                if (boundary == "retired") retired.add(5)
                if (boundary == "foreign") boundOwner = "another-driver"
            }
            repository = ScriptedDriverRepository(grants).apply {
                stateResult = Result.success(availableState(5).let {
                    if (boundary == "offline") it.copy(status = DriverStatus.OFFLINE) else it
                })
            }
            val coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader)
            val viewModel = createViewModel(coordinator = coordinator)
            testDispatcher.scheduler.advanceUntilIdle()
            if (boundary == "recovery") coordinator.markRecoveryRequired("Takeover is not confirmed")
            grantPermissionsAndEnableGps(viewModel)
            assertFalse("Readiness must not bypass $boundary", content(viewModel).trackingState is TrackingState.Running)
            assertEquals(0, locationSource.samples.subscriptionCount.value)
            assertEquals(listOf("getDriverState"), repository.callLog)
            assertTrue(uploader.enqueuedSamples.isEmpty())
        }
    }

    @Test
    fun `offline refetch cannot clear an unresolved recovery before readiness resumes`() = runTest {
        grants.persistedEpoch = 5
        repository.stateResult = Result.success(availableState(5))
        val coordinator = DriverTrackingCoordinator(locationSource)
        val viewModel = createViewModel(coordinator = coordinator)
        testDispatcher.scheduler.advanceUntilIdle()
        coordinator.markRecoveryRequired("Recovery must be confirmed")
        repository.stateResult = Result.success(availableState(5).copy(status = DriverStatus.OFFLINE))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.RecoveryRequired)
        repository.stateResult = Result.success(availableState(5))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)
        assertTrue(content(viewModel).trackingState is TrackingState.RecoveryRequired)
        assertEquals(0, locationSource.samples.subscriptionCount.value)
        assertEquals(0, repository.recoverCalls())
    }

    @Test
    fun `new state read fences a suspended readiness validation`() = suspendedReadinessInvalidated(logout = false)

    @Test
    fun `logout fences a suspended readiness validation`() = suspendedReadinessInvalidated(logout = true)

    private fun suspendedReadinessInvalidated(logout: Boolean) = runTest {
        grants.persistedEpoch = 5
        repository.stateResult = Result.success(availableState(5))
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        val checksBeforeReadiness = grants.authorizationChecks
        grants.authorizationGate = CompletableDeferred()
        grantPermissionsAndEnableGps(viewModel)
        assertTrue("Readiness validation must actually be suspended", grants.authorizationChecks > checksBeforeReadiness)
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        if (logout) {
            viewModel.onAction(DriverHomeUiAction.EndSession)
        } else {
            repository.stateResult = Result.success(availableState(5).copy(status = DriverStatus.OFFLINE))
            viewModel.onAction(DriverHomeUiAction.Refresh)
        }
        testDispatcher.scheduler.runCurrent()
        grants.authorizationGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        assertEquals(0, locationSource.samples.subscriptionCount.value)
        if (logout) {
            assertTrue(viewModel.sessionEnded.value)
            assertNull(content(viewModel).driverState)
        } else {
            assertEquals(DriverStatus.OFFLINE, content(viewModel).driverState?.status)
        }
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
    fun `logout failure stays stopped reports incomplete sign out and safely retries`() = runTest {
        val viewModel = createViewModel(coordinator = DriverTrackingCoordinator(locationSource, uploader = uploader))
        arrangeResumedTracking(viewModel)
        repository.recoveryGate = CompletableDeferred()
        repository.scriptRecovery(listOf(Result.success(availableState(5, 3))))
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.runCurrent()
        logoutFailure = java.io.IOException("lifecycle storage unavailable")

        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse("Failed durable invalidation must not signal completed sign out", viewModel.sessionEnded.value)
        assertTrue(content(viewModel).errorMessage?.contains("Retry Sign Out") == true)
        assertNull(content(viewModel).driverState)
        assertFalse(content(viewModel).canGoOnline)
        assertFalse(content(viewModel).canGoOffline)
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        assertEquals(1, uploader.clearSamplesCalls)

        repository.recoveryGate!!.complete(Unit)
        viewModel.onAction(DriverHomeUiAction.Refresh)
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        grantPermissionsAndEnableGps(viewModel)
        locationSource.samples.emit(LocationSample("late", "old-grant", 1, 10.0, 106.0, 1, sessionEpoch = 5))
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(content(viewModel).driverState)
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
        assertTrue(uploader.enqueuedSamples.isEmpty())
        assertEquals(1, repository.recoverCalls())

        logoutFailure = null
        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, events.count { it == "logout" })
        assertTrue(viewModel.sessionEnded.value)
        assertNull(content(viewModel).driverState)
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
    }

    @Test
    fun `cancelled logout does not signal successful invalidation`() = runTest {
        val viewModel = createViewModel()
        arrangeResumedTracking(viewModel)
        logoutFailure = CancellationException("session scope cancelled")
        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.sessionEnded.value)
        assertNull(content(viewModel).errorMessage)
        assertNull(content(viewModel).driverState)
        assertTrue(content(viewModel).trackingState is TrackingState.Stopped)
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
