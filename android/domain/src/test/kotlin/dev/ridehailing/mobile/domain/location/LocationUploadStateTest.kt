package dev.ridehailing.mobile.domain.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationUploadStateTest {

    @Test
    fun `locationUploadState variants instantiate correctly`() {
        val idle = LocationUploadState.Idle
        org.junit.Assert.assertNotNull(idle)

        val buffering = LocationUploadState.Buffering(count = 5)
        assertEquals(5, buffering.count)

        val unavailable = LocationUploadState.Unavailable("Custom unavailable reason")
        assertEquals("Custom unavailable reason", unavailable.reason)

        val failed = LocationUploadState.Failed("Network timeout")
        assertEquals("Network timeout", failed.message)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `negative count in Buffering throws IllegalArgumentException`() {
        LocationUploadState.Buffering(count = -1)
    }
}
