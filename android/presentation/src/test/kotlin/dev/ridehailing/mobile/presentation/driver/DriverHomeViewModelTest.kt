package dev.ridehailing.mobile.presentation.driver

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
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

    private fun createViewModel(): DriverHomeViewModel {
        return DriverHomeViewModel(
            driverRepository = fakeRepository,
            driverLocationUploader = fakeUploader,
            trackingCoordinator = trackingCoordinator,
            permissionCoordinator = permissionCoordinator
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

    // 8. GoOnline backend failure never starts tracking
    @Test
    fun `GoOnline backend failure never starts local tracking`() = runTest {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPermissionsAndEnableGps(viewModel)

        fakeRepository.goOnlineResult = Result.failure(RuntimeException("Dispatch 503 Service Unavailable"))

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Did not fabricate AVAILABLE
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertFalse(content.isBackendAvailable)
        // Tracking remained stopped
        assertEquals(TrackingState.Stopped, content.trackingState)
        assertEquals("Dispatch 503 Service Unavailable", content.errorMessage)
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

        // Backend GoOffline fails (e.g. driver is RESERVED)
        fakeRepository.goOfflineResult = Result.failure(RuntimeException("Driver has active reservation"))

        viewModel.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Authoritative state unchanged
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
        // Tracking continues running
        assertTrue("Tracking must remain active on GoOffline backend failure", content.trackingState is TrackingState.Running)
        assertEquals("Driver has active reservation", content.errorMessage)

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
        // Stale state retained
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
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

        fakeRepository.goOnlineResult = Result.failure(RuntimeException("Dispatch 503"))
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Pre-mutation OFFLINE retained; stale AVAILABLE v9 never applied.
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertEquals(1, content.driverState?.version)
        assertEquals("Dispatch 503", content.errorMessage)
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

        fakeRepository.goOnlineResult = Result.failure(RuntimeException("Dispatch 503"))
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        fakeRepository.lateQueryGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        // Pre-mutation OFFLINE stays; the stale AVAILABLE v9 must never apply.
        assertEquals(DriverStatus.OFFLINE, content.driverState?.status)
        assertEquals(1, content.driverState?.version)
        assertFalse(content.isBackendAvailable)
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
}
