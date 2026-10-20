package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Production permission/location-services boundary regressions (P1).
 *
 * These tests drive the actual host↔ViewModel boundary actions —
 * [DriverHomeUiAction.SyncPermissionState] (resume/settings-return
 * re-observation) and [DriverHomeUiAction.UpdateLocationServiceState] —
 * against a real [DriverHomeViewModel] with real coordinators, not a
 * coordinator pre-initialized to Granted.
 *
 * Every Sync-based test fails on pre-repair code (the action does not
 * exist there), proving the production wiring gap is closed here rather
 * than in a fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverProductionPermissionBoundaryTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeDriverRepository : DriverRepository {
        var stateResult: Result<DriverState> = Result.failure(IllegalStateException("No state set"))
        var goOnlineResult: Result<DriverState> = Result.failure(IllegalStateException("Online unavailable"))
        var goOfflineResult: Result<DriverState> = Result.failure(IllegalStateException("Offline unavailable"))

        override suspend fun getDriverState(): Result<DriverState> = stateResult
        override suspend fun goOnline(): Result<DriverState> = goOnlineResult
        override suspend fun goOffline(): Result<DriverState> = goOfflineResult
    }

    private class FakeDriverLocationUploader : DriverLocationUploader {
        private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()
        override fun enqueueSample(sample: LocationSample): Boolean = true
        override fun clearSamples() = Unit
    }

    private class FakeDriverLocationSource : DriverLocationSource {
        val sampleFlow = MutableSharedFlow<LocationSample>()
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> =
            sampleFlow.asSharedFlow()
    }

    private lateinit var fakeRepository: FakeDriverRepository
    private lateinit var trackingCoordinator: DriverTrackingCoordinator
    private lateinit var permissionCoordinator: PermissionCoordinator

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeRepository = FakeDriverRepository()
        trackingCoordinator = DriverTrackingCoordinator(FakeDriverLocationSource())
        permissionCoordinator = PermissionCoordinator()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): DriverHomeViewModel {
        return DriverHomeViewModel(
            driverRepository = fakeRepository,
            driverLocationUploader = FakeDriverLocationUploader(),
            trackingCoordinator = trackingCoordinator,
            permissionCoordinator = permissionCoordinator
        )
    }

    private fun offlineKnown(): DriverHomeViewModel {
        fakeRepository.stateResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.OFFLINE, version = 1)
        )
        return createViewModel()
    }

    private fun contentOf(viewModel: DriverHomeViewModel): DriverHomeUiState.Content {
        return viewModel.uiState.value as DriverHomeUiState.Content
    }

    // 1. Precise OS grant + enabled services unlock GoOnline on OFFLINE.
    @Test
    fun `synced precise grant with enabled services unlocks GoOnline`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        val content = contentOf(viewModel)
        assertEquals(
            PermissionState.Granted(LocationPrecision.PRECISE),
            content.permissionState
        )
        assertTrue("Synced precise grant + enabled services must unlock GoOnline", content.canGoOnline)
    }

    // 2. Approximate-only grant also unlocks GoOnline (degraded, not denied).
    @Test
    fun `synced approximate grant with enabled services unlocks GoOnline`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = false,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        val content = contentOf(viewModel)
        assertEquals(
            PermissionState.Granted(LocationPrecision.APPROXIMATE),
            content.permissionState
        )
        assertTrue("Approximate grant must not block GoOnline", content.canGoOnline)
    }

    // 3. Fresh install that never prompted stays NotDetermined (not PermanentlyDenied).
    @Test
    fun `sync without prior request preserves NotDetermined`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = false,
                fineGranted = false,
                shouldShowRationale = false
            )
        )
        testDispatcher.scheduler.advanceUntilIdle()

        val content = contentOf(viewModel)
        assertEquals(
            "Resume sync must use checkPermission semantics, never invent a request",
            PermissionState.NotDetermined,
            content.permissionState
        )
        assertFalse(content.canGoOnline)
    }

    // 4. OS dialog denial keeps GoOnline unavailable even with services enabled.
    @Test
    fun `denied permission keeps GoOnline unavailable with services enabled`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.RequestPermission)
        viewModel.onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = false,
                fineGranted = false,
                shouldShowRationale = true
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        val content = contentOf(viewModel)
        assertEquals(PermissionState.Denied, content.permissionState)
        assertFalse("Denied permission must block GoOnline", content.canGoOnline)
    }

    // 5. Permanently denied (no rationale) keeps GoOnline unavailable; settings is the only path.
    @Test
    fun `permanently denied permission keeps GoOnline unavailable`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.RequestPermission)
        viewModel.onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = false,
                fineGranted = false,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        val content = contentOf(viewModel)
        assertEquals(PermissionState.PermanentlyDenied, content.permissionState)
        assertFalse("Permanently denied permission must block GoOnline without a request loop", content.canGoOnline)
    }

    // 6. The Grant tap alone never fabricates a grant (no fake success).
    @Test
    fun `requestPermission alone never fabricates Granted`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.RequestPermission)
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        val content = contentOf(viewModel)
        assertEquals(
            "Tapping Grant without an OS result must not invent permission",
            PermissionState.NotDetermined,
            content.permissionState
        )
        assertFalse(content.canGoOnline)
    }

    // 7. Granted + Disabled services cannot GoOnline (permission ≠ services toggle).
    @Test
    fun `granted permission with disabled services keeps GoOnline unavailable`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        testDispatcher.scheduler.advanceUntilIdle()

        val content = contentOf(viewModel)
        assertTrue(content.permissionState is PermissionState.Granted)
        assertFalse("Disabled Location Services must block GoOnline despite granted permission", content.canGoOnline)
    }

    // 8. Revocation while tracking stops collection through the sync path.
    @Test
    fun `revoked permission while tracking stops collection`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "Precondition: tracking must be Running before revocation",
            contentOf(viewModel).trackingState is TrackingState.Running
        )

        // OS revokes permission while the app runs; resume re-sync observes it.
        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = false,
                fineGranted = false,
                shouldShowRationale = true
            )
        )
        testDispatcher.scheduler.advanceUntilIdle()

        val content = contentOf(viewModel)
        assertEquals(TrackingState.Stopped, content.trackingState)
        // Authoritative AVAILABLE is never rolled back locally by a platform loss.
        assertEquals(DriverStatus.AVAILABLE, content.driverState?.status)
    }

    // 9. Disabled services while tracking stops collection; no new samples authorized.
    @Test
    fun `disabled services while tracking stops collection`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        fakeRepository.goOnlineResult = Result.success(
            DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = 2)
        )
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            "Precondition: tracking must be Running before services loss",
            contentOf(viewModel).trackingState is TrackingState.Running
        )

        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = false))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(TrackingState.Stopped, contentOf(viewModel).trackingState)
    }

    // 10. Return-from-settings grant after denial unlocks GoOnline (recoverable denial).
    @Test
    fun `settings grant after denial recovers GoOnline eligibility`() = runTest {
        val viewModel = offlineKnown()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(DriverHomeUiAction.RequestPermission)
        viewModel.onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = false,
                fineGranted = false,
                shouldShowRationale = true
            )
        )
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(contentOf(viewModel).canGoOnline)

        // User grants in Settings; resume re-sync observes the real OS state.
        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(
            "Settings grant observed on resume must recover GoOnline eligibility",
            contentOf(viewModel).canGoOnline
        )
    }
}
