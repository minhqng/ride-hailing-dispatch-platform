package dev.ridehailing.mobile.presentation.platform.tracking

import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverTrackingCoordinatorTest {

    private class FakeDriverLocationSource : DriverLocationSource {
        val sampleFlow = MutableSharedFlow<LocationSample>()
        var errorToThrow: Throwable? = null
        var finiteFlow: Flow<LocationSample>? = null

        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> {
            if (errorToThrow != null) {
                return flow { throw errorToThrow!! }
            }
            if (finiteFlow != null) {
                return finiteFlow!!
            }
            return sampleFlow.asSharedFlow()
        }
    }

    @Test
    fun `refuse startTracking while recovery required`() = runTest {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(fakeSource)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(testScope, sessionId = "recovery-lock")
        testScheduler.advanceUntilIdle()
        coordinator.markRecoveryRequired("location services disabled while running")
        assertEquals(
            "RecoveryRequired must lock capture until a confirmed recovery",
            TrackingState.RecoveryRequired("location services disabled while running"),
            coordinator.trackingState.value
        )
        // While the lock is held, tracking cannot be restarted from a stale
        // state: startTracking refuses so no unauthorized capture begins.
        val refused = coordinator.startTracking(testScope, sessionId = "recovery-lock")
        assertFalse("startTracking must refuse while RecoveryRequired is set", refused)
        assertTrue(coordinator.trackingState.value is TrackingState.RecoveryRequired)

        // After a confirmed recovery the lock is released and tracking may run.
        coordinator.clearRecoveryRequired()
        assertEquals(TrackingState.Stopped, coordinator.trackingState.value)
        val unlocked = coordinator.startTracking(testScope, sessionId = "after-recovery")
        assertTrue(unlocked)
        testScheduler.advanceUntilIdle()
        assertTrue(coordinator.trackingState.value is TrackingState.Running)
        assertEquals("after-recovery", (coordinator.trackingState.value as TrackingState.Running).sessionId)
    }

    @Test
    fun `stopTracking releases running session and drops retained sample`() = runTest {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(fakeSource)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        val started = coordinator.startTracking(testScope, sessionId = "release-me")
        assertTrue(started)
        testScheduler.advanceUntilIdle()
        fakeSource.sampleFlow.emit(validLocationSample())
        testScheduler.advanceUntilIdle()
        assertNotNull(coordinator.lastSample.value)

        coordinator.stopTracking()
        assertEquals(TrackingState.Stopped, coordinator.trackingState.value)
        assertNotNull("lastSample is retained until clearRetainedState", coordinator.lastSample.value)

        coordinator.clearRetainedState()
        testScheduler.advanceUntilIdle()
        assertNull("Retained sample must be dropped by clearRetainedState", coordinator.lastSample.value)
    }

    private fun validLocationSample(): LocationSample =
        LocationSample(
            messageId = "msg-negative-1",
            deviceSessionId = "test-session-negative",
            sequenceNo = 0L,
            latitude = 10.762622,
            longitude = 106.660172,
            capturedAt = 1700000000000L,
            accuracyMeters = 4.0f
        )

    private class RecordingUploader : dev.ridehailing.mobile.domain.driver.DriverLocationUploader {
        val samples = mutableListOf<LocationSample>()
        override val uploadState: kotlinx.coroutines.flow.StateFlow<dev.ridehailing.mobile.domain.location.LocationUploadState> =
            kotlinx.coroutines.flow.MutableStateFlow(dev.ridehailing.mobile.domain.location.LocationUploadState.Idle)
        override fun enqueueSample(sample: LocationSample): Boolean {
            samples += sample
            return true
        }
        override fun clearSamples() {
            samples.clear()
        }
    }

    @Test
    fun `requestLastKnownSample seeds the map without starting tracking or uploading`() = runTest {
        val sample = validLocationSample()
        val fakeSource = FakeDriverLocationSource().apply {
            finiteFlow = flowOf(sample)
        }
        val uploader = RecordingUploader()
        val coordinator = DriverTrackingCoordinator(fakeSource, uploader = uploader)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.requestLastKnownSample(testScope)
        testScheduler.advanceUntilIdle()

        assertEquals(sample, coordinator.lastSample.value)
        assertEquals(
            "A UI-only seed must never change the tracking lifecycle",
            TrackingState.Stopped,
            coordinator.trackingState.value
        )
        assertTrue("A UI-only seed must never upload", uploader.samples.isEmpty())
    }

    @Test
    fun `requestLastKnownSample timeout leaves the no-fix state intact`() = runTest {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(fakeSource)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.requestLastKnownSample(testScope)
        testScheduler.advanceUntilIdle()

        assertNull("No fix must stay no fix; never invent a coordinate", coordinator.lastSample.value)
        assertEquals(TrackingState.Stopped, coordinator.trackingState.value)
    }

    @Test
    fun `initial tracking state is Stopped and lastSample is null`() {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(fakeSource)

        assertEquals(TrackingState.Stopped, coordinator.trackingState.value)
        assertNull(coordinator.lastSample.value)
    }

    @Test
    fun `canStartTracking validates legal prerequisites`() {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(fakeSource)

        // Neither permission nor location services
        assertFalse(
            coordinator.canStartTracking(
                PermissionState.NotDetermined,
                LocationServiceState.Disabled
            )
        )

        // Permission granted but location services disabled
        assertFalse(
            coordinator.canStartTracking(
                PermissionState.Granted(LocationPrecision.PRECISE),
                LocationServiceState.Disabled
            )
        )

        // Location services enabled but permission denied
        assertFalse(
            coordinator.canStartTracking(
                PermissionState.Denied,
                LocationServiceState.Enabled
            )
        )

        // Both satisfied
        assertTrue(
            coordinator.canStartTracking(
                PermissionState.Granted(LocationPrecision.PRECISE),
                LocationServiceState.Enabled
            )
        )
        assertTrue(
            coordinator.canStartTracking(
                PermissionState.Granted(LocationPrecision.APPROXIMATE),
                LocationServiceState.Enabled
            )
        )
    }

    @Test
    fun `startTracking transitions to Running and updates lastSample`() = runTest {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(fakeSource)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        val started = coordinator.startTracking(testScope, sessionId = "test-session-1")
        assertTrue(started)

        testScheduler.advanceUntilIdle()

        val runningState = coordinator.trackingState.value
        assertTrue("Tracking state should be Running", runningState is TrackingState.Running)
        val running = runningState as TrackingState.Running
        assertEquals("test-session-1", running.sessionId)

        // Emit sample
        val sample = LocationSample(
            messageId = "msg-1",
            deviceSessionId = "test-session-1",
            sequenceNo = 1L,
            latitude = 10.762622,
            longitude = 106.660172,
            capturedAt = 1700000000000L,
            accuracyMeters = 5.0f
        )
        fakeSource.sampleFlow.emit(sample)
        testScheduler.advanceUntilIdle()

        assertEquals(sample, coordinator.lastSample.value)
    }

    @Test
    fun `stopTracking transitions deterministically to Stopped`() = runTest {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(fakeSource)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(testScope, sessionId = "test-session-2")
        testScheduler.advanceUntilIdle()
        assertTrue(coordinator.trackingState.value is TrackingState.Running)

        coordinator.stopTracking()
        assertEquals(TrackingState.Stopped, coordinator.trackingState.value)

        // Calling stop again when Stopped is idempotent
        coordinator.stopTracking()
        assertEquals(TrackingState.Stopped, coordinator.trackingState.value)
    }

    @Test
    fun `stream error transitions to TrackingState Error`() = runTest {
        val fakeSource = FakeDriverLocationSource().apply {
            errorToThrow = IllegalStateException("Location provider disabled")
        }
        val coordinator = DriverTrackingCoordinator(fakeSource)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(testScope, sessionId = "test-session-3")
        testScheduler.advanceUntilIdle()

        val state = coordinator.trackingState.value
        assertTrue("State should be Error on stream failure", state is TrackingState.Error)
        val errorState = state as TrackingState.Error
        assertTrue(errorState.message.contains("Location provider disabled"))
    }

    @Test
    fun `normal empty stream completion transitions Running to Stopped`() = runTest {
        val fakeSource = FakeDriverLocationSource().apply {
            finiteFlow = emptyFlow()
        }
        val coordinator = DriverTrackingCoordinator(fakeSource)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(testScope, sessionId = "test-session-empty")
        testScheduler.advanceUntilIdle()

        assertEquals(
            "Empty stream completion must transition Running to Stopped",
            TrackingState.Stopped,
            coordinator.trackingState.value
        )
    }

    @Test
    fun `normal finite stream completion transitions Running to Stopped after emitting samples`() = runTest {
        val sample = LocationSample(
            messageId = "msg-finite-1",
            deviceSessionId = "test-session-finite",
            sequenceNo = 0L,
            latitude = 10.762622,
            longitude = 106.660172,
            capturedAt = 1700000000000L,
            accuracyMeters = 4.0f
        )
        val fakeSource = FakeDriverLocationSource().apply {
            finiteFlow = flowOf(sample)
        }
        val coordinator = DriverTrackingCoordinator(fakeSource)
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(testScope, sessionId = "test-session-finite")
        testScheduler.advanceUntilIdle()

        assertEquals(sample, coordinator.lastSample.value)
        assertEquals(
            "Completed finite stream must transition Running to Stopped",
            TrackingState.Stopped,
            coordinator.trackingState.value
        )
    }

    @Test
    fun `tracking UI uses the server grant id when a provider is wired`() = runTest {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(
            fakeSource,
            sessionIdProvider = { "98f48e36-a986-4926-86a3-f1bb90b6e83c" }
        )
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        coordinator.startTracking(testScope)
        testScheduler.advanceUntilIdle()

        val running = coordinator.trackingState.value as TrackingState.Running
        assertEquals("98f48e36-a986-4926-86a3-f1bb90b6e83c", running.sessionId)
    }

    @Test
    fun `missing server grant fails closed instead of inventing a session`() = runTest {
        val fakeSource = FakeDriverLocationSource()
        val coordinator = DriverTrackingCoordinator(fakeSource, sessionIdProvider = { null })
        val testScope = TestScope(StandardTestDispatcher(testScheduler))

        assertTrue(coordinator.startTracking(testScope))
        testScheduler.advanceUntilIdle()

        val state = coordinator.trackingState.value
        assertTrue("No local UUID may stand in for a missing grant", state is TrackingState.Error)
        assertTrue((state as TrackingState.Error).message.contains("session grant"))
        assertNull(coordinator.lastSample.value)
    }
}
