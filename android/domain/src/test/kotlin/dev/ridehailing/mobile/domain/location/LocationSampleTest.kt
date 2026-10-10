package dev.ridehailing.mobile.domain.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LocationSampleTest {

    @Test
    fun validSample_instantiatesSuccessfully() {
        val sample = LocationSample(
            messageId = "msg-123",
            deviceSessionId = "session-abc",
            sequenceNo = 0L,
            latitude = 10.762622,
            longitude = 106.660172,
            capturedAt = 1727950000000L,
            accuracyMeters = 4.5f
        )
        assertEquals("msg-123", sample.messageId)
        assertEquals("session-abc", sample.deviceSessionId)
        assertEquals(0L, sample.sequenceNo)
        assertEquals(10.762622, sample.latitude, 0.000001)
        assertEquals(106.660172, sample.longitude, 0.000001)
        assertEquals(1727950000000L, sample.capturedAt)
        assertEquals(4.5f, sample.accuracyMeters)
    }

    @Test
    fun invalidLatitude_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "msg-1",
                deviceSessionId = "session-1",
                sequenceNo = 1L,
                latitude = 95.0,
                longitude = 100.0,
                capturedAt = 1000L
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "msg-1",
                deviceSessionId = "session-1",
                sequenceNo = 1L,
                latitude = -90.1,
                longitude = 100.0,
                capturedAt = 1000L
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "msg-1",
                deviceSessionId = "session-1",
                sequenceNo = 1L,
                latitude = Double.NaN,
                longitude = 100.0,
                capturedAt = 1000L
            )
        }
    }

    @Test
    fun invalidLongitude_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "msg-1",
                deviceSessionId = "session-1",
                sequenceNo = 1L,
                latitude = 10.0,
                longitude = 180.1,
                capturedAt = 1000L
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "msg-1",
                deviceSessionId = "session-1",
                sequenceNo = 1L,
                latitude = 10.0,
                longitude = -180.1,
                capturedAt = 1000L
            )
        }
    }

    @Test
    fun blankIdentifiers_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "   ",
                deviceSessionId = "session-1",
                sequenceNo = 1L,
                latitude = 10.0,
                longitude = 100.0,
                capturedAt = 1000L
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "msg-1",
                deviceSessionId = "",
                sequenceNo = 1L,
                latitude = 10.0,
                longitude = 100.0,
                capturedAt = 1000L
            )
        }
    }

    @Test
    fun negativeSequenceNo_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "msg-1",
                deviceSessionId = "session-1",
                sequenceNo = -1L,
                latitude = 10.0,
                longitude = 100.0,
                capturedAt = 1000L
            )
        }
    }

    @Test
    fun nonPositiveTimestamp_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException::class.java) {
            LocationSample(
                messageId = "msg-1",
                deviceSessionId = "session-1",
                sequenceNo = 0L,
                latitude = 10.0,
                longitude = 100.0,
                capturedAt = 0L
            )
        }
    }

    @Test
    fun captureConfig_validatesBounds() {
        val config = LocationCaptureConfig(
            intervalMillis = 3000L,
            minDistanceMeters = 2.0f,
            fastestIntervalMillis = 1000L
        )
        assertNotNull(config)

        assertThrows(IllegalArgumentException::class.java) {
            LocationCaptureConfig(intervalMillis = 0L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocationCaptureConfig(intervalMillis = 2000L, fastestIntervalMillis = 3000L)
        }
    }
}
