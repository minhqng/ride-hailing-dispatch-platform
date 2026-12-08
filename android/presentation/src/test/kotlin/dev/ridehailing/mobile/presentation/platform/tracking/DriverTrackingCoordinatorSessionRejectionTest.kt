package dev.ridehailing.mobile.presentation.platform.tracking

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A location session the backend terminally refuses must never leave tracking
 * looking healthy while no position is accepted. This is the 409 STALE_COMMAND
 * path: the persisted grant can no longer authorize uploads, and only session
 * recovery can repair it.
 */
class DriverTrackingCoordinatorSessionRejectionTest {

    private class Source : DriverLocationSource {
        val samples = MutableSharedFlow<LocationSample>()
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = samples.asSharedFlow()
    }

    private class FakeUploader : DriverLocationUploader {
        val state = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = state.asStateFlow()
        override fun enqueueSample(sample: LocationSample): Boolean = true
        override fun clearSamples() = Unit
    }

    @Test
    fun `terminal upload rejection stops capture and reports an honest error`() = runTest {
        val uploader = FakeUploader()
        val coordinator = DriverTrackingCoordinator(
            locationSource = Source(),
            uploader = uploader
        )
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        assertTrue(coordinator.startTracking(scope, sessionId = "grant-session"))
        testScheduler.advanceUntilIdle()
        assertTrue(coordinator.trackingState.value is TrackingState.Running)

        uploader.state.value =
            LocationUploadState.Failed("Upload rejected (409); rejected sample dropped.", terminal = true)
        testScheduler.advanceUntilIdle()

        val state = coordinator.trackingState.value
        assertTrue(
            "A terminal rejection must lock capture behind recovery, was $state",
            state is TrackingState.RecoveryRequired
        )
        assertEquals(
            "Location session rejected: phiên chia sẻ vị trí không còn hiệu lực. Khôi phục phiên để chia sẻ vị trí lại.",
            (state as TrackingState.RecoveryRequired).reason
        )
    }

    @Test
    fun `transient upload failure leaves capture running`() = runTest {
        val uploader = FakeUploader()
        val coordinator = DriverTrackingCoordinator(
            locationSource = Source(),
            uploader = uploader
        )
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        assertTrue(coordinator.startTracking(scope, sessionId = "grant-session"))
        testScheduler.advanceUntilIdle()

        uploader.state.value =
            LocationUploadState.Failed("Upload failed: network unavailable; sample retained.")
        testScheduler.advanceUntilIdle()

        assertTrue(
            "A retryable failure must not tear tracking down",
            coordinator.trackingState.value is TrackingState.Running
        )
    }
}
