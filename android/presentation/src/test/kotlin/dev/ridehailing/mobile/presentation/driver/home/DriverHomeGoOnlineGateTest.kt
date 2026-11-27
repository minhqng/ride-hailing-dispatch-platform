package dev.ridehailing.mobile.presentation.driver.home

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
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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

/**
 * Production-facing GoOnline gate proofs.
 *
 * The device failure was a dead orange button: permission/location-service
 * state had never been synced, so [DriverHomeUiState.Content.canGoOnline] was
 * false and the tap did nothing. These tests pin the single blocker
 * projection, the concrete reason for every blocked tap, and the retry path
 * for a missing/stale device fix.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverHomeGoOnlineGateTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeDriverRepository : DriverRepository {
        var stateResult: Result<DriverState> = Result.failure(IllegalStateException("No state"))
        var goOnlineResult: Result<DriverState> = Result.failure(IllegalStateException("No online"))
        var goOnlineCalls = 0
        var goOnlineGate: CompletableDeferred<Unit>? = null

        override suspend fun getDriverState(): Result<DriverState> = stateResult

        override suspend fun goOnline(): Result<DriverState> {
            goOnlineCalls++
            goOnlineGate?.await()
            return goOnlineResult
        }

        override suspend fun goOffline(): Result<DriverState> =
            Result.failure(IllegalStateException("No offline"))
    }

    private class FakeUploader : DriverLocationUploader {
        private val state = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = state.asStateFlow()
        override fun enqueueSample(sample: LocationSample): Boolean = true
        override fun clearSamples() = Unit
    }

    private class FakeSource : DriverLocationSource {
        private val samples = MutableSharedFlow<LocationSample>()
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> =
            samples.asSharedFlow()
    }

    private lateinit var repository: FakeDriverRepository
    private lateinit var trackingCoordinator: DriverTrackingCoordinator
    private lateinit var permissionCoordinator: PermissionCoordinator

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakeDriverRepository()
        trackingCoordinator = DriverTrackingCoordinator(FakeSource())
        permissionCoordinator = PermissionCoordinator()
    }

    @After
    fun tearDown() {
        trackingCoordinator.stopTracking()
        Dispatchers.resetMain()
    }

    private fun offlineState() = DriverState(
        driverId = "driver-1",
        status = DriverStatus.OFFLINE,
        version = 1
    )

    private fun availableState() = DriverState(
        driverId = "driver-1",
        status = DriverStatus.AVAILABLE,
        version = 2
    )

    private fun createViewModel(): DriverHomeViewModel = DriverHomeViewModel(
        driverRepository = repository,
        driverLocationUploader = FakeUploader(),
        trackingCoordinator = trackingCoordinator,
        permissionCoordinator = permissionCoordinator
    )

    private fun content(viewModel: DriverHomeViewModel) =
        viewModel.uiState.value as DriverHomeUiState.Content

    private fun grantPrerequisites(viewModel: DriverHomeViewModel) {
        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()
    }

    // 1. Blocker projection names every missing prerequisite distinctly.
    @Test
    fun `gate reports the exact missing prerequisite`() {
        val offline = offlineState()
        val base = DriverHomeUiState.Content(
            driverState = offline,
            isBackendAvailable = true,
            permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
            locationServiceState = LocationServiceState.Enabled
        )
        assertEquals(GoOnlineBlocker.NONE, base.goOnlineBlocker)
        assertTrue(base.canGoOnline)

        assertEquals(
            GoOnlineBlocker.BACKEND_UNAVAILABLE,
            base.copy(isBackendAvailable = false).goOnlineBlocker
        )
        assertEquals(
            GoOnlineBlocker.UNKNOWN_STATE,
            base.copy(driverState = null).goOnlineBlocker
        )
        assertEquals(
            GoOnlineBlocker.PERMISSION_MISSING,
            base.copy(permissionState = PermissionState.NotDetermined).goOnlineBlocker
        )
        assertEquals(
            GoOnlineBlocker.LOCATION_SERVICES_DISABLED,
            base.copy(locationServiceState = LocationServiceState.Disabled).goOnlineBlocker
        )
        assertEquals(
            GoOnlineBlocker.STALE_STATE,
            base.copy(isDriverStateStale = true).goOnlineBlocker
        )
        assertEquals(
            GoOnlineBlocker.CHECKING,
            base.copy(isReconciling = true).goOnlineBlocker
        )
        assertEquals(
            GoOnlineBlocker.PROCESSING,
            base.copy(isMutatingState = true).goOnlineBlocker
        )
        assertFalse(base.copy(permissionState = PermissionState.Denied).canGoOnline)
    }

    // 2. A blocked tap never silently returns: the ViewModel states the real
    // reason and never issues a dispatch command.
    @Test
    fun `missing permission tap surfaces the permission reason without a command`() = runTest {
        repository.stateResult = Result.success(offlineState())
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val blocked = content(viewModel)
        assertEquals(0, repository.goOnlineCalls)
        assertTrue(blocked.errorMessage.orEmpty().contains("quyền vị trí"))
        assertFalse(blocked.canGoOnline)
    }

    @Test
    fun `missing location services tap surfaces the location reason without a command`() = runTest {
        repository.stateResult = Result.success(offlineState())
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val blocked = content(viewModel)
        assertEquals(0, repository.goOnlineCalls)
        assertTrue(blocked.errorMessage.orEmpty().contains("vị trí"))
        assertFalse(blocked.canGoOnline)
    }

    @Test
    fun `unreachable dispatch tap surfaces retry guidance without a command`() = runTest {
        repository.stateResult = Result.failure(IllegalStateException("offline"))
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPrerequisites(viewModel)

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val blocked = content(viewModel)
        assertEquals(0, repository.goOnlineCalls)
        assertTrue(blocked.errorMessage.orEmpty().contains("điều phối"))
        assertFalse(blocked.canGoOnline)
    }

    // 3. Reachable OFFLINE tap shows loading, then the authoritative AVAILABLE
    // transition, and starts tracking only after the backend confirms.
    @Test
    fun `reachable offline tap shows loading then available`() = runTest {
        repository.stateResult = Result.success(offlineState())
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPrerequisites(viewModel)
        assertTrue(content(viewModel).canGoOnline)

        repository.goOnlineGate = CompletableDeferred()
        repository.goOnlineResult = Result.success(availableState())
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.runCurrent()

        val loading = content(viewModel)
        assertEquals(GoOnlineBlocker.PROCESSING, loading.goOnlineBlocker)
        assertTrue(loading.isMutatingState)
        assertFalse(loading.canGoOnline)
        assertEquals(1, repository.goOnlineCalls)

        repository.goOnlineGate!!.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val online = content(viewModel)
        assertEquals(DriverStatus.AVAILABLE, online.driverState?.status)
        assertEquals(GoOnlineBlocker.NOT_OFFLINE, online.goOnlineBlocker)
        assertTrue(online.canGoOffline)
        assertTrue(online.trackingState is TrackingState.Running)
        assertNull(online.errorMessage)
    }

    // 4. A missing/stale fix is a local pre-command failure. It must expose a
    // retryable location error, never an unconfirmed-mutation fence, and a
    // second tap must be able to issue the command.
    @Test
    fun `location timeout is retryable and never fenced as unknown outcome`() = runTest {
        repository.stateResult = Result.success(offlineState())
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        grantPrerequisites(viewModel)

        repository.goOnlineResult = Result.failure(
            IllegalStateException("No location fix is available; cannot authorize GoOnline.")
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val retryable = content(viewModel)
        assertEquals(DriverStatus.OFFLINE, retryable.driverState?.status)
        assertEquals(1, repository.goOnlineCalls)
        assertFalse(retryable.isReconciling)
        assertFalse(retryable.isMutationOutcomeUnconfirmed)
        assertFalse(retryable.isMutatingState)
        assertTrue(retryable.isBackendAvailable)
        assertTrue(retryable.errorMessage.orEmpty().contains("GPS"))
        assertTrue("A local fix failure must remain retryable", retryable.canGoOnline)
        assertEquals(TrackingState.Stopped, retryable.trackingState)

        repository.goOnlineResult = Result.success(availableState())
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val recovered = content(viewModel)
        assertEquals(2, repository.goOnlineCalls)
        assertEquals(DriverStatus.AVAILABLE, recovered.driverState?.status)
        assertTrue(recovered.trackingState is TrackingState.Running)
    }
}
