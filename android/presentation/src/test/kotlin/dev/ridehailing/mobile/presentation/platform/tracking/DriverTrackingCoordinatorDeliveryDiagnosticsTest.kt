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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The delivery half of capture must be observable.
 *
 * "The provider reported N locations" does not prove that this process received
 * a fix, and a refused or un-wired uploader looks exactly like a healthy one
 * from `TrackingState`. These tests pin the three facts the coordinator now
 * reports: a fix reached the collector (counted), no uploader is wired, and the
 * uploader refused a fix.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DriverTrackingCoordinatorDeliveryDiagnosticsTest {

    private class FakeSource : DriverLocationSource {
        val fixes = MutableSharedFlow<LocationSample>(extraBufferCapacity = 64)
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = flow {
            fixes.collect { emit(it) }
        }
    }

    private class Uploader(private val accepts: Boolean) : DriverLocationUploader {
        private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()
        val received = mutableListOf<LocationSample>()

        override fun enqueueSample(sample: LocationSample): Boolean {
            if (accepts) received += sample
            return accepts
        }

        override fun clearSamples() {
            received.clear()
        }
    }

    private fun sample(sequenceNo: Long) = LocationSample(
        messageId = "diag-msg-$sequenceNo",
        deviceSessionId = "diag-session",
        sequenceNo = sequenceNo,
        latitude = 20.980438 + sequenceNo * 0.0001,
        longitude = 105.787170 + sequenceNo * 0.0001,
        capturedAt = 1_700_000_000_000L + sequenceNo * 15_000L,
        accuracyMeters = 5f,
        sessionEpoch = 2L
    )

    @Test
    fun `a captured fix with no uploader wired is reported and capture keeps running`() = runTest {
        val source = FakeSource()
        val diagnostics = mutableListOf<String>()
        val coordinator = DriverTrackingCoordinator(
            locationSource = source,
            uploader = null,
            onDeliveryDiagnostic = { message -> diagnostics += message }
        )
        val captureScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(captureScope, sessionId = "session-2")
        advanceUntilIdle()
        source.fixes.emit(sample(1))
        advanceUntilIdle()

        assertTrue(coordinator.trackingState.value is TrackingState.Running)
        assertNotNull("the fix must still reach the map/UI projection", coordinator.lastSample.value)
        assertTrue(
            "delivery must be reported, got: $diagnostics",
            diagnostics.any { it.contains("delivered fix #1") }
        )
        assertTrue(
            "an un-wired uploader must be reported, got: $diagnostics",
            diagnostics.any { it.contains("no Driver location uploader wired") }
        )
    }

    @Test
    fun `an uploader refusal is reported once instead of vanishing`() = runTest {
        val source = FakeSource()
        val diagnostics = mutableListOf<String>()
        val uploader = Uploader(accepts = false)
        val coordinator = DriverTrackingCoordinator(
            locationSource = source,
            uploader = uploader,
            onDeliveryDiagnostic = { message -> diagnostics += message }
        )
        val captureScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(captureScope, sessionId = "session-2")
        advanceUntilIdle()
        source.fixes.emit(sample(1))
        source.fixes.emit(sample(2))
        advanceUntilIdle()

        val refusals = diagnostics.filter { it.contains("uploader refused a captured fix") }
        assertEquals("a refusal is reported once per collector, not per sample", 1, refusals.size)
        assertTrue(uploader.received.isEmpty())
    }

    @Test
    fun `delivered fixes are counted so a run yields a receipt`() = runTest {
        val source = FakeSource()
        val diagnostics = mutableListOf<String>()
        val uploader = Uploader(accepts = true)
        val coordinator = DriverTrackingCoordinator(
            locationSource = source,
            uploader = uploader,
            onDeliveryDiagnostic = { message -> diagnostics += message }
        )
        val captureScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(captureScope, sessionId = "session-2")
        advanceUntilIdle()
        for (index in 1..20) source.fixes.emit(sample(index.toLong()))
        advanceUntilIdle()

        assertEquals(20, uploader.received.size)
        val deliveryLines = diagnostics.filter { it.contains("delivered fix #") }
        assertEquals(
            "the first fix and every 20th are reported, got: $diagnostics",
            2,
            deliveryLines.size
        )
        assertTrue(deliveryLines.last().contains("delivered fix #20"))
    }
}
