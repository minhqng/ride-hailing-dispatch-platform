package dev.ridehailing.mobile.presentation.driver.home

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
 * Fresh-login grant bootstrap proofs.
 *
 * The production Identity JWT carries no Driver session claims. After login
 * the Driver state GET binds only the driver id; without a server grant the
 * location source cannot mint a sample, GoOnline times out before HTTP, and
 * offers fail with "No authenticated Driver grant is bound." These tests pin
 * the one automatic server recovery that binds the canonical grant and the
 * GoOnline self-heal path when that bootstrap failed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverSessionGrantBootstrapTest {

    private val testDispatcher = StandardTestDispatcher()
    private val serverSessionId = "98f48e36-a986-4926-86a3-f1bb90b6e83c"

    private class FakeGrants : DriverSessionGrants {
        var epoch: Long? = null
        var sessionId: String? = null
        override suspend fun persistedSessionEpoch(): Long? = epoch
        override suspend fun persistedSessionId(): String? = sessionId
        override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
        override suspend fun isCurrentGrantAuthorized(state: DriverState): Boolean =
            state.driverId == "driver-e2e" && state.sessionEpoch > 0 && state.sessionEpoch == epoch
    }

    private inner class FakeRepository(private val grants: FakeGrants) : DriverRepository {
        var recoverCalls = 0
        var goOnlineCalls = 0
        var recoverySucceeds = true
        var state = DriverState("driver-e2e", DriverStatus.OFFLINE, 4, sessionEpoch = 2)

        override suspend fun getDriverState(): Result<DriverState> = Result.success(state)

        override suspend fun goOnline(): Result<DriverState> {
            goOnlineCalls++
            state = DriverState("driver-e2e", DriverStatus.AVAILABLE, 5, sessionEpoch = grants.epoch ?: 0)
            return Result.success(state)
        }

        override suspend fun goOffline(): Result<DriverState> =
            Result.failure(IllegalStateException("not used"))

        override suspend fun recoverSession(): Result<DriverState> {
            recoverCalls++
            if (!recoverySucceeds) {
                return Result.failure(IllegalStateException("Recovery service unavailable."))
            }
            grants.epoch = 3
            grants.sessionId = serverSessionId
            state = DriverState("driver-e2e", DriverStatus.OFFLINE, 4, sessionEpoch = 3)
            return Result.success(state)
        }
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

    private lateinit var grants: FakeGrants
    private lateinit var repository: FakeRepository
    private lateinit var coordinator: DriverTrackingCoordinator

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        grants = FakeGrants()
        repository = FakeRepository(grants)
        coordinator = DriverTrackingCoordinator(
            FakeSource(),
            sessionIdProvider = { grants.persistedSessionId() }
        )
    }

    @After
    fun tearDown() {
        coordinator.stopTracking()
        Dispatchers.resetMain()
    }

    private fun createViewModel() = DriverHomeViewModel(
        driverRepository = repository,
        driverLocationUploader = FakeUploader(),
        trackingCoordinator = coordinator,
        permissionCoordinator = PermissionCoordinator(),
        sessionGrants = grants
    )

    private fun grantPrerequisites(viewModel: DriverHomeViewModel) {
        viewModel.onAction(
            DriverHomeUiAction.SyncPermissionState(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        viewModel.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
    }

    @Test
    fun `fresh login binds one server grant before GoOnline`() = runTest {
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Exactly one automatic recovery binds the fresh grant", 1, repository.recoverCalls)
        assertEquals(3L, grants.epoch)
        assertEquals(serverSessionId, grants.sessionId)
        assertEquals(DriverStatus.OFFLINE, (viewModel.uiState.value as DriverHomeUiState.Content).driverState?.status)

        grantPrerequisites(viewModel)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue((viewModel.uiState.value as DriverHomeUiState.Content).canGoOnline)

        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val online = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals(1, repository.goOnlineCalls)
        assertEquals(DriverStatus.AVAILABLE, online.driverState?.status)
        assertEquals(
            "Tracking must display the server grant id, never a local UUID",
            serverSessionId,
            (online.trackingState as TrackingState.Running).sessionId
        )
        assertNull(online.errorMessage)
    }

    @Test
    fun `GoOnline heals a failed bootstrap and never silently no-ops`() = runTest {
        repository.recoverySucceeds = false
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, repository.recoverCalls)
        assertNull(grants.epoch)
        val failed = viewModel.uiState.value as DriverHomeUiState.Content
        assertTrue(failed.errorMessage.orEmpty().contains("Recovery service unavailable"))
        assertFalse(failed.isMutationOutcomeUnconfirmed)

        grantPrerequisites(viewModel)
        repository.recoverySucceeds = true
        viewModel.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()

        val online = viewModel.uiState.value as DriverHomeUiState.Content
        assertEquals("The tap must retry recovery then issue the real command", 2, repository.recoverCalls)
        assertEquals(1, repository.goOnlineCalls)
        assertEquals(DriverStatus.AVAILABLE, online.driverState?.status)
        assertEquals(serverSessionId, (online.trackingState as TrackingState.Running).sessionId)
        assertNull(online.errorMessage)
    }
}
