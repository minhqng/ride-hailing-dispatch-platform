package dev.ridehailing.mobile.presentation.platform.tracking

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-05 production bridge proofs at the lowest layer (coordinator → uploader).
 * No device GPS; verifies the call chain, lifecycle ordering and fail-closed
 * behavior with controlled flows. FGS start/stop is observed in NavHost
 * (instrumentation compiles, device execution requires emulator).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverTrackingBridgeTest {

    private fun sample(seq: Long = 1) = LocationSample(
        messageId = "m-$seq",
        deviceSessionId = "sess-bridge-1",
        sequenceNo = seq,
        latitude = 10.7629 + seq * 0.0001,
        longitude = 106.6820 + seq * 0.0001,
        capturedAt = 1700000000000L + seq * 1000L,
        accuracyMeters = 5f
    )

    private class FakeSource : DriverLocationSource {
        val flow = MutableSharedFlow<LocationSample>(extraBufferCapacity = 16)
        var error: Throwable? = null
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> {
            error?.let { return flow { throw it } }
            return flow.asSharedFlow()
        }
    }

    private class RecordingUploader(var accept: Boolean = true) : DriverLocationUploader {
        val enqueued = mutableListOf<LocationSample>()
        private val _state = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = _state.asStateFlow()
        override fun enqueueSample(sample: LocationSample): Boolean {
            enqueued.add(sample)
            return accept
        }

        var clearSamplesCalls = 0
        private set

        override fun clearSamples() {
            clearSamplesCalls++
            enqueued.clear()
        }
    }

    @Test
    fun `online with permission starts collection and enqueues to uploader`() = runTest {
        val source = FakeSource()
        val uploader = RecordingUploader()
        val coordinator = DriverTrackingCoordinator(source, uploader = uploader)
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        assertTrue(
            coordinator.canStartTracking(
                PermissionState.Granted(dev.ridehailing.mobile.domain.driver.LocationPrecision.PRECISE),
                LocationServiceState.Enabled
            )
        )
        assertTrue(coordinator.startTracking(scope))
        testScheduler.advanceUntilIdle()
        assertTrue(coordinator.trackingState.value is TrackingState.Running)

        source.flow.emit(sample(1))
        testScheduler.advanceUntilIdle()
        assertEquals(1, uploader.enqueued.size)
        assertEquals(1L, uploader.enqueued[0].sequenceNo)
        assertEquals(1L, coordinator.lastSample.value?.sequenceNo)
    }

    @Test
    fun `offline stops collection with no further enqueues`() = runTest {
        val source = FakeSource()
        val uploader = RecordingUploader()
        val coordinator = DriverTrackingCoordinator(source, uploader = uploader)
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        coordinator.startTracking(scope)
        testScheduler.advanceUntilIdle()
        source.flow.emit(sample(1))
        testScheduler.advanceUntilIdle()
        assertEquals(1, uploader.enqueued.size)

        coordinator.stopTracking()
        testScheduler.advanceUntilIdle()
        assertTrue(coordinator.trackingState.value is TrackingState.Stopped)

        source.flow.emit(sample(2))
        testScheduler.advanceUntilIdle()
        assertEquals(1, uploader.enqueued.size)
    }

    @Test
    fun `uploader unavailable never fabricates success`() = runTest {
        val source = FakeSource()
        val uploader = RecordingUploader(accept = false)
        val coordinator = DriverTrackingCoordinator(source, uploader = uploader)
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        coordinator.startTracking(scope)
        testScheduler.advanceUntilIdle()
        source.flow.emit(sample(1))
        testScheduler.advanceUntilIdle()
        assertEquals(1, uploader.enqueued.size)
        assertTrue(coordinator.trackingState.value is TrackingState.Running)
        assertEquals(1L, coordinator.lastSample.value?.sequenceNo)
    }

    @Test
    fun `null uploader keeps tracking without crashing`() = runTest {
        val source = FakeSource()
        val coordinator = DriverTrackingCoordinator(source, uploader = null)
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        coordinator.startTracking(scope)
        testScheduler.advanceUntilIdle()
        source.flow.emit(sample(1))
        testScheduler.advanceUntilIdle()
        assertEquals(1L, coordinator.lastSample.value?.sequenceNo)
        assertTrue(coordinator.trackingState.value is TrackingState.Running)
    }

    @Test
    fun `recreation starts stopped with bounded state`() = runTest {
        val source = FakeSource()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val first = DriverTrackingCoordinator(source, uploader = RecordingUploader())
        first.startTracking(scope)
        testScheduler.advanceUntilIdle()
        assertTrue(first.trackingState.value is TrackingState.Running)
        first.stopTracking()

        val recreated = DriverTrackingCoordinator(source, uploader = RecordingUploader())
        assertTrue(recreated.trackingState.value is TrackingState.Stopped)
    }

    @Test
    fun `cannot start without permission or service`() {
        val coordinator = DriverTrackingCoordinator(FakeSource(), uploader = RecordingUploader())
        assertTrue(
            !coordinator.canStartTracking(
                PermissionState.Denied,
                LocationServiceState.Enabled
            )
        )
        assertTrue(
            !coordinator.canStartTracking(
                PermissionState.Granted(dev.ridehailing.mobile.domain.driver.LocationPrecision.PRECISE),
                LocationServiceState.Disabled
            )
        )
    }
}
