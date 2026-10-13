package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.domain.location.LocationSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedLocationBufferTest {

    private fun sample(
        seq: Long,
        lat: Double = 10.76,
        lon: Double = 106.68,
        session: String = "session-1",
        msgId: String = "msg-$seq"
    ) = LocationSample(
        messageId = msgId,
        deviceSessionId = session,
        sequenceNo = seq,
        latitude = lat,
        longitude = lon,
        capturedAt = 1700000000000L + seq * 1000L,
        accuracyMeters = 5.0f
    )

    @Test
    fun `default capacity is 50`() {
        val buffer = BoundedLocationBuffer()
        assertEquals(50, buffer.maxCapacity)
    }

    @Test
    fun `enqueue respects capacity and evicts oldest sample on overflow`() {
        val buffer = BoundedLocationBuffer(maxCapacity = 3)
        assertTrue(buffer.enqueue(sample(seq = 1, lat = 10.1, lon = 106.1)))
        assertTrue(buffer.enqueue(sample(seq = 2, lat = 10.2, lon = 106.2)))
        assertTrue(buffer.enqueue(sample(seq = 3, lat = 10.3, lon = 106.3)))
        assertEquals(3, buffer.size)
        assertTrue(buffer.isFull)

        // Overflow: 4th sample should evict sample 1
        assertTrue(buffer.enqueue(sample(seq = 4, lat = 10.4, lon = 106.4)))
        assertEquals(3, buffer.size)

        val drained = buffer.drain()
        assertEquals(3, drained.size)
        assertEquals(2L, drained[0].sequenceNo)
        assertEquals(3L, drained[1].sequenceNo)
        assertEquals(4L, drained[2].sequenceNo)
    }

    @Test
    fun `capacity upper bound strictly enforced up to 50 items`() {
        val buffer = BoundedLocationBuffer(maxCapacity = 50)
        for (i in 1..65) {
            buffer.enqueue(sample(seq = i.toLong(), lat = 10.0 + i * 0.001, lon = 106.0 + i * 0.001))
        }
        assertEquals(50, buffer.size)
        val drained = buffer.drain()
        assertEquals(50, drained.size)
        assertEquals(16L, drained.first().sequenceNo)
        assertEquals(65L, drained.last().sequenceNo)
    }

    @Test
    fun `conflates consecutive stationary telemetry in same session`() {
        val buffer = BoundedLocationBuffer(maxCapacity = 10)
        // Sample 1 at coordinates A
        buffer.enqueue(sample(seq = 1, lat = 10.762, lon = 106.682))
        assertEquals(1, buffer.size)

        // Sample 2 at identical coordinates A
        buffer.enqueue(sample(seq = 2, lat = 10.762, lon = 106.682, msgId = "msg-2-new"))
        // Size must NOT increase because stationary duplicate was conflated
        assertEquals(1, buffer.size)

        val current = buffer.peek()
        assertNotNull(current)
        assertEquals(2L, current!!.sequenceNo)
        assertEquals("msg-2-new", current.messageId)

        // Sample 3 at moved coordinates B
        buffer.enqueue(sample(seq = 3, lat = 10.765, lon = 106.685))
        assertEquals(2, buffer.size)
    }

    @Test
    fun `preserves monotonic FIFO ordering and sample messageId`() {
        val buffer = BoundedLocationBuffer(maxCapacity = 5)
        buffer.enqueue(sample(seq = 10, lat = 10.1, lon = 106.1, msgId = "stable-msg-10"))
        buffer.enqueue(sample(seq = 11, lat = 10.2, lon = 106.2, msgId = "stable-msg-11"))
        buffer.enqueue(sample(seq = 12, lat = 10.3, lon = 106.3, msgId = "stable-msg-12"))

        val first = buffer.dequeue()
        assertEquals(10L, first?.sequenceNo)
        assertEquals("stable-msg-10", first?.messageId)

        val second = buffer.dequeue()
        assertEquals(11L, second?.sequenceNo)
        assertEquals("stable-msg-11", second?.messageId)

        val third = buffer.dequeue()
        assertEquals(12L, third?.sequenceNo)
        assertEquals("stable-msg-12", third?.messageId)

        assertNull(buffer.dequeue())
        assertTrue(buffer.isEmpty)
    }

    @Test
    fun `clear empties buffer`() {
        val buffer = BoundedLocationBuffer(maxCapacity = 5)
        buffer.enqueue(sample(seq = 1, lat = 10.1, lon = 106.1))
        buffer.enqueue(sample(seq = 2, lat = 10.2, lon = 106.2))
        assertFalse(buffer.isEmpty)
        buffer.clear()
        assertTrue(buffer.isEmpty)
        assertEquals(0, buffer.size)
    }

    @Test
    fun `prependAll preserves FIFO with new arrivals behind retained batch`() {
        val buffer = BoundedLocationBuffer(maxCapacity = 5)
        buffer.enqueue(sample(seq = 1, lat = 10.1, lon = 106.1))
        buffer.enqueue(sample(seq = 2, lat = 10.2, lon = 106.2))
        val pending = buffer.drain()
        assertEquals(0, buffer.size)
        // New arrival during flush.
        buffer.enqueue(sample(seq = 4, lat = 10.4, lon = 106.4))
        // Retain failed + unattempted [1,2] at front; new [4] stays behind.
        buffer.prependAll(pending)
        val drained = buffer.drain()
        assertEquals(3, drained.size)
        assertEquals(1L, drained[0].sequenceNo)
        assertEquals(2L, drained[1].sequenceNo)
        assertEquals(4L, drained[2].sequenceNo)
    }

    @Test
    fun `prependAll respects bound by dropping newest`() {
        val buffer = BoundedLocationBuffer(maxCapacity = 3)
        buffer.enqueue(sample(seq = 10, lat = 10.1, lon = 106.1))
        buffer.enqueue(sample(seq = 11, lat = 10.2, lon = 106.2))
        buffer.enqueue(sample(seq = 12, lat = 10.3, lon = 106.3))
        // Retain [1,2] at front over full [10,11,12]: newest dropped to keep bound.
        buffer.prependAll(
            listOf(
                sample(seq = 1, lat = 9.1, lon = 105.1),
                sample(seq = 2, lat = 9.2, lon = 105.2)
            )
        )
        assertEquals(3, buffer.size)
        val drained = buffer.drain()
        assertEquals(1L, drained[0].sequenceNo)
        assertEquals(2L, drained[1].sequenceNo)
        assertEquals(10L, drained[2].sequenceNo)
    }
}
