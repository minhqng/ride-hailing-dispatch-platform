package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FixtureDriverLocationUploaderTest {

    private fun sample(seq: Long) = LocationSample(
        messageId = "msg-$seq",
        deviceSessionId = "session-1",
        sequenceNo = seq,
        latitude = 10.76 + seq * 0.001,
        longitude = 106.68 + seq * 0.001,
        capturedAt = 1700000000000L + seq * 1000L
    )

    @Test
    fun `initial state is Idle`() {
        val uploader = FixtureDriverLocationUploader()
        assertEquals(LocationUploadState.Idle, uploader.uploadState.value)
    }

    @Test
    fun `enqueueSample buffers and updates uploadState to Buffering with accurate count`() {
        val uploader = FixtureDriverLocationUploader()
        assertTrue(uploader.enqueueSample(sample(1)))
        assertEquals(LocationUploadState.Buffering(1), uploader.uploadState.value)

        assertTrue(uploader.enqueueSample(sample(2)))
        assertEquals(LocationUploadState.Buffering(2), uploader.uploadState.value)
        assertEquals(2, uploader.buffer.size)
    }
}
