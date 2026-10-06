package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnavailableDriverLocationUploaderTest {

    private val uploader = UnavailableDriverLocationUploader()

    private fun sample() = LocationSample(
        messageId = "msg-1",
        deviceSessionId = "session-1",
        sequenceNo = 1L,
        latitude = 10.76,
        longitude = 106.68,
        capturedAt = 1700000000000L
    )

    @Test
    fun `uploadState starts in Unavailable without pretending remote success`() {
        val state = uploader.uploadState.value
        assertTrue("uploadState must be Unavailable", state is LocationUploadState.Unavailable)
        assertEquals(
            "Location upload service is currently unavailable.",
            (state as LocationUploadState.Unavailable).reason
        )
    }

    @Test
    fun `enqueueSample returns false without retaining samples in memory`() {
        val result = uploader.enqueueSample(sample())
        assertFalse("Unavailable uploader must reject samples", result)
        // State remains Unavailable
        assertTrue(uploader.uploadState.value is LocationUploadState.Unavailable)
    }
}
