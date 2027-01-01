package dev.ridehailing.mobile.presentation.toi

import org.junit.Assert.assertEquals
import org.junit.Test

class ToiAppVersionTest {

    @Test
    fun `release version is shown as is`() {
        assertEquals("1.0.0", displayVersion("1.0.0"))
    }

    @Test
    fun `build suffix is not shown`() {
        assertEquals("1.0.0", displayVersion("1.0.0-qa-local"))
    }

    @Test
    fun `missing version is blank`() {
        assertEquals("", displayVersion(null))
    }
}
