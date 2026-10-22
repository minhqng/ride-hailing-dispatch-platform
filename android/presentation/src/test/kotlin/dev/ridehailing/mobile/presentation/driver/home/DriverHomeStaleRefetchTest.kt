package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * F-03 stale refetch proofs. Controlled deferred getDriverState responses;
 * no sleeps. Each test fails if generation fencing is absent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverHomeStaleRefetchTest {

    private val testDispatcher = StandardTestDispatcher()

    private fun state(status: DriverStatus, version: Int = 1) = DriverState(
        driverId = "driver-w05-1",
        status = status,
        version = version,
        currentTripId = null,
        currentReservationId = null
    )

    private class GatedRepo : DriverRepository {
        val gates = mutableListOf<CompletableDeferred<Result<DriverState>>>()
        var calls = 0
        var goOnlineResult: Result<DriverState> = Result.failure(IllegalStateException())
        var goOfflineResult: Result<DriverState> = Result.failure(IllegalStateException())

        override suspend fun getDriverState(): Result<DriverState> {
            calls++
            val gate = CompletableDeferred<Result<DriverState>>()
            gates.add(gate)
            return gate.await()
        }

        override suspend fun goOnline(): Result<DriverState> = goOnlineResult
        override suspend fun goOffline(): Result<DriverState> = goOfflineResult
    }

    private class FakeUploader : DriverLocationUploader {
        override val uploadState: StateFlow<LocationUploadState> =
            MutableStateFlow<LocationUploadState>(LocationUploadState.Idle).asStateFlow()
        override fun enqueueSample(sample: LocationSample): Boolean = true
        override fun clearSamples() = Unit
    }

    private class EmptySource : DriverLocationSource {
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = emptyFlow()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(repo: GatedRepo): DriverHomeViewModel {
        return DriverHomeViewModel(
            driverRepository = repo,
            driverLocationUploader = FakeUploader(),
            trackingCoordinator = DriverTrackingCoordinator(EmptySource()),
            permissionCoordinator = PermissionCoordinator()
        )
    }

    private fun content(vm: DriverHomeViewModel): DriverHomeUiState.Content {
        val s = vm.uiState.value
        assertTrue(s is DriverHomeUiState.Content)
        return s as DriverHomeUiState.Content
    }

    @Test
    fun `old AVAILABLE after new OFFLINE keeps OFFLINE`() = runTest {
        val repo = GatedRepo()
        val vm = viewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.calls) // init load gated

        vm.onAction(DriverHomeUiAction.Refresh) // newer load
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, repo.calls)

        // Newer (gen2) resolves OFFLINE first.
        repo.gates[1].complete(Result.success(state(DriverStatus.OFFLINE, 2)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.OFFLINE, content(vm).driverState?.status)

        // Older (gen1) AVAILABLE resolves late; must not overwrite.
        repo.gates[0].complete(Result.success(state(DriverStatus.AVAILABLE, 1)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.OFFLINE, content(vm).driverState?.status)
    }

    @Test
    fun `old OFFLINE after new AVAILABLE keeps AVAILABLE`() = runTest {
        val repo = GatedRepo()
        val vm = viewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        repo.gates[1].complete(Result.success(state(DriverStatus.AVAILABLE, 2)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.AVAILABLE, content(vm).driverState?.status)

        repo.gates[0].complete(Result.success(state(DriverStatus.OFFLINE, 1)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.AVAILABLE, content(vm).driverState?.status)
    }

    @Test
    fun `old error after new success is dropped`() = runTest {
        val repo = GatedRepo()
        val vm = viewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        repo.gates[1].complete(Result.success(state(DriverStatus.AVAILABLE, 2)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.AVAILABLE, content(vm).driverState?.status)

        repo.gates[0].complete(Result.failure(IllegalStateException("stale network")))
        testDispatcher.scheduler.advanceUntilIdle()
        // Stale error must not mark backend unavailable over newer success.
        assertEquals(DriverStatus.AVAILABLE, content(vm).driverState?.status)
        assertTrue(content(vm).isBackendAvailable)
    }

    @Test
    fun `old success after new error is dropped`() = runTest {
        val repo = GatedRepo()
        val vm = viewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()

        repo.gates[1].complete(Result.failure(IllegalStateException("newer network")))
        testDispatcher.scheduler.advanceUntilIdle()
        // Newer error with no prior state: backend unavailable, no driver state.
        assertTrue(!content(vm).isBackendAvailable)

        repo.gates[0].complete(Result.success(state(DriverStatus.AVAILABLE, 1)))
        testDispatcher.scheduler.advanceUntilIdle()
        // Stale success must not overlay newer error outcome.
        assertTrue(!content(vm).isBackendAvailable)
    }

    @Test
    fun `stale fetch after GoOffline success is dropped`() = runTest {
        val repo = GatedRepo()
        repo.goOfflineResult = Result.success(state(DriverStatus.OFFLINE, 2))
        val vm = viewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        // Init completes AVAILABLE.
        repo.gates[0].complete(Result.success(state(DriverStatus.AVAILABLE, 1)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.AVAILABLE, content(vm).driverState?.status)

        // Slow refresh starts (gen2, gated).
        vm.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, repo.calls)

        // GoOffline succeeds (bumps generation, applies OFFLINE).
        vm.onAction(DriverHomeUiAction.GoOffline)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.OFFLINE, content(vm).driverState?.status)

        // Stale fetch resolves late with AVAILABLE; must not overwrite OFFLINE.
        repo.gates[1].complete(Result.success(state(DriverStatus.AVAILABLE, 1)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.OFFLINE, content(vm).driverState?.status)
    }

    @Test
    fun `stale reconciliation result cannot overwrite a newer manual refresh`() = runTest {
        val repo = GatedRepo()
        repo.goOnlineResult = Result.failure(
            AppErrorException(AppError.UnknownOutcome("The command response was lost."))
        )
        val vm = viewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        repo.gates[0].complete(Result.success(state(DriverStatus.OFFLINE, 1)))
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = true,
                fineGranted = true,
                shouldShowRationale = false
            )
        )
        vm.onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = true))
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(DriverHomeUiAction.GoOnline)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, repo.calls) // init read + automatic reconciliation

        vm.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(3, repo.calls)

        // The automatic reconciliation completes late and must not overwrite
        // the newer manual read.
        repo.gates[1].complete(Result.success(state(DriverStatus.OFFLINE, 9)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.OFFLINE, content(vm).driverState?.status)

        repo.gates[2].complete(Result.success(state(DriverStatus.AVAILABLE, 3)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.AVAILABLE, content(vm).driverState?.status)
        assertEquals(3, content(vm).driverState?.version)
    }

    @Test
    fun `concurrent refresh taps keep latest`() = runTest {
        val repo = GatedRepo()
        val vm = viewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(DriverHomeUiAction.Refresh)
        vm.onAction(DriverHomeUiAction.Refresh)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(3, repo.calls)
        // Resolve out of order: oldest first, newest last. Newest must win.
        repo.gates[0].complete(Result.success(state(DriverStatus.AVAILABLE, 1)))
        repo.gates[1].complete(Result.success(state(DriverStatus.OFFLINE, 2)))
        repo.gates[2].complete(Result.success(state(DriverStatus.AVAILABLE, 3)))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverStatus.AVAILABLE, content(vm).driverState?.status)
        assertEquals(3, content(vm).driverState?.version)
    }
}
