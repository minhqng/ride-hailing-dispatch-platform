package dev.ridehailing.mobile.domain.foundation

import org.junit.Assert.assertEquals
import org.junit.Test

class FoundationTest {
    @Test
    fun `domain module loads and exposes its foundation marker`() {
        assertEquals("foundation", Foundation.STATUS)
    }
}
