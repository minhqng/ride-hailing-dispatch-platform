package dev.ridehailing.mobile.presentation.rider.account

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The account header may only repeat a session display name supplied by
 * composition. These proofs keep the fallback brand copy and initials stable;
 * no test supplies a fabricated profile.
 */
class RiderAccountFormattingTest {

    @Test
    fun `missing or blank display names use the TỚI account fallback`() {
        assertEquals("Tài khoản TỚI", accountDisplayName(null))
        assertEquals("Tài khoản TỚI", accountDisplayName(""))
        assertEquals("Tài khoản TỚI", accountDisplayName("   "))
        assertEquals("TỚI", accountInitials(null))
        assertEquals("TỚI", accountInitials("   "))
    }

    @Test
    fun `a real display name is trimmed and reduced to two initials`() {
        assertEquals("Nguyễn An", accountDisplayName("  Nguyễn An  "))
        assertEquals("NA", accountInitials("  Nguyễn An  "))
        assertEquals("NA", accountInitials("nguyễn an"))
    }

    @Test
    fun `a single word name keeps one initial`() {
        assertEquals("An", accountDisplayName(" An "))
        assertEquals("A", accountInitials(" An "))
    }
}
