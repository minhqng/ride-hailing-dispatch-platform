package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationServiceState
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Driver Home must consume the last-known fix that [AndroidLocationSource]
 * now emits before requesting fresh updates: the map renders real tiles
 * immediately, without waiting for GoOnline or a GPS callback.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverHomeLastKnownLocationTest {

    private val testDispatcher = StandardTestDispatcher()

    private class OfflineRepository : DriverRepository {
        override suspend fun getDriverState(): Result<DriverState> =
            Result.success(DriverState("driver-1", DriverStatus.OFFLINE, 1))

        override suspend fun goOnline(): Result<DriverState> =
            Result.failure(IllegalStateException("not used"))

        override suspend fun goOffline(): Result<DriverState> =
            Result.failure(IllegalStateException("not used"))
    }

    private class RecordingUploader : DriverLocationUploader {
        private val state = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = state.asStateFlow()
        val samples = mutableListOf<LocationSample>()
        override fun enqueueSample(sample: LocationSample): Boolean {
            samples += sample
            return true
        }
        override fun clearSamples() {
            samples.clear()
        }
    }

    private class FixedSource(private val sample: LocationSample?) : DriverLocationSource {
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> =
            sample?.let { flowOf(it) } ?: emptyFlow()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(source: DriverLocationSource): Pair<DriverHomeViewModel, RecordingUploader> {
        val uploader = RecordingUploader()
        val viewModel = DriverHomeViewModel(
            driverRepository = OfflineRepository(),
            driverLocationUploader = uploader,
            trackingCoordinator = DriverTrackingCoordinator(source, uploader = uploader),
            permissionCoordinator = PermissionCoordinator()
        )
        return viewModel to uploader
    }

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

    private fun content(viewModel: DriverHomeViewModel) =
        viewModel.uiState.value as DriverHomeUiState.Content

    @Test
    fun `home consumes the last-known fix without starting tracking or uploading`() = runTest {
        val sample = LocationSample(
            messageId = "last-known",
            deviceSessionId = "session",
            sequenceNo = 0L,
            latitude = 20.980438,
            longitude = 105.787170,
            capturedAt = 1_000_000L,
            accuracyMeters = 12f
        )
        val (viewModel, uploader) = createViewModel(FixedSource(sample))
        testDispatcher.scheduler.advanceUntilIdle()
        grantPrerequisites(viewModel)

        viewModel.onAction(DriverHomeUiAction.RefreshLocation)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = content(viewModel)
        assertEquals(sample, state.lastSample)
        assertEquals(TrackingState.Stopped, state.trackingState)
        assertTrue("A map seed must never be uploaded", uploader.samples.isEmpty())
        assertNull("A real fix suppresses the no-fix placeholder", driverHomeMapPlaceholder(state))
    }

    @Test
    fun `no fix keeps the actionable placeholder instead of a blank map`() = runTest {
        val (viewModel, _) = createViewModel(FixedSource(null))
        testDispatcher.scheduler.advanceUntilIdle()
        grantPrerequisites(viewModel)

        viewModel.onAction(DriverHomeUiAction.RefreshLocation)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = content(viewModel)
        assertNull(state.lastSample)
        assertEquals(
            "Granted permission with no fix must offer an explicit retry",
            DriverHomeMapPlaceholderAction.RETRY_LOCATION,
            driverHomeMapPlaceholder(state)?.action
        )
        assertEquals(PermissionState.Granted(dev.ridehailing.mobile.domain.driver.LocationPrecision.PRECISE),
            state.permissionState)
        assertEquals(LocationServiceState.Enabled, state.locationServiceState)
    }
}
