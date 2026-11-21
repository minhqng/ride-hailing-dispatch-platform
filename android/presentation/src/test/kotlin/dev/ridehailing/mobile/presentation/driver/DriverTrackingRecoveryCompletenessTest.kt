package dev.ridehailing.mobile.presentation.driver

import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
 * Executable evidence for the D-W13-11 slice of docs/05D §14: the complete
 * background-restriction recovery chain on the REAL DriverHomeViewModel and
 * real DriverTrackingCoordinator.
 *
 * Proven here against production presentation logic only (no FGS, no OS):
 *   restriction/rotation detection
 *     → TrackingState.RecoveryRequired (collector job cancelled, generation bumped)
 *     → user-visible interrupted tracking state with an explicit recovery action
 *     → canonical recheck through the driver repository
 *     → recovery cleared only from a server-confirmed, durably adopted grant
 *     → tracking resumes only when status, grant, permission and location
 *       prerequisites are re-established, on a fresh capture session.
 *
 * The foreground-service legality of the same chain (RecoveryRequired must
 * stop, never start, the service) is proven separately by ForegroundTrackingActionTest
 * against RideHailingNavHost's mapping. This is a deterministic local proof;
 * it is not an authenticated backend E2E.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverTrackingRecoveryCompletenessTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeDriverRepository : DriverRepository {
        var stateResult: Result<DriverState> = Result.failure(IllegalStateException("No state set"))
        var recoveryResult: Result<DriverState> = Result.failure(IllegalStateException("Recovery unavailable"))

        val callLog = mutableListOf<String>()

        override suspend fun getDriverState(): Result<DriverState> {
            callLog.add("getDriverState")
            return stateResult
        }

        override suspend fun goOnline(): Result<DriverState> {
            callLog.add("goOnline")
            return Result.failure(UnsupportedOperationException("Recovery flow never mutates"))
        }

        override suspend fun goOffline(): Result<DriverState> {
            callLog.add("goOffline")
            return Result.failure(UnsupportedOperationException("Recovery flow never mutates"))
        }

        override suspend fun recoverSession(): Result<DriverState> {
            callLog.add("recoverSession")
            return recoveryResult
        }
    }

    private class FakeDriverLocationUploader : DriverLocationUploader {
        private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()
        val enqueuedSamples = mutableListOf<LocationSample>()

        override fun enqueueSample(sample: LocationSample): Boolean {
            enqueuedSamples.add(sample)
            return true
        }

        override fun clearSamples() {
            enqueuedSamples.clear()
        }
    }

    private class FakeDriverLocationSource : DriverLocationSource {
        val sampleFlow = MutableSharedFlow<LocationSample>()

        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = sampleFlow
    }

    /** Session grants whose durably adopted epoch can rotate exactly like the store. */
    private class FakeSessionGrants(initialPersistedEpoch: Long?) : DriverSessionGrants {
        var persisted: Long? = initialPersistedEpoch

        override suspend fun persistedSessionEpoch(): Long? = persisted

        override suspend fun isCurrentGrantAuthorized(state: DriverState): Boolean =
            persisted != null && state.sessionEpoch == persisted

        override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
    }

    private lateinit var fakeRepository: FakeDriverRepository
    private lateinit var fakeUploader: FakeDriverLocationUploader
    private lateinit var fakeLocationSource: FakeDriverLocationSource
    private lateinit var fakeGrants: FakeSessionGrants
    private lateinit var trackingCoordinator: DriverTrackingCoordinator

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeRepository = FakeDriverRepository()
        fakeUploader = FakeDriverLocationUploader()
        fakeLocationSource = FakeDriverLocationSource()
        fakeGrants = FakeSessionGrants(initialPersistedEpoch = 1L)
        trackingCoordinator = DriverTrackingCoordinator(fakeLocationSource, uploader = fakeUploader)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): DriverHomeViewModel = DriverHomeViewModel(
        driverRepository = fakeRepository,
        driverLocationUploader = fakeUploader,
        trackingCoordinator = trackingCoordinator,
        permissionCoordinator = PermissionCoordinator(),
        sessionGrants = fakeGrants,
        authRepository = null
    )

    private fun DriverHomeViewModel.grantPermissionsAndEnableLocation() {
        onAction(DriverHomeUiAction.UpdatePermissionResult(
            coarseGranted = true,
            fineGranted = true,
            shouldShowRationale = false
        ))
        onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
    }

    private fun rotatedState(version: Int, epoch: Long): DriverState = DriverState(
        driverId = "driver-1",
        status = DriverStatus.RESERVED,
        version = version,
        currentTripId = "trip-1",
        currentReservationId = "reservation-1",
        sessionEpoch = epoch
    )

    @Test
    fun `rotated grant while running interrupts capture and never resumes on its own`() = runTest {
        fakeRepository.stateResult = Result.success(rotatedState(version = 7, epoch = 1L))
        val viewModel = createViewModel()
        testDispatcher.scheduler.runCurrent()
        viewModel.grantPermissionsAndEnableLocation()
        advanceUntilIdle()
        val tracked = trackingCoordinator.trackingState.value
        assertTrue(
            "Setup: tracking must be Running for the rotated-grant scenario; got $tracked",
            tracked is TrackingState.Running)

        // Server-side grant rotation: the next canonical read carries a new epoch.
        fakeRepository.stateResult = Result.success(rotatedState(version = 8, epoch = 2L))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        advanceUntilIdle()

        val interrupted = trackingCoordinator.trackingState.value
        assertTrue(
            "Rotated grant must interrupt tracking with RecoveryRequired; got $interrupted",
            interrupted is TrackingState.RecoveryRequired)
        assertTrue(
            "Recovery-required reason must name the rotation",
            (interrupted as TrackingState.RecoveryRequired).reason.contains("rotated", ignoreCase = true))

        // The interrupted state is user-visible data with an explicit action path.
        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.trackingState is TrackingState.RecoveryRequired)
        assertTrue(content.canRecoverSession)

        // The interrupted collector no longer captures: a sample emission after
        // the rotation reaches no uploader.
        fakeLocationSource.sampleFlow.emit(sample())
        advanceUntilIdle()
        assertEquals(0, fakeUploader.enqueuedSamples.size)

        // No business mutation may ride on recovery-required.
        assertFalse(fakeRepository.callLog.contains("goOnline"))
        assertFalse(fakeRepository.callLog.contains("goOffline"))

        // Prerequisites stay satisfied, yet tracking must NOT resume on its
        // own: only the explicit recovery path may unlock capture.
        fakeRepository.stateResult = Result.success(rotatedState(version = 8, epoch = 2L))
        viewModel.onForegroundResumed()
        advanceUntilIdle()
        assertTrue(
            "Foreground resume must not silently restart interrupted tracking; got ${trackingCoordinator.trackingState.value}",
            trackingCoordinator.trackingState.value is TrackingState.RecoveryRequired)
        assertEquals(0, fakeUploader.enqueuedSamples.size)
    }

    @Test
    fun `explicit recovery with adopted grant rechecks canonically and resumes legally`() = runTest {
        fakeRepository.stateResult = Result.success(rotatedState(version = 7, epoch = 1L))
        val viewModel = createViewModel()
        testDispatcher.scheduler.runCurrent()
        viewModel.grantPermissionsAndEnableLocation()
        advanceUntilIdle()
        val trackedBefore = trackingCoordinator.trackingState.value
        assertTrue(trackedBefore is TrackingState.Running)

        fakeRepository.stateResult = Result.success(rotatedState(version = 8, epoch = 2L))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.RecoveryRequired)

        // Recovery confirms: the server adopts the new grant durably and the
        // canonical read reflects the rotated state.
        fakeGrants.persisted = 2L
        fakeRepository.recoveryResult = Result.success(rotatedState(version = 9, epoch = 2L))
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        advanceUntilIdle()

        val resumed = trackingCoordinator.trackingState.value
        assertTrue(
            "Confirmed recovery must clear the recovery lock and resume tracking; got $resumed",
            resumed is TrackingState.Running)
        assertTrue(
            "A resumed capture must own a fresh session, never the interrupted one",
            (resumed as TrackingState.Running).sessionId !=
                (trackedBefore as TrackingState.Running).sessionId)

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.trackingState is TrackingState.Running)
        assertFalse(content.isMutatingState)

        // The resumed collector owns fresh capture: samples flow again.
        fakeLocationSource.sampleFlow.emit(sample())
        advanceUntilIdle()
        assertEquals(1, fakeUploader.enqueuedSamples.size)

        // Recovery used the canonical recheck path, never a business mutation.
        assertTrue(fakeRepository.callLog.contains("recoverSession"))
        assertFalse(fakeRepository.callLog.contains("goOnline"))
        assertFalse(fakeRepository.callLog.contains("goOffline"))
    }

    @Test
    fun `unconfirmed recovery keeps tracking interrupted and fails closed`() = runTest {
        fakeRepository.stateResult = Result.success(rotatedState(version = 7, epoch = 1L))
        val viewModel = createViewModel()
        testDispatcher.scheduler.runCurrent()
        viewModel.grantPermissionsAndEnableLocation()
        advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.Running)

        fakeRepository.stateResult = Result.success(rotatedState(version = 8, epoch = 2L))
        viewModel.onAction(DriverHomeUiAction.Refresh)
        advanceUntilIdle()
        assertTrue(trackingCoordinator.trackingState.value is TrackingState.RecoveryRequired)

        // The recovery command fails AND the post-failure canonical
        // confirmation read fails too: no server-confirmed state exists, so
        // the recovery lock must survive and capture must stay refused.
        fakeRepository.recoveryResult = Result.failure(IllegalStateException("Recovery unavailable"))
        fakeRepository.stateResult = Result.failure(IllegalStateException("Backend unreachable"))
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        advanceUntilIdle()

        val tracked = trackingCoordinator.trackingState.value
        assertTrue(
            "An unconfirmed recovery must keep the recovery lock; got $tracked",
            tracked is TrackingState.RecoveryRequired)
        assertTrue(
            (tracked as TrackingState.RecoveryRequired).reason.contains("not confirmed", ignoreCase = true))

        fakeLocationSource.sampleFlow.emit(sample())
        advanceUntilIdle()
        assertEquals(0, fakeUploader.enqueuedSamples.size)
        assertFalse(fakeRepository.callLog.contains("goOnline"))
        assertFalse(fakeRepository.callLog.contains("goOffline"))

        val content = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(content.trackingState is TrackingState.RecoveryRequired)
        assertTrue(content.errorMessage != null)
    }

    private fun sample(): LocationSample = LocationSample(
        messageId = "sample-rota-1",
        deviceSessionId = "device-session-rota-1",
        sequenceNo = 1L,
        latitude = 10.772,
        longitude = 106.698,
        capturedAt = 1_700_000_000_000L
    )
}
