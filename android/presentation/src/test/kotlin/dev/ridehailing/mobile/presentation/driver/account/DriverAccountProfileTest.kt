package dev.ridehailing.mobile.presentation.driver.account

import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Account identity is rendered from real session/profile values only. Missing
 * values must stay an explicit placeholder instead of an invented name.
 */
class DriverAccountProfileTest {

    @Test
    fun `full name derives two initials`() {
        assertEquals("NM", driverInitials("Nguyễn Minh"))
    }

    @Test
    fun `single name derives one initial`() {
        assertEquals("M", driverInitials("  Minh  "))
    }

    @Test
    fun `missing name falls back to the brand initial`() {
        assertEquals("T", driverInitials(null))
        assertEquals("T", driverInitials("   "))
    }

    @Test
    fun `real profile value is trimmed and preserved`() {
        assertEquals("Nguyễn Minh", accountProfileValue("  Nguyễn Minh  "))
    }

    @Test
    fun `missing profile value is updated-soon placeholder`() {
        assertEquals("Đang cập nhật", accountProfileValue(null))
        assertEquals("Đang cập nhật", accountProfileValue("   "))
    }

    @Test
    fun `account status polls every thirty seconds`() {
        assertEquals(30.seconds, DriverAccountRefreshInterval)
    }
}
