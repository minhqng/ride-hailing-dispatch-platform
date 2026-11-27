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
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * F-01 ownership proof: Activity recreation must not mint a second tracking
 * coordinator. A host and its ViewModel resolve the process-retained session,
 * so surviving and recreated owners observe one collector and one state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverTrackingActivityRecreationTest {

    private val dispatcher = StandardTestDispatcher()

    private class CountingLocationSource : DriverLocationSource {
        val samples = MutableSharedFlow<LocationSample>(extraBufferCapacity = 8)
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = samples
    }

    private class FakeUploader : DriverLocationUploader {
        private val state = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = state
        override fun enqueueSample(sample: LocationSample): Boolean = true
        override fun clearSamples() = Unit
    }

    private class FakeGrants : DriverSessionGrants {
        var persistedEpoch: Long? = 5
        private val listeners = mutableListOf<(String?) -> Unit>()

        override fun addInvalidationListener(listener: (String?) -> Unit): () -> Unit {
            listeners += listener
            return { listeners -= listener }
        }

        override suspend fun persistedSessionEpoch(): Long? = persistedEpoch
        override suspend fun persistedSessionId(): String? = "persisted-grant"
        override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
        override suspend fun isCurrentGrantAuthorized(state: DriverState): Boolean =
            state.driverId == "driver-1" && state.sessionEpoch > 0 && state.sessionEpoch == persistedEpoch

        fun invalidateSession(owner: String?) {
            listeners.toList().forEach { it(owner) }
        }
    }

    private class FakeDriverRepository : DriverRepository {
        var state: DriverState = availableState()
        var goOfflineResult: Result<DriverState> = Result.success(
            availableState().copy(status = DriverStatus.OFFLINE)
        )

        override suspend fun getDriverState(): Result<DriverState> = Result.success(state)
        override suspend fun goOnline(): Result<DriverState> = Result.success(state)
        override suspend fun goOffline(): Result<DriverState> = goOfflineResult
        override suspend fun recoverSession(): Result<DriverState> = Result.success(state)
    }

    private class Host(
        session: DriverTrackingSession,
        repository: FakeDriverRepository,
        uploader: FakeUploader,
        grants: FakeGrants
    ) {
        val coordinator = session.coordinator
        val viewModel = DriverHomeViewModel(
            driverRepository = repository,
            driverLocationUploader = uploader,
            trackingCoordinator = coordinator,
            permissionCoordinator = PermissionCoordinator(),
            sessionGrants = grants,
            authRepository = null
        )
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun grantPrerequisites(host: Host) {
        host.viewModel.onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        host.viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        dispatcher.scheduler.advanceUntilIdle()
    }

    private fun DriverHomeViewModel.tracking(): TrackingState =
        (uiState.value as DriverHomeUiState.Content).trackingState

    @Test
    fun `recreated host and surviving ViewModel share one Running coordinator`() = runTest {
        val source = CountingLocationSource()
        val uploader = FakeUploader()
        val grants = FakeGrants()
        val repository = FakeDriverRepository()
        val session = DriverTrackingSession(source, uploader, grants)

        val hostA = Host(session, repository, uploader, grants)
        grantPrerequisites(hostA)
        dispatcher.scheduler.advanceUntilIdle()
        val running = hostA.viewModel.tracking() as TrackingState.Running
        assertEquals(1, source.samples.subscriptionCount.value)

        // Activity recreation: the composition (host) is rebuilt and even the
        // ViewModel is recreated here; only the process-retained owner survives.
        val hostB = Host(session, repository, uploader, grants)
        dispatcher.scheduler.advanceUntilIdle()

        assertSame(
            "Recreated host must resolve the retained coordinator",
            hostA.coordinator,
            hostB.coordinator
        )
        assertEquals(
            "The recreated host must observe the same authoritative local session",
            running.sessionId,
            (hostB.viewModel.tracking() as TrackingState.Running).sessionId
        )
        assertEquals(
            "Only one collector may exist for the session",
            1,
            source.samples.subscriptionCount.value
        )

        repository.goOfflineResult = Result.success(
            repository.state.copy(status = DriverStatus.OFFLINE)
        )
        hostB.viewModel.onAction(DriverHomeUiAction.GoOffline)
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(
            "GoOffline through the recreated host must stop the authoritative session",
            hostA.coordinator.trackingState.value is TrackingState.Stopped
        )
        assertEquals(0, source.samples.subscriptionCount.value)
        session.close()
    }

    @Test
    fun `recreation while stopped never resurrects tracking`() = runTest {
        val source = CountingLocationSource()
        val uploader = FakeUploader()
        val grants = FakeGrants()
        val repository = FakeDriverRepository()
        val session = DriverTrackingSession(source, uploader, grants)

        val hostA = Host(session, repository, uploader, grants)
        grantPrerequisites(hostA)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(hostA.viewModel.tracking() is TrackingState.Running)
        hostA.coordinator.stopTracking()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, source.samples.subscriptionCount.value)

        val hostB = Host(session, repository, uploader, grants)
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(
            "Recreated host must not start a collector that was intentionally stopped",
            hostB.viewModel.tracking() is TrackingState.Stopped
        )
        assertEquals(0, source.samples.subscriptionCount.value)
        session.close()
    }

    @Test
    fun `account or session invalidation releases the retained owner`() = runTest {
        val source = CountingLocationSource()
        val uploader = FakeUploader()
        val grants = FakeGrants()
        val repository = FakeDriverRepository()
        val session = DriverTrackingSession(source, uploader, grants)
        val host = Host(session, repository, uploader, grants)
        grantPrerequisites(host)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(host.viewModel.tracking() is TrackingState.Running)
        val sample = LocationSample(
            messageId = "m-1",
            deviceSessionId = "persisted-grant",
            sequenceNo = 1L,
            latitude = 10.0,
            longitude = 106.0,
            capturedAt = 1L,
            accuracyMeters = 5f,
            sessionEpoch = 5
        )
        source.samples.emit(sample)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(sample, host.coordinator.lastSample.value)

        grants.invalidateSession("driver-1")
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(
            "A retained coordinator must not survive an identity/session change",
            host.coordinator.trackingState.value is TrackingState.Stopped
        )
        assertNull(
            "The previous identity's sample must not remain readable",
            host.coordinator.lastSample.value
        )
        assertEquals(0, source.samples.subscriptionCount.value)
        session.close()
    }

    @Test
    fun `per-composition coordinator construction yields two collectors`() = runTest {
        // This mirrors the reviewed pre-repair ownership: one coordinator per
        // composition. It demonstrates the observable failure the retained
        // owner removes; reverting production to this pattern fails F-01.
        val source = CountingLocationSource()
        val oldHostA = DriverTrackingCoordinator(source)
        val oldHostB = DriverTrackingCoordinator(source)
        assertNotSame(oldHostA, oldHostB)

        oldHostA.startTracking(TestScope(StandardTestDispatcher(testScheduler)))
        oldHostB.startTracking(TestScope(StandardTestDispatcher(testScheduler)))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "Per-composition ownership produces duplicate collectors",
            2,
            source.samples.subscriptionCount.value
        )
        oldHostA.stopTracking()
        oldHostB.stopTracking()
    }

    @Test
    fun `new process session starts stopped rather than resuming composition state`() {
        // Process death discards the retained owner entirely; it must never be
        // confused with a configuration change that keeps it alive.
        val source = CountingLocationSource()
        val session = DriverTrackingSession(source, FakeUploader(), FakeGrants())
        assertTrue(session.coordinator.trackingState.value is TrackingState.Stopped)
        assertEquals(0, source.samples.subscriptionCount.value)
        session.close()
    }

    private companion object {
        fun availableState(): DriverState = DriverState(
            driverId = "driver-1",
            status = DriverStatus.AVAILABLE,
            version = 1,
            sessionEpoch = 5
        )
    }
}
