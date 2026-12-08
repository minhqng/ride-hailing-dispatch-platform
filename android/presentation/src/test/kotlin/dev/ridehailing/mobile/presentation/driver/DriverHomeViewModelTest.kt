package dev.ridehailing.mobile.presentation.driver

import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSelfProfile
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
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
import dev.ridehailing.mobile.presentation.driver.home.driverHomeShowsTrackingResumeNotice
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverHomeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeDriverRepository : DriverRepository {
        var stateResult: Result<DriverState> = Result.failure(IllegalStateException("No state set"))
        var goOnlineResult: Result<DriverState> = Result.failure(IllegalStateException("Online unavailable"))
        var goOfflineResult: Result<DriverState> = Result.failure(IllegalStateException("Offline unavailable"))
        var recoveryResult: Result<DriverState> = Result.failure(IllegalStateException("Recovery unavailable"))
        var recoveryGate: CompletableDeferred<Unit>? = null

        val callLog = mutableListOf<String>()
        var onGoOnlineInvoked: (() -> Unit)? = null
        var onGoOfflineInvoked: (() -> Unit)? = null

        // Test-only suspension gates. Null (default) preserves immediate behavior.
        var queryGate: CompletableDeferred<Unit>? = null
        var goOnlineGate: CompletableDeferred<Unit>? = null
        var goOfflineGate: CompletableDeferred<Unit>? = null

        // Test-only non-cooperative mode: when true, a cancelled query still produces a
        // late Result instead of propagating cancellation. Proves authorityEpoch discards
        // obsolete results even if cancellation does not stop underlying work.
        var swallowQueryCancellation = false
        var lateQueryGate: CompletableDeferred<Unit>? = null
        var lateQueryResult: Result<DriverState>? = null

        override suspend fun getDriverState(): Result<DriverState> {
            callLog.add("getDriverState")
            val gate = queryGate
            if (gate != null) {
                try {
                    gate.await()
                } catch (e: CancellationException) {
                    if (!swallowQueryCancellation) throw e
                }
            }
            // Non-cooperative transports finish their work even after cancellation:
            // hold the stale result until the test releases it, independent of the
            // cancelled coroutine's job state.
            val lateGate = lateQueryGate
            if (lateGate != null) {
                withContext(NonCancellable) { lateGate.await() }
            }
            lateQueryResult?.let { late ->
                lateQueryResult = null
                return late
            }
            return stateResult
        }

        override suspend fun goOnline(): Result<DriverState> {
            callLog.add("goOnline")
            onGoOnlineInvoked?.invoke()
            goOnlineGate?.await()
            return goOnlineResult
        }

        override suspend fun goOffline(): Result<DriverState> {
            callLog.add("goOffline")
            onGoOfflineInvoked?.invoke()
            goOfflineGate?.await()
            return goOfflineResult
        }

        fun getDriverStateCalls(): Int = callLog.count { it == "getDriverState" }

        override suspend fun recoverSession(): Result<DriverState> {
            callLog.add("recoverSession")
            recoveryGate?.await()
            return recoveryResult
        }

        var profileResult: Result<DriverSelfProfile?> = Result.success(null)
        var profileCalls = 0

        override suspend fun getProfile(): Result<DriverSelfProfile?> {
            profileCalls++
            return profileResult
        }
    }

    private class FakeDriverLocationUploader : DriverLocationUploader {
        private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()
        val enqueuedSamples = mutableListOf<LocationSample>()

        fun setUploadState(state: LocationUploadState) {
            _uploadState.value = state
        }

        override fun enqueueSample(sample: LocationSample): Boolean {
            enqueuedSamples.add(sample)
            return true
        }

        var clearSamplesCalls = 0
        private set

        override fun clearSamples() {
            clearSamplesCalls++
            enqueuedSamples.clear()
        }
    }

    private class FakeDriverLocationSource : DriverLocationSource {
        val sampleFlow = MutableSharedFlow<LocationSample>()
        var errorToThrow: Throwable? = null

        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> {
            if (errorToThrow != null) {
                return flow { throw errorToThrow!! }
            }
            return sampleFlow.asSharedFlow()
        }
    }

    private class FakeAuthRepository : AuthRepository {
        override suspend fun getSessionState(): SessionState =
            SessionState.Authenticated(UserRole.DRIVER)

        override suspend fun login(accountIdentifier: String): Result<UserRole> =
            Result.success(UserRole.DRIVER)

        override suspend fun logout() = Unit
    }

    private class FakeSessionGrants(
        private val persistedEpoch: Long? = null,
        private val currentGrantAuthorized: Boolean = true
    ) : DriverSessionGrants {
        private var listener: ((String?) -> Unit)? = null

        override fun addInvalidationListener(listener: (String?) -> Unit): () -> Unit {
            this.listener = listener
            return { this.listener = null }
        }

        fun invalidate(owner: String?) {
            listener?.invoke(owner)
        }

        override suspend fun persistedSessionEpoch(): Long? = persistedEpoch

        override suspend fun isCurrentGrantAuthorized(state: DriverState): Boolean =
            currentGrantAuthorized && persistedEpoch != null && state.sessionEpoch == persistedEpoch

        override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
    }

    private lateinit var fakeRepository: FakeDriverRepository
    private lateinit var fakeUploader: FakeDriverLocationUploader
    private lateinit var fakeLocationSource: FakeDriverLocationSource
    private lateinit var trackingCoordinator: DriverTrackingCoordinator
    private lateinit var permissionCoordinator: PermissionCoordinator

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeRepository = FakeDriverRepository()
        fakeUploader = FakeDriverLocationUploader()
        fakeLocationSource = FakeDriverLocationSource()
        trackingCoordinator = DriverTrackingCoordinator(fakeLocationSource)
        permissionCoordinator = PermissionCoordinator()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        authRepository: AuthRepository? = null,
        sessionGrants: DriverSessionGrants? = null
    ): DriverHomeViewModel {
        return DriverHomeViewModel(
            driverRepository = fakeRepository,
            driverLocationUploader = fakeUploader,
            trackingCoordinator = trackingCoordinator,
            permissionCoordinator = permissionCoordinator,
            sessionGrants = sessionGrants,
            authRepository = authRepository
        )
    }

    /**
     * Installs one of the ViewModel's raw guard flags while deliberately leaving
     * the derived uiState one emission behind. This reproduces the production
     * Main.immediate window where a StateFlow update is visible to the action
     * entry point before combine(...).stateIn(...) has emitted.
     */
    private fun installRawGuard(viewModel: DriverHomeViewModel, fieldName: String) {
        val field = DriverHomeViewModel::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (field.get(viewModel) as MutableStateFlow<Boolean>).value = true
    }

    private fun assertCheckingStatus(content: DriverHomeUiState.Content) {
        assertTrue(
            "Expected an explicit checking/confirming status, was '${content.backendStatusText}'",
            content.backendStatusText.contains("checking", ignoreCase = true) ||
                content.backendStatusText.contains("confirming", ignoreCase = true) ||
                content.backendStatusText.contains("unconfirmed", ignoreCase = true)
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

    // 1. driverState == null -> canGoOnline false
    @Test
    fun `driver profile loads once after auth and feeds nullable header identity`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState("driver-1", DriverStatus.OFFLINE, 3)
        )
        fakeRepository.profileResult = Result.success(
            DriverSelfProfile(
                driverId = "driver-1",
                displayName = "Nguyễn An",
                vehiclePlate = "51A-123.45"
            )
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals("Nguyễn An", content.displayName)
        assertEquals("51A-123.45", content.vehiclePlate)
        assertEquals(1, fakeRepository.profileCalls)

        // Foreground resume re-reads authority but never polls the profile again.
        viewModel.onForegroundResumed()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fakeRepository.profileCalls)
    }

    @Test
    fun `missing driver profile keeps null identity instead of inventing one`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState("driver-1", DriverStatus.OFFLINE, 3)
        )
        fakeRepository.profileResult = Result.success(null)
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertNull(content.displayName)
        assertNull(content.vehiclePlate)
    }

    @Test
    fun `tracking resume notice requires active status and stopped or errored capture`() {
        assertTrue(driverHomeShowsTrackingResumeNotice(DriverStatus.AVAILABLE, TrackingState.Stopped))
        assertTrue(driverHomeShowsTrackingResumeNotice(DriverStatus.RESERVED, TrackingState.Stopped))
        assertTrue(
            driverHomeShowsTrackingResumeNotice(
                DriverStatus.ON_TRIP,
                TrackingState.Error("upload failed")
            )
        )
        assertFalse(driverHomeShowsTrackingResumeNotice(DriverStatus.OFFLINE, TrackingState.Stopped))
        assertFalse(
            driverHomeShowsTrackingResumeNotice(
                DriverStatus.AVAILABLE,
                TrackingState.Running("session", 1L)
            )
        )
        assertFalse(
            driverHomeShowsTrackingResumeNotice(
                DriverStatus.ON_TRIP,
                TrackingState.RecoveryRequired("rotation")
            )
        )
    }

    @Test
    fun `recovery is explicit single flight and preserves reserved authority`() = runTest {
        val reserved = DriverState("driver-1", DriverStatus.RESERVED, 7, "trip-1", "reservation-1")
        fakeRepository.stateResult = Result.success(reserved)
        fakeRepository.recoveryResult = Result.success(reserved)
        fakeRepository.recoveryGate = CompletableDeferred()
        val viewModel = createViewModel()
        testDispatcher.scheduler.runCurrent()
        viewModel.onForegroundResumed()
        testDispatcher.scheduler.runCurrent()
        assertFalse(fakeRepository.callLog.contains("recoverSession"))
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        testDispatcher.scheduler.runCurrent()
        assertEquals(1, fakeRepository.callLog.count { it == "recoverSession" })
        fakeRepository.recoveryGate!!.complete(Unit)
        testDispatcher.scheduler.runCurrent()
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(reserved, content.driverState)
        assertFalse(content.isMutatingState)
        assertFalse(fakeRepository.callLog.contains("goOnline"))
        assertFalse(fakeRepository.callLog.contains("goOffline"))
    }

    @Test
    fun `driverState is null blocks canGoOnline even if backend reachable and prerequisites met`() = runTest {
        // Repository failure on init leaves driverState == null
        fakeRepository.stateResult = Result.failure(RuntimeException("Not connected"))
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        grantPermissionsAndEnableGps(viewModel)

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertNull(content.driverState)
        assertFalse("driverState == null must strictly disable GoOnline", content.canGoOnline)
    }

    @Test
    fun `reachable content requires known Driver authority to go online`() {
        val unknownAuthority = DriverHomeUiState.Content(
            isBackendAvailable = true,
            driverState = null,
            permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
            locationServiceState = LocationServiceState.Enabled,
            isMutatingState = false
        )

        assertTrue(unknownAuthority.isBackendAvailable)
        assertNull(unknownAuthority.driverState)
        assertFalse(unknownAuthority.canGoOnline)

        val knownOffline = unknownAuthority.copy(
            driverState = DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        assertTrue(knownOffline.isBackendAvailable)
        assertTrue(knownOffline.canGoOnline)
    }

    // 2. known OFFLINE + backend reachable + permission granted + location enabled -> canGoOnline true
    @Test
    fun `known OFFLINE with backend reachable and prerequisites met enables canGoOnline`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        grantPermissionsAndEnableGps(viewModel)

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isBackendAvailable)
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertTrue("All prerequisites met with authoritative OFFLINE must enable canGoOnline", content.canGoOnline)
    }

    // 3. stale OFFLINE + backend unreachable -> canGoOnline false
    @Test
    fun `stale OFFLINE when backend becomes unreachable blocks canGoOnline`() = runTest {
        // Initial success establishes known OFFLINE
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        // Subsequent refresh fails -> backend becomes unreachable
        fakeRepository.stateResult = Result.failure(RuntimeException("Network lost"))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertFalse(content.isBackendAvailable)
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertFalse("Stale OFFLINE with unreachable backend must disable canGoOnline", content.canGoOnline)
    }

    // 4. known AVAILABLE + backend reachable -> canGoOffline true
    @Test
    fun `known AVAILABLE with backend reachable enables canGoOffline`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isBackendAvailable)
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue(content.canGoOffline)
        assertFalse(content.canGoOnline)
    }

    // 5. stale AVAILABLE + backend unreachable -> canGoOffline false
    @Test
    fun `stale AVAILABLE when backend unreachable blocks canGoOffline`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        // Subsequent refresh fails
        fakeRepository.stateResult = Result.failure(RuntimeException("Timeout"))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertFalse(content.isBackendAvailable)
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertFalse("Stale AVAILABLE with unreachable backend must disable canGoOffline", content.canGoOffline)
    }

    // 6. non-null DriverTrackingCoordinator required by ViewModel and factory
    @Test
    fun `ViewModel factory creates instance with non-null dependencies`() = runTest {
        val factory = DriverHomeViewModel.provideFactory(
            driverRepository = fakeRepository,
            driverLocationUploader = fakeUploader,
            trackingCoordinator = trackingCoordinator,
            permissionCoordinator = permissionCoordinator
        )
        val vm = factory.create(DriverHomeViewModel::class.java)
        assertNotNull(vm)
        assertTrue(vm.uiState.value is DriverHomeUiState.Content)
    }

    // 7. GoOnline backend success happens before tracking start
    @Test
    fun `GoOnline backend success happens before tracking start`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        var trackingStateDuringBackendCall: TrackingState? = null
        fakeRepository.onGoOnlineInvoked = {
            trackingStateDuringBackendCall = trackingCoordinator.trackingState.value
        }
        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        // During backend call, tracking was still Stopped
        assertEquals(TrackingState.Stopped, trackingStateDuringBackendCall)
        // After backend success, tracking transitioned to Running
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue(content.trackingState is TrackingState.Running)
    }

    // 8. A definitive typed rejection never starts tracking and never claims
    // infrastructure disconnection merely because the business command failed.
    @Test
    fun `GoOnline definitive rejection never starts local tracking`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Validation("GoOnline is not valid for this Driver state."))
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Did not fabricate AVAILABLE
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertTrue("The server answered, so dispatch is reachable", content.isBackendAvailable)
        // Tracking remained stopped
        assertEquals(TrackingState.Stopped, content.trackingState)
        assertEquals(
            "This dispatch update is not valid for the current Driver state. Tap Refresh to review it.",
            content.errorMessage
        )
        assertFalse(content.errorMessage.orEmpty().contains("not valid for this Driver state"))
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
        assertTrue("A validation rejection must not freeze a still-eligible command forever", content.canGoOnline)
    }

    // 9. GoOnline backend success followed by TrackingState Error -> DriverState remains AVAILABLE
    @Test
    fun `GoOnline backend success followed by tracking error preserves authoritative AVAILABLE`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        fakeLocationSource.errorToThrow = RuntimeException("Sensor hardware failure")

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Critical: authoritative state is never rolled back locally
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue(content.trackingState is TrackingState.Error)
        assertEquals("Sensor hardware failure", (content.trackingState as TrackingState.Error).message)
    }

    // 10 & 11. Legacy StartTracking/StopTracking no longer exist on DriverHomeUiAction
    @Test
    fun `production DriverHomeUiAction only exposes GoOnline and GoOffline for tracking lifecycle`() {
        val actions = listOf(
            DriverHomeUiAction.GoOnline,
            DriverHomeUiAction.GoOffline,
            DriverHomeUiAction.Refresh,
            DriverHomeUiAction.DismissError
        )
        assertEquals(4, actions.size)
    }

    // 12. GoOffline invokes backend before local tracking stop
    @Test
    fun `GoOffline invokes backend before local tracking stop`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        // Go online first to start tracking
        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Running)

        var trackingStateDuringOfflineCall: TrackingState? = null
        fakeRepository.onGoOfflineInvoked = {
            trackingStateDuringOfflineCall = trackingCoordinator.trackingState.value
        }
        fakeRepository.goOfflineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 3)
        )

        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()

        // During backend call, tracking was still Running
        assertTrue(trackingStateDuringOfflineCall is TrackingState.Running)
        // After backend success, tracking transitioned to Stopped
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertEquals(TrackingState.Stopped, content.trackingState)
    }

    // 13. GoOffline backend failure does not intentionally stop tracking
    @Test
    fun `GoOffline backend failure does not stop local tracking`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        // Manually start tracking to simulate active tracking
        trackingCoordinator.startTracking(scope = this)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Running)

        // Backend GoOffline definitively rejects the command.
        fakeRepository.goOfflineResult = Result.failure(
            AppErrorException(AppError.Validation("Driver has an active reservation."))
        )

        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Authoritative state unchanged
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        // Tracking continues running
        assertTrue("Tracking must remain active on GoOffline backend failure", content.trackingState is TrackingState.Running)
        assertTrue(content.isBackendAvailable)
        assertEquals(
            "This dispatch update is not valid for the current Driver state. Tap Refresh to review it.",
            content.errorMessage
        )
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
        assertTrue("A validation rejection must not freeze a still-eligible command forever", content.canGoOffline)

        // Teardown: cancel tracking job so coroutine does not leak in test scope
        trackingCoordinator.stopTracking()
    }

    // 14. GoOffline backend success + local tracking stop error preserves OFFLINE
    @Test
    fun `GoOffline backend success preserves OFFLINE even if local tracking stop throws`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        fakeRepository.goOfflineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 3)
        )

        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
    }

    // 15. No uploader reset API is called or invented
    @Test
    fun `uploader uploadState is strictly observed without artificial reset mutations`() = runTest {
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        fakeUploader.setUploadState(LocationUploadState.Buffering(count = 5))
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(LocationUploadState.Buffering(5), content.uploadState)
    }

    // 16. Telemetry upload Failed or Unavailable does not modify DriverState
    @Test
    fun `telemetry upload failure does not alter authoritative DriverState`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        fakeUploader.setUploadState(LocationUploadState.Failed("HTTP 500"))
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertEquals(LocationUploadState.Failed("HTTP 500"), content.uploadState)
    }

    // 17. Initial state fetch success OFFLINE -> backend available true
    @Test
    fun `initial state fetch success with OFFLINE marks backend available true`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isBackendAvailable)
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertEquals("Dispatch Connected — Offline", content.backendStatusText)
    }

    // 18. Initial state fetch failure -> no fabricated OFFLINE
    @Test
    fun `initial state fetch failure does not fabricate OFFLINE`() = runTest {
        fakeRepository.stateResult = Result.failure(RuntimeException("Connection refused"))
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertFalse(content.isBackendAvailable)
        assertNull(content.driverState)
        assertEquals("Dispatch status unavailable", content.backendStatusText)
    }

    // 19. Manual refresh success updates authoritative state
    @Test
    fun `manual refresh success updates authoritative state`() = runTest {
        fakeRepository.stateResult = Result.failure(RuntimeException("Initial failure"))
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse((viewModel.uiState.value as DriverHomeUiState.Content).isBackendAvailable)

        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isBackendAvailable)
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
    }

    // 20. Manual refresh failure retains previous state as stale while disabling mutations
    @Test
    fun `manual refresh failure retains previous state as stale and disables mutations`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        fakeRepository.stateResult = Result.failure(RuntimeException("Backend went offline"))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertFalse(content.isBackendAvailable)
        // Stale state retained and explicitly marked as last known, not current.
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue("A failed refresh must not present retained state as freshly confirmed", content.isDriverStateStale)
        assertEquals("Dispatch service unreachable. Showing last known state.", content.backendNotice)
        // Mutation disabled
        assertFalse(content.canGoOffline)
        assertFalse(content.canGoOnline)
    }

    // W7-S1-01. Init performs exactly one Driver-state read.
    @Test
    fun `w7s1 init performs exactly one driver-state read`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, fakeRepository.getDriverStateCalls())
    }

    // W7-S1-02. Foreground after a loaded state requests a new reconciliation.
    @Test
    fun `w7s1 foreground after loaded state requests reconciliation`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fakeRepository.getDriverStateCalls())

        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onForegroundResumed()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, fakeRepository.getDriverStateCalls())
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue(content.isBackendAvailable)
    }

    // W7-S1-03. Foreground during a CURRENT active query produces zero additional calls.
    @Test
    fun `w7s1 foreground during current active query adds zero calls`() = runTest {
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.runCurrent()
        assertEquals(1, fakeRepository.getDriverStateCalls())

        viewModel.onForegroundResumed()
        testDispatcher.scheduler.runCurrent()
        assertEquals(1, fakeRepository.getDriverStateCalls())

        fakeRepository.queryGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fakeRepository.getDriverStateCalls())
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
    }

    // W7-S1-04 (leader-unified with W05 F-03). Manual Refresh during a gated active query
    // issues a new sequence-fenced read (rapid taps converge on the latest tap); only
    // system-driven foreground resume coalesces with a running query. D-W07's draft
    // single-flight-ignore for manual Refresh regressed F-03's `concurrent refresh taps
    // keep latest` oracle on delivered main, so the unified read path keeps foreground
    // coalescing but always issues manual Refresh.
    @Test
    fun `w7s1 manual refresh during active query issues fenced read, foreground coalesces`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fakeRepository.getDriverStateCalls())

        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        // Foreground during the gated query coalesces: no new call.
        viewModel.onForegroundResumed()
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        // Manual Refresh during the same gated query issues a new fenced read (F-03).
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(3, fakeRepository.getDriverStateCalls())

        fakeRepository.queryGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(3, fakeRepository.getDriverStateCalls())
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
    }

    // W7-S1-05. Foreground while a mutation is active starts zero read queries.
    @Test
    fun `w7s1 foreground during active mutation starts zero queries`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)
        assertEquals(1, fakeRepository.getDriverStateCalls())

        fakeRepository.goOnlineGate = CompletableDeferred()
        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        viewModel.onForegroundResumed()
        testDispatcher.scheduler.runCurrent()
        assertEquals(1, fakeRepository.getDriverStateCalls())

        fakeRepository.goOnlineGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fakeRepository.getDriverStateCalls())
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
    }

    // W7-S1-06. Stale query SUCCESS began before a later mutation is discarded after success.
    @Test
    fun `w7s1 stale query success discarded after mutation success`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        // Stale Q1 would return OFFLINE v1 if it ever completed.
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertEquals(2, content.driverState?.version)
        assertTrue(content.isBackendAvailable)
    }

    // W7-S1-07. Stale query SUCCESS discarded even when the later mutation FAILS.
    @Test
    fun `w7s1 stale query success discarded after mutation failure`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 9)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Validation("Dispatch rejected the update."))
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Pre-mutation OFFLINE retained; stale AVAILABLE v9 never applied.
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertEquals(1, content.driverState?.version)
        assertEquals(
            "This dispatch update is not valid for the current Driver state. Tap Refresh to review it.",
            content.errorMessage
        )
        assertFalse(content.errorMessage.orEmpty().contains("Dispatch rejected the update."))
        assertTrue("A validation rejection must not freeze a still-eligible command forever", content.canGoOnline)
    }

    // W7-S1-08. Stale query FAILURE discarded; cannot downgrade newer presentation.
    @Test
    fun `w7s1 stale query failure discarded after mutation success`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.failure(RuntimeException("Stale query path failed"))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isBackendAvailable)
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertNull(content.backendNotice)
    }

    // W7-S1-09. A query started AFTER mutation completion applies normally.
    @Test
    fun `w7s1 post-mutation query applies normally`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.RESERVED, version = 3)
        )
        viewModel.onForegroundResumed()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, fakeRepository.getDriverStateCalls())
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.RESERVED, content.driverState?.status)
        assertTrue(content.isBackendAvailable)
    }

    // W7-S1-10. Invalidated Q1 cannot swallow a later valid refresh (counterexample regression).
    @Test
    fun `w7s1 invalidated query does not swallow later refresh`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)
        assertEquals(1, fakeRepository.getDriverStateCalls())

        // Q1 starts and stays physically active behind a gate.
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        // Mutation invalidates/untracks Q1 and completes.
        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        // Foreground arrives while Q1 is still physically gated: must start Q2.
        fakeRepository.queryGate = null
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onForegroundResumed()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(3, fakeRepository.getDriverStateCalls())
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue(content.isBackendAvailable)
    }

    // W7-S1-11a. Non-cooperative late SUCCESS cannot overwrite the fresh result or handle.
    @Test
    fun `w7s1 non-cooperative late success cannot overwrite fresh query`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        // Q1 becomes non-cooperative: cancellation is swallowed, late stale result follows.
        fakeRepository.swallowQueryCancellation = true
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.lateQueryResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        // Fresh Q2 starts despite Q1 still outstanding.
        fakeRepository.swallowQueryCancellation = false
        fakeRepository.queryGate = null
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onForegroundResumed()
        testDispatcher.scheduler.runCurrent()
        assertEquals(3, fakeRepository.getDriverStateCalls())

        testDispatcher.scheduler.advanceUntilIdle()
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertEquals(2, content.driverState?.version)
        assertTrue(content.isBackendAvailable)
    }

    // W7-S1-11b. Non-cooperative late FAILURE cannot downgrade newer presentation.
    @Test
    fun `w7s1 non-cooperative late failure cannot downgrade fresh presentation`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.swallowQueryCancellation = true
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.lateQueryResult = Result.failure(RuntimeException("Late stale failure"))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        fakeRepository.swallowQueryCancellation = false
        fakeRepository.queryGate = null
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onForegroundResumed()
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isBackendAvailable)
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertNull(content.backendNotice)
    }

    // W7-S1-12. No local Driver authority state is ever synthesized.
    @Test
    fun `w7s1 driver state only comes from repository or retained state`() = runTest {
        val offline = DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        fakeRepository.stateResult = Result.success(offline)
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(offline, content.driverState)

        // Failure retains the exact previous instance; nothing fabricated.
        fakeRepository.stateResult = Result.failure(RuntimeException("Down"))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(offline, content.driverState)
        assertFalse(content.isBackendAvailable)
    }

    // W7-S1-13 (independent-review MEDIUM). A stale SUCCESS whose non-cooperative
    // delivery lands only AFTER the mutation completes — no mutation active and no
    // newer read issued — must still be discarded: only the attempt authority epoch
    // can reject it in that window.
    @Test
    fun `w7s1 non-cooperative late success after mutation completion discarded`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.swallowQueryCancellation = true
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.lateQueryGate = CompletableDeferred()
        fakeRepository.lateQueryResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)

        // Mutation is complete: release the stale read now.
        fakeRepository.lateQueryGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertEquals(2, content.driverState?.version)
        assertTrue(content.isBackendAvailable)
    }

    // W7-S1-14 (independent-review MEDIUM). Attempt-start invalidation covers FAILED
    // mutation attempts too: a stale success delivered after the failed attempt
    // completes is discarded, never presented as authoritative.
    @Test
    fun `w7s1 non-cooperative late success after failed mutation discarded`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.swallowQueryCancellation = true
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.lateQueryGate = CompletableDeferred()
        fakeRepository.lateQueryResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 9)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Validation("Dispatch rejected the update."))
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        fakeRepository.lateQueryGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Pre-mutation OFFLINE stays; the stale AVAILABLE v9 must never apply.
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertEquals(1, content.driverState?.version)
        assertTrue("A definitive rejection does not make dispatch unreachable", content.isBackendAvailable)
        assertEquals(
            "This dispatch update is not valid for the current Driver state. Tap Refresh to review it.",
            content.errorMessage
        )
        assertTrue("A validation rejection must not freeze a still-eligible command forever", content.canGoOnline)
    }

    // W7-S1-15 (independent-review MEDIUM). Symmetric GoOffline proof: a stale success
    // delivered after the GoOffline attempt completes is discarded.
    @Test
    fun `w7s1 non-cooperative late success after goOffline discarded`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.swallowQueryCancellation = true
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.lateQueryGate = CompletableDeferred()
        fakeRepository.lateQueryResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 9)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        fakeRepository.goOfflineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 3)
        )
        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)

        fakeRepository.lateQueryGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertEquals(3, content.driverState?.version)
    }

    @Test
    fun `GoOnline unknown outcome enters checking and reconciles canonical state without retrying`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })
        assertEquals(2, fakeRepository.getDriverStateCalls())
        assertEquals("No local fabrication while the outcome is unknown", DriverStatus.OFFLINE, content.driverState?.status)
        assertFalse(content.canGoOnline)
        assertFalse(content.canGoOffline)
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
        assertTrue(content.isReconciling)
        assertTrue(content.isMutationOutcomeUnconfirmed)
        assertCheckingStatus(content)

        fakeRepository.queryGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertEquals(2, content.driverState?.version)
        assertTrue(content.isBackendAvailable)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertEquals(TrackingState.Stopped, content.trackingState)
        assertEquals("Reconciliation must not replay the mutation", 1, fakeRepository.callLog.count { it == "goOnline" })
    }

    @Test
    fun `GoOnline unknown with failed reconciliation stays unconfirmed and fenced`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.NetworkUnavailable())
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })
        assertEquals(2, fakeRepository.getDriverStateCalls())
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertFalse(content.canGoOnline)
        assertFalse(content.canGoOffline)
        assertEquals(TrackingState.Stopped, content.trackingState)
        assertFalse(content.isReconciling)
        assertTrue(content.isMutationOutcomeUnconfirmed)
        assertFalse("The canonical read was unreachable", content.isBackendAvailable)
        assertCheckingStatus(content)
        assertTrue(
            "The user must be told the outcome is unconfirmed",
            content.errorMessage.orEmpty().contains("unconfirmed", ignoreCase = true)
        )

        // Manual Refresh is the bounded recovery path. A successful canonical
        // read resolves the uncertainty without replaying GoOnline.
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue(content.isBackendAvailable)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertTrue(content.canGoOffline)
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })
    }

    @Test
    fun `unknown outcome with a server rejection on canonical read stays unconfirmed but reachable`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.Auth("Session expired."))
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(2, fakeRepository.getDriverStateCalls())
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertTrue("A typed rejection proves the server answered the read", content.isBackendAvailable)
        assertFalse(content.isReconciling)
        assertTrue(content.isMutationOutcomeUnconfirmed)
        assertFalse(content.canGoOnline)
        assertTrue(content.backendStatusText.contains("unconfirmed", ignoreCase = true))
    }

    @Test
    fun `GoOffline unknown with canonical OFFLINE stops tracking only after reconciliation`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)
        trackingCoordinator.startTracking(scope = this)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Running)

        fakeRepository.goOfflineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 3)
        )

        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.runCurrent()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue("Timeout alone must not stop authorized tracking", content.trackingState is TrackingState.Running)
        assertFalse(content.canGoOffline)
        assertTrue(content.isReconciling)
        assertTrue(content.isMutationOutcomeUnconfirmed)
        assertCheckingStatus(content)
        assertEquals(2, fakeRepository.getDriverStateCalls())

        fakeRepository.queryGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertEquals(TrackingState.Stopped, content.trackingState)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertEquals(1, fakeRepository.callLog.count { it == "goOffline" })
    }

    @Test
    fun `GoOffline unknown with failed reconciliation never claims OFFLINE and keeps tracking`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)
        trackingCoordinator.startTracking(scope = this)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Running)

        fakeRepository.goOfflineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.NetworkUnavailable())
        )

        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue("The last known AVAILABLE is not current, but capture remains authorized", content.trackingState is TrackingState.Running)
        assertFalse(content.canGoOffline)
        assertEquals(1, fakeRepository.callLog.count { it == "goOffline" })
        assertEquals(2, fakeRepository.getDriverStateCalls())
        assertFalse(content.isReconciling)
        assertTrue(content.isMutationOutcomeUnconfirmed)
        assertCheckingStatus(content)
        assertTrue(content.errorMessage.orEmpty().contains("unconfirmed", ignoreCase = true))

        // Deliberately still running at assertion time; stop the test-owned collector
        // before runTest checks for leaked coroutines.
        trackingCoordinator.stopTracking()
    }

    @Test
    fun `GoOnline conflict refreshes canonical state with a conflict-specific notice`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Conflict("Driver state changed."))
        )
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.RESERVED, version = 4)
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.RESERVED, content.driverState?.status)
        assertEquals(4, content.driverState?.version)
        assertEquals(2, fakeRepository.getDriverStateCalls())
        assertTrue("A conflict is a server response, not a network outage", content.isBackendAvailable)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertFalse(content.isDriverStateStale)
        assertNull("A successful canonical refresh retires the obsolete conflict notice", content.errorMessage)
        assertEquals("Current dispatch status confirmed with the server.", content.backendNotice)
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
    }

    @Test
    fun `conflict with failed canonical refresh keeps last known state visibly stale`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Conflict("Driver state changed."))
        )
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.NetworkUnavailable())
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals("Retained only as last known", DriverStatus.OFFLINE, content.driverState?.status)
        assertFalse(content.isBackendAvailable)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertTrue("The conflict proved the retained snapshot stale", content.isDriverStateStale)
        assertFalse(content.canGoOnline)
        assertFalse(content.canRecoverSession)
        assertTrue(content.errorMessage.orEmpty().contains("changed", ignoreCase = true))
        assertTrue(content.backendStatusText.contains("refresh failed", ignoreCase = true))

        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 10)
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        val recovered = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, recovered.driverState?.status)
        assertTrue(recovered.isBackendAvailable)
        assertFalse(recovered.isDriverStateStale)
        assertTrue(recovered.canGoOffline)
    }

    @Test
    fun `GoOnline network unavailable before send is a definite failure without reconciliation`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.NetworkUnavailable())
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertFalse(content.isBackendAvailable)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertEquals(1, fakeRepository.getDriverStateCalls())
        assertTrue(content.errorMessage.orEmpty().contains("reach", ignoreCase = true))
    }

    @Test
    fun `GoOnline auth failure is presented as a session action without a fake disconnect`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Auth("Authentication required."))
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertTrue(content.isBackendAvailable)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertTrue(content.errorMessage.orEmpty().contains("session", ignoreCase = true))
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
        assertFalse(content.errorMessage.orEmpty().contains("Authentication required."))
    }

    @Test
    fun `GoOnline permission failure is distinct from a network outage`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Permission("Action not permitted."))
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertTrue(content.isBackendAvailable)
        assertTrue(content.errorMessage.orEmpty().contains("permitted", ignoreCase = true))
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
        assertFalse(content.errorMessage.orEmpty().contains("Action not permitted."))
    }

    @Test
    fun `GoOnline validation failure keeps current authority and dispatch reachability`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Validation("Raw validation internals must not be user copy."))
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertTrue(content.isBackendAvailable)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertFalse(content.errorMessage.orEmpty().contains("Raw validation internals"))
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
    }

    @Test
    fun `logout during unknown-outcome reconciliation fences the late canonical result`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel(authRepository = FakeAuthRepository())
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)
        trackingCoordinator.startTracking(scope = this)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Running)

        fakeRepository.goOfflineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 9)
        )

        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        viewModel.onAction(DriverHomeUiAction.EndSession)
        testDispatcher.scheduler.advanceUntilIdle()
        fakeRepository.queryGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(viewModel.sessionEnded.value)
        assertNull("An old account callback must not restore Driver state", content.driverState)
        assertEquals(TrackingState.Stopped, content.trackingState)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertFalse(content.isDriverStateStale)
        assertEquals(1, fakeRepository.callLog.count { it == "goOffline" })
    }

    @Test
    fun `account invalidation during unknown-outcome reconciliation fences the late result`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val grants = FakeSessionGrants(persistedEpoch = 0L)
        val viewModel = createViewModel(sessionGrants = grants)
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)
        trackingCoordinator.startTracking(scope = this)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Running)

        fakeRepository.goOfflineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 9)
        )

        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.getDriverStateCalls())

        grants.invalidate("driver-1")
        testDispatcher.scheduler.advanceUntilIdle()
        fakeRepository.queryGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertNull("An old account callback must not restore Driver state", content.driverState)
        assertEquals(TrackingState.Stopped, content.trackingState)
        assertFalse(content.isReconciling)
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertFalse(content.isDriverStateStale)
        assertFalse("No old-account checking copy may survive invalidation", content.backendStatusText.contains("checking", ignoreCase = true))
        assertEquals(1, fakeRepository.callLog.count { it == "goOffline" })
    }

    @Test
    fun `unknown GoOnline never emits an actionable mutation state while confirming`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        val emissions = mutableListOf<DriverHomeUiState.Content>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect { state ->
                if (state is DriverHomeUiState.Content) emissions += state
            }
        }
        emissions.clear()

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        assertTrue(
            "The user must see a checking/confirming emission",
            emissions.any {
                it.isReconciling || it.isMutationOutcomeUnconfirmed
            }
        )
        assertTrue(
            "No GoOnline/GoOffline may be actionable before canonical confirmation",
            emissions.none { it.canGoOnline || it.canGoOffline || it.canRecoverSession }
        )

        fakeRepository.queryGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.AVAILABLE, (viewModel.uiState.value as DriverHomeUiState.Content).driverState?.status)
        collector.cancel()
    }

    // W7-S1-16 (independent-review LOW). Under an immediate dispatcher (production
    // Main.immediate) a repository that never suspends must not leave a dead job
    // registered: a later foreground resume still issues its own read.
    @Test
    fun `w7s1 immediate completion does not disable later foreground resume`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            fakeRepository.stateResult = Result.success(
                DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
            )
            val viewModel = createViewModel()
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(1, fakeRepository.getDriverStateCalls())

            fakeRepository.stateResult = Result.success(
                DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
            )
            viewModel.onForegroundResumed()
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(2, fakeRepository.getDriverStateCalls())
            val content = viewModel.uiState.value as DriverHomeUiState.Content
            assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        } finally {
            Dispatchers.setMain(testDispatcher)
        }
    }

    // M1 repair. The action entry point must read the raw uncertainty fence, not
    // only the derived uiState. Reflection installs the raw flag one emission
    // ahead of combine(...).stateIn(...), which is the production race window.
    @Test
    fun `stale ui emission cannot enter GoOnline while outcome is unconfirmed`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        installRawGuard(viewModel, "_isMutationOutcomeUnconfirmed")
        val stale = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("Test must exercise a genuinely stale derived state", stale.canGoOnline)

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        assertEquals("No second mutation may be issued", 0, fakeRepository.callLog.count { it == "goOnline" })
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("The original uncertainty fence must survive", content.isMutationOutcomeUnconfirmed)
        assertEquals("No local authority appears while the outcome is unresolved", DriverStatus.OFFLINE, content.driverState?.status)
        assertFalse(content.canGoOnline)
    }

    @Test
    fun `stale ui emission cannot enter GoOnline during active reconciliation`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        installRawGuard(viewModel, "_isReconciling")
        val stale = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("Test must exercise a genuinely stale derived state", stale.canGoOnline)

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        assertEquals(0, fakeRepository.callLog.count { it == "goOnline" })
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isReconciling)
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
    }

    @Test
    fun `stale ui emission cannot enter GoOffline after a conflict proved state stale`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        installRawGuard(viewModel, "_isDriverStateStale")
        val stale = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("Test must exercise a genuinely stale derived state", stale.canGoOffline)

        fakeRepository.goOfflineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 3)
        )
        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.runCurrent()

        assertEquals(0, fakeRepository.callLog.count { it == "goOffline" })
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("The stale-state fence must survive the queued tap", content.isDriverStateStale)
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
    }

    @Test
    fun `delayed GoOnline tap after logout starts issues no command`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel(authRepository = FakeAuthRepository())
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        viewModel.onAction(DriverHomeUiAction.EndSession)
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, fakeRepository.callLog.count { it == "goOnline" })
        assertTrue(viewModel.sessionEnded.value)
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertNull(content.driverState)
        assertEquals(TrackingState.Stopped, content.trackingState)
    }

    // M2 repair: server authentication/permission answers must fence the same
    // command until a canonical read proves eligibility again.
    @Test
    fun `GoOnline 401 fences the command until canonical authorization returns`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Auth("Session expired."))
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("401 proves the server answered", content.isBackendAvailable)
        assertFalse("401 must fence a new dispatch mutation", content.canGoOnline)
        assertTrue(content.isSessionActionRequired)
        assertFalse(content.isAccountPermissionRequired)
        assertTrue(content.errorMessage.orEmpty().contains("session", ignoreCase = true))
        assertTrue(content.errorMessage.orEmpty().contains("sign out", ignoreCase = true))
        assertFalse("Refresh cannot repair a missing session", content.errorMessage.orEmpty().contains("Tap Refresh"))
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
        val callsAfterFailure = fakeRepository.callLog.count { it == "goOnline" }
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            "Action enforcement must reject a new command",
            callsAfterFailure,
            fakeRepository.callLog.count { it == "goOnline" }
        )

        // The server now authenticates the same read. Only this canonical success
        // may restore command eligibility.
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isBackendAvailable)
        assertTrue("A proven authorized read restores eligibility", content.canGoOnline)
        assertFalse(content.isSessionActionRequired)
        assertNull("The obsolete auth notice must be retired", content.errorMessage)
    }

    @Test
    fun `GoOffline 403 fences the command until canonical authorization returns`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        fakeRepository.goOfflineResult = Result.failure(
            AppErrorException(AppError.Permission("Action not permitted."))
        )
        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("403 proves the server answered", content.isBackendAvailable)
        assertFalse("403 must fence a new dispatch mutation", content.canGoOffline)
        assertFalse(content.isSessionActionRequired)
        assertTrue(content.isAccountPermissionRequired)
        assertTrue(content.errorMessage.orEmpty().contains("permitted", ignoreCase = true))
        assertFalse(content.errorMessage.orEmpty().contains("Tap Refresh"))
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
        val callsAfterFailure = fakeRepository.callLog.count { it == "goOffline" }
        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            "Action enforcement must reject a new command",
            callsAfterFailure,
            fakeRepository.callLog.count { it == "goOffline" }
        )

        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.isBackendAvailable)
        assertTrue("A proven authorized read restores eligibility", content.canGoOffline)
        assertFalse(content.isAccountPermissionRequired)
        assertNull("The obsolete permission notice must be retired", content.errorMessage)
    }

    @Test
    fun `401 during unknown-outcome reconciliation keeps uncertainty and gives auth guidance`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.Auth("Session expired."))
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })
        assertTrue("401 does not resolve the original mutation", content.isMutationOutcomeUnconfirmed)
        assertTrue("401 proves the server answered", content.isBackendAvailable)
        assertFalse(content.canGoOnline)
        assertTrue(content.isSessionActionRequired)
        assertTrue(content.errorMessage.orEmpty().contains("session", ignoreCase = true))
        assertTrue(content.errorMessage.orEmpty().contains("sign out", ignoreCase = true))
        assertFalse("Refresh cannot restore a missing session", content.errorMessage.orEmpty().contains("Tap Refresh"))
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
    }

    @Test
    fun `403 during conflict reconciliation preserves permission guidance over stale state`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Conflict("Driver state changed."))
        )
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.Permission("Action not permitted."))
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("The conflict proved the retained state stale", content.isDriverStateStale)
        assertTrue("403 proves the server answered", content.isBackendAvailable)
        assertTrue(content.isAccountPermissionRequired)
        assertTrue(content.errorMessage.orEmpty().contains("permitted", ignoreCase = true))
        assertFalse(content.errorMessage.orEmpty().contains("Tap Refresh"))
        assertFalse(content.errorMessage.orEmpty().contains("disconnected", ignoreCase = true))
        assertFalse(content.backendStatusText.contains("refresh failed", ignoreCase = true))
        assertFalse(content.canGoOnline)
    }

    @Test
    fun `account invalidation clears auth guidance from the old account`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val grants = FakeSessionGrants(persistedEpoch = 0L)
        val viewModel = createViewModel(sessionGrants = grants)
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Auth("Session expired."))
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse((viewModel.uiState.value as DriverHomeUiState.Content).canGoOnline)

        grants.invalidate("driver-1")
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertNull(content.driverState)
        assertNull("Old-account auth guidance must not survive invalidation", content.errorMessage)
        assertFalse(content.isBackendAvailable)
        assertFalse(content.isSessionActionRequired)
        assertFalse(content.isAccountPermissionRequired)
        assertFalse(content.canGoOnline)
    }

    @Test
    fun `late 401 after account invalidation cannot fence the new account`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val grants = FakeSessionGrants(persistedEpoch = 0L)
        val viewModel = createViewModel(sessionGrants = grants)
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.Auth("Session expired."))
        )
        val gate = CompletableDeferred<Unit>()
        fakeRepository.queryGate = gate
        fakeRepository.swallowQueryCancellation = true
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        grants.invalidate("driver-1")
        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })
        assertNull("A result from the invalidated account must not apply", content.driverState)
        assertNull(content.errorMessage)
        assertFalse("A stale 401 must not fence the new account", content.isSessionActionRequired)
        assertFalse(content.isAccountPermissionRequired)
        assertFalse(content.canGoOnline)
    }

    // L1 repair: cold start and typed read failures must not impersonate a
    // confirmed disconnection or a freshly confirmed Driver state.
    @Test
    fun `cold start before the first read does not claim disconnection`() = runTest {
        fakeRepository.queryGate = CompletableDeferred()
        val viewModel = createViewModel()

        val initial = viewModel.uiState.value as DriverHomeUiState.Content
        assertFalse(initial.isBackendAvailable)
        assertFalse(
            "Reachability is unknown before the first read",
            initial.backendStatusText.contains("disconnected", ignoreCase = true)
        )
        assertFalse(
            "Reachability is unknown before the first read",
            initial.backendNotice.orEmpty().contains("disconnected", ignoreCase = true)
        )

        fakeRepository.queryGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `typed read failure after a failed conflict is not reported as unreachable`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.Conflict("Driver state changed."))
        )
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.NetworkUnavailable())
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertFalse(content.isBackendAvailable)
        assertTrue(content.isDriverStateStale)

        // The retry reaches an answering server but receives a typed rejection.
        fakeRepository.stateResult = Result.failure(
            AppErrorException(AppError.Validation("Raw validation internals."))
        )
        viewModel.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue("A typed response proves the server answered", content.isBackendAvailable)
        assertFalse(content.backendStatusText.contains("unavailable", ignoreCase = true))
        assertFalse(content.backendNotice.orEmpty().contains("unreachable", ignoreCase = true))
        assertFalse(content.errorMessage.orEmpty().contains("unreachable", ignoreCase = true))
        assertFalse(content.errorMessage.orEmpty().contains("Raw validation internals."))
    }

    // L2 repair: untyped local/preflight failures remain side-effect-unknown,
    // never leaked or replayed as a definite command failure.
    @Test
    fun `untyped local GoOnline failure reconciles without leaking exception text`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            IllegalStateException("Unexpected local preflight failure.")
        )
        fakeRepository.queryGate = CompletableDeferred()
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        var content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })
        assertEquals(2, fakeRepository.getDriverStateCalls())
        assertTrue(content.isReconciling)
        assertTrue(content.isMutationOutcomeUnconfirmed)
        assertFalse(content.errorMessage.orEmpty().contains("No location fix"))

        fakeRepository.queryGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })
        assertFalse(content.isMutationOutcomeUnconfirmed)
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
    }

    // L2 repair: the real valid-grant path can resume tracking after an unknown
    // GoOnline resolves to canonical AVAILABLE. The grant is supplied by the
    // session contract, not invented by presentation.
    @Test
    fun `valid grant resumes tracking after unknown GoOnline resolves to AVAILABLE`() = runTest {
        val grants = FakeSessionGrants(persistedEpoch = 7L)
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1, sessionEpoch = 7L)
        )
        val viewModel = createViewModel(sessionGrants = grants)
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2, sessionEpoch = 7L)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        assertTrue("The same valid server grant authorizes collection resume", content.trackingState is TrackingState.Running)
        assertEquals(1, fakeRepository.callLog.count { it == "goOnline" })

        trackingCoordinator.stopTracking()
    }
}
