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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The collector restart contract at the grant boundary.
 *
 * A Driver session recovery adopts a grant and advances the lifecycle store's
 * generation, deliberately fencing the collector "still carrying the retired
 * grant". This fake source reproduces that fence exactly: it pins the
 * generation at collector start and drops any fix that arrives after the
 * generation moved — silently, while still collecting, exactly like
 * `AndroidLocationSource` does once `nextCommandIdentity` starts throwing.
 *
 * Proven here: the fence leaves capture Running with zero uploads, and the
 * intended counterpart — restarting the collector — restores uploads under the
 * adopted grant without weakening the fence, without overlapping collectors
 * and while keeping cancellation intact.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DriverTrackingCoordinatorRecoveryRestartTest {

    /**
     * Pins the lifecycle generation when the collector starts and silences
     * every fix that arrives after the generation advanced.
     */
    private class GenerationGatedSource(private val lifecycleGeneration: () -> Long) : DriverLocationSource {
        val fixes = MutableSharedFlow<LocationSample>(extraBufferCapacity = 32)

        var subscriptions = 0
            private set
        var activeCollectors = 0
            private set
        var maxActiveCollectors = 0
            private set

        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = flow {
            subscriptions++
            val pinnedGeneration = lifecycleGeneration()
            activeCollectors++
            maxActiveCollectors = maxOf(maxActiveCollectors, activeCollectors)
            try {
                fixes.collect { fix ->
                    if (lifecycleGeneration() == pinnedGeneration) emit(fix)
                }
            } finally {
                activeCollectors--
            }
        }
    }

    private class RecordingUploader : DriverLocationUploader {
        private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()
        val samples = mutableListOf<LocationSample>()

        override fun enqueueSample(sample: LocationSample): Boolean {
            samples += sample
            _uploadState.value = LocationUploadState.Buffering(samples.size)
            return true
        }

        override fun clearSamples() {
            samples.clear()
            _uploadState.value = LocationUploadState.Idle
        }
    }

    private fun sample(sequenceNo: Long, epoch: Long, sessionId: String) = LocationSample(
        messageId = "restart-msg-$sequenceNo",
        deviceSessionId = sessionId,
        sequenceNo = sequenceNo,
        latitude = 20.980438 + sequenceNo * 0.0001,
        longitude = 105.787170 + sequenceNo * 0.0001,
        capturedAt = 1_700_000_000_000L + sequenceNo * 15_000L,
        accuracyMeters = 5f,
        sessionEpoch = epoch
    )

    @Test
    fun `grant adoption fences the running collector and uploads stop while state stays Running`() = runTest {
        var generation = 1L
        val source = GenerationGatedSource { generation }
        val uploader = RecordingUploader()
        val coordinator = DriverTrackingCoordinator(source, uploader = uploader)
        val captureScope = TestScope(StandardTestDispatcher(testScheduler))

        assertTrue(coordinator.startTracking(captureScope, sessionId = "session-1"))
        advanceUntilIdle()
        assertTrue(coordinator.trackingState.value is TrackingState.Running)

        source.fixes.emit(sample(1, epoch = 1, sessionId = "session-1"))
        advanceUntilIdle()
        assertEquals(1, uploader.samples.size)

        // Session recovery adopts a newer grant: the lifecycle generation moves
        // on and the collector pinned to the retired generation is fenced.
        generation = 2L

        source.fixes.emit(sample(2, epoch = 2, sessionId = "session-2"))
        advanceUntilIdle()

        assertEquals(
            "A collector pinned to the retired generation must upload nothing after adoption",
            1,
            uploader.samples.size
        )
        val stillRunning = coordinator.trackingState.value
        assertTrue("TrackingState keeps reporting capture; got $stillRunning", stillRunning is TrackingState.Running)
        assertEquals(1, source.subscriptions)
    }

    @Test
    fun `restartTracking re-arms capture under the adopted grant and uploads resume`() = runTest {
        var generation = 1L
        val source = GenerationGatedSource { generation }
        val uploader = RecordingUploader()
        val coordinator = DriverTrackingCoordinator(source, uploader = uploader)
        val captureScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(captureScope, sessionId = "session-1")
        advanceUntilIdle()
        source.fixes.emit(sample(1, epoch = 1, sessionId = "session-1"))
        advanceUntilIdle()
        assertEquals(1, uploader.samples.size)

        generation = 2L
        source.fixes.emit(sample(2, epoch = 2, sessionId = "session-2"))
        advanceUntilIdle()
        assertEquals(1, uploader.samples.size)

        val restarted = coordinator.restartTracking(captureScope, sessionId = "session-2")
        advanceUntilIdle()

        assertTrue("restartTracking must report that capture resumed", restarted)
        val state = coordinator.trackingState.value
        assertTrue("capture must be running after the restart; got $state", state is TrackingState.Running)
        assertEquals(
            "the restarted collector must own the adopted grant session",
            "session-2",
            (state as TrackingState.Running).sessionId
        )
        assertEquals("exactly one new collector is subscribed", 2, source.subscriptions)

        source.fixes.emit(sample(3, epoch = 2, sessionId = "session-2"))
        advanceUntilIdle()
        assertEquals("uploads must resume under the adopted grant", 2, uploader.samples.size)
        assertEquals(2L, uploader.samples.last().sessionEpoch)
        assertEquals("session-2", uploader.samples.last().deviceSessionId)
    }

    @Test
    fun `restartTracking refuses to start capture that was not running`() = runTest {
        var generation = 1L
        val source = GenerationGatedSource { generation }
        val uploader = RecordingUploader()
        val coordinator = DriverTrackingCoordinator(source, uploader = uploader)
        val captureScope = TestScope(StandardTestDispatcher(testScheduler))

        assertFalse(
            "restartTracking must never start capture on behalf of a stopped Driver",
            coordinator.restartTracking(captureScope, sessionId = "session-1")
        )
        advanceUntilIdle()

        assertEquals(0, source.subscriptions)
        assertTrue(coordinator.trackingState.value is TrackingState.Stopped)
        assertTrue(uploader.samples.isEmpty())
    }

    @Test
    fun `restartTracking never overlaps collectors and stopTracking still ends capture`() = runTest {
        var generation = 1L
        val source = GenerationGatedSource { generation }
        val uploader = RecordingUploader()
        val coordinator = DriverTrackingCoordinator(source, uploader = uploader)
        val captureScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(captureScope, sessionId = "session-1")
        advanceUntilIdle()

        generation = 2L
        coordinator.restartTracking(captureScope, sessionId = "session-2")
        advanceUntilIdle()
        assertEquals("a restart must not leave the fenced collector subscribed", 1, source.activeCollectors)
        assertEquals("a restart must never run two collectors at once", 1, source.maxActiveCollectors)

        coordinator.stopTracking()
        advanceUntilIdle()
        assertEquals(0, source.activeCollectors)
        assertTrue(coordinator.trackingState.value is TrackingState.Stopped)

        source.fixes.emit(sample(4, epoch = 2, sessionId = "session-2"))
        advanceUntilIdle()
        assertTrue("a cancelled collector must not upload", uploader.samples.isEmpty())
    }
}
