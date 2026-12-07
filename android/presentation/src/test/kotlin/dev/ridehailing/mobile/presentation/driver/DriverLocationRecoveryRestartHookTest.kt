package dev.ridehailing.mobile.presentation.driver

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The session-recovery success hook, on the real [DriverHomeViewModel] and the
 * real [DriverTrackingCoordinator].
 *
 * The lifecycle store is process-wide while `_isMutatingState` is per
 * ViewModel, so a recovery started by one Driver Home instance can adopt a new
 * grant while a *different* owner of the retained coordinator has re-armed
 * capture inside the same window. That collector pins the generation observed
 * before adoption, and adoption advances it — the store's deliberate fence.
 * The recovering ViewModel is the only party that knows adoption happened, so
 * it must re-arm capture; otherwise capture keeps reporting Running while every
 * fix is dropped (zero `POST /driver/location`) until the Driver goes offline.
 *
 * This test drives that exact ordering with the real components and a source
 * that reproduces the fence; it is a deterministic local proof, not a device
 * measurement.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverLocationRecoveryRestartHookTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeDriverRepository : DriverRepository {
        var stateResult: Result<DriverState> = Result.failure(IllegalStateException("No state set"))
        var recoveryResult: Result<DriverState> = Result.failure(IllegalStateException("Recovery unavailable"))
        var duringRecovery: (suspend () -> Unit)? = null

        override suspend fun getDriverState(): Result<DriverState> = stateResult

        override suspend fun goOnline(): Result<DriverState> =
            Result.failure(UnsupportedOperationException("Recovery flow never mutates"))

        override suspend fun goOffline(): Result<DriverState> =
            Result.failure(UnsupportedOperationException("Recovery flow never mutates"))

        override suspend fun recoverSession(): Result<DriverState> {
            duringRecovery?.invoke()
            return recoveryResult
        }
    }

    private class RecordingUploader : DriverLocationUploader {
        private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()
        val enqueued = mutableListOf<LocationSample>()

        override fun enqueueSample(sample: LocationSample): Boolean {
            enqueued += sample
            _uploadState.value = LocationUploadState.Buffering(enqueued.size)
            return true
        }

        override fun clearSamples() {
            enqueued.clear()
            _uploadState.value = LocationUploadState.Idle
        }
    }

    /** Pins the generation at collector start and drops fixes once it moves. */
    private class GenerationGatedSource(private val lifecycleGeneration: () -> Long) : DriverLocationSource {
        val fixes = MutableSharedFlow<LocationSample>(extraBufferCapacity = 32)
        var subscriptions = 0
            private set

        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = flow {
            subscriptions++
            val pinnedGeneration = lifecycleGeneration()
            fixes.collect { fix -> if (lifecycleGeneration() == pinnedGeneration) emit(fix) }
        }
    }

    private class FakeSessionGrants(initialEpoch: Long?, initialSessionId: String) : DriverSessionGrants {
        var epoch: Long? = initialEpoch
        var sessionId: String? = initialSessionId

        override suspend fun persistedSessionEpoch(): Long? = epoch
        override suspend fun persistedSessionId(): String? = sessionId
        override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
        override suspend fun isCurrentGrantAuthorized(state: DriverState): Boolean =
            epoch != null && state.sessionEpoch == epoch
    }

    private lateinit var repository: FakeDriverRepository
    private lateinit var uploader: RecordingUploader
    private lateinit var source: GenerationGatedSource
    private lateinit var grants: FakeSessionGrants
    private lateinit var coordinator: DriverTrackingCoordinator
    private var lifecycleGeneration = 1L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakeDriverRepository()
        uploader = RecordingUploader()
        source = GenerationGatedSource { lifecycleGeneration }
        grants = FakeSessionGrants(initialEpoch = 1L, initialSessionId = "session-1")
        coordinator = DriverTrackingCoordinator(source, uploader = uploader)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): DriverHomeViewModel = DriverHomeViewModel(
        driverRepository = repository,
        driverLocationUploader = uploader,
        trackingCoordinator = coordinator,
        permissionCoordinator = PermissionCoordinator(),
        sessionGrants = grants,
        authRepository = null
    )

    private fun availableState(version: Int, epoch: Long) =
        DriverState(driverId = "driver-1", status = DriverStatus.AVAILABLE, version = version, sessionEpoch = epoch)

    private fun sample(sequenceNo: Long, epoch: Long, sessionId: String) = LocationSample(
        messageId = "hook-msg-$sequenceNo",
        deviceSessionId = sessionId,
        sequenceNo = sequenceNo,
        latitude = 20.980438 + sequenceNo * 0.0001,
        longitude = 105.787170 + sequenceNo * 0.0001,
        capturedAt = 1_700_000_000_000L + sequenceNo * 15_000L,
        accuracyMeters = 5f,
        sessionEpoch = epoch
    )

    @Test
    fun `recovery that adopts a newer grant re-arms capture and uploads resume`() = runTest {
        repository.stateResult = Result.success(availableState(version = 5, epoch = 1L))
        val viewModel = createViewModel()
        testDispatcher.scheduler.runCurrent()
        viewModel.onAction(
            DriverHomeUiAction.UpdatePermissionResult(coarseGranted = true, fineGranted = true, shouldShowRationale = false)
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        advanceUntilIdle()

        assertTrue(
            "Setup: capture must be running before recovery; got ${coordinator.trackingState.value}",
            coordinator.trackingState.value is TrackingState.Running
        )
        source.fixes.emit(sample(1, epoch = 1, sessionId = "session-1"))
        advanceUntilIdle()
        assertEquals(1, uploader.enqueued.size)
        assertEquals(1, source.subscriptions)

        // Another owner of the retained coordinator re-arms capture inside the
        // recovery window (a second Driver Home instance / the retained
        // tracking session), and only then does recovery adopt the newer grant.
        repository.duringRecovery = {
            coordinator.startTracking(CoroutineScope(testDispatcher), sessionId = "session-1")
            // Let the in-window collector actually subscribe, so it pins the
            // generation that adoption is about to retire.
            testScheduler.advanceUntilIdle()
            lifecycleGeneration = 2L
            grants.epoch = 2L
            grants.sessionId = "session-2"
        }
        repository.recoveryResult = Result.success(availableState(version = 6, epoch = 2L))

        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        advanceUntilIdle()

        val state = coordinator.trackingState.value
        assertTrue("capture must be running after a confirmed recovery; got $state", state is TrackingState.Running)
        assertEquals(
            "the re-armed collector must carry the adopted grant session, never the retired one",
            "session-2",
            (state as TrackingState.Running).sessionId
        )
        assertEquals(
            "the recovery hook must stop the fenced collector and start exactly one new one " +
                "(initial + in-window re-arm + restart)",
            3,
            source.subscriptions
        )

        source.fixes.emit(sample(2, epoch = 2, sessionId = "session-2"))
        advanceUntilIdle()
        assertEquals("uploads must resume under the adopted grant", 2, uploader.enqueued.size)
        assertEquals(2L, uploader.enqueued.last().sessionEpoch)
        assertEquals("session-2", uploader.enqueued.last().deviceSessionId)
    }

    @Test
    fun `recovery that adopts no newer grant adds no collector restart`() = runTest {
        repository.stateResult = Result.success(availableState(version = 5, epoch = 1L))
        val viewModel = createViewModel()
        testDispatcher.scheduler.runCurrent()
        viewModel.onAction(
            DriverHomeUiAction.UpdatePermissionResult(coarseGranted = true, fineGranted = true, shouldShowRationale = false)
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        advanceUntilIdle()
        assertTrue(coordinator.trackingState.value is TrackingState.Running)

        // Recovery confirms the grant that is already adopted: nothing rotated,
        // so no collector may be torn down for nothing.
        repository.recoveryResult = Result.success(availableState(version = 6, epoch = 1L))
        viewModel.onAction(DriverHomeUiAction.RecoverSession)
        advanceUntilIdle()

        assertTrue(coordinator.trackingState.value is TrackingState.Running)
        assertEquals(
            "the recovery hook must not restart capture when the adopted grant did not change " +
                "(initial collector + the recovery's own resume only)",
            2,
            source.subscriptions
        )
        source.fixes.emit(sample(1, epoch = 1, sessionId = "session-1"))
        advanceUntilIdle()
        assertEquals("capture must keep uploading after a no-op recovery", 1, uploader.enqueued.size)
    }
}
