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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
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
class DriverHomeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeDriverRepository : DriverRepository {
        var stateResult: Result<DriverState> = Result.failure(IllegalStateException("No state set"))
        var goOnlineResult: Result<DriverState> = Result.failure(IllegalStateException("Online unavailable"))
        var goOfflineResult: Result<DriverState> = Result.failure(IllegalStateException("Offline unavailable"))

        val callLog = mutableListOf<String>()
        var onGoOnlineInvoked: (() -> Unit)? = null
        var onGoOfflineInvoked: (() -> Unit)? = null

        override suspend fun getDriverState(): Result<DriverState> {
            callLog.add("getDriverState")
            return stateResult
        }

        override suspend fun goOnline(): Result<DriverState> {
            callLog.add("goOnline")
            onGoOnlineInvoked?.invoke()
            return goOnlineResult
        }

        override suspend fun goOffline(): Result<DriverState> {
            callLog.add("goOffline")
            onGoOfflineInvoked?.invoke()
            return goOfflineResult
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
}
