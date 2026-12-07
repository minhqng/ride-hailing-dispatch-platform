package dev.ridehailing.mobile.presentation.navigation.production

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Contract for the DriverHome presentation mode that the production shell stores
 * per DriverHome back-stack entry.
 *
 * [driverHomeMode] reads the mode by [DriverHomeMode.name], so a renamed entry
 * silently degrades every Driver back into the overview; these cases pin the
 * persisted names and the two SavedStateHandle keys. The absent-key fallback to
 * [DriverHomeMode.OVERVIEW] itself needs a `NavBackStackEntry`, whose only public
 * constructor requires a `Context` and a `Bundle`, so it is covered by the
 * instrumentation host rather than here.
 */
class DriverHomeModeContractTest {

    @Test
    fun `the shell offers exactly the overview and the dispatch workspace`() {
        assertEquals(
            listOf(DriverHomeMode.OVERVIEW, DriverHomeMode.FIND_RIDER),
            DriverHomeMode.entries
        )
    }

    @Test
    fun `persisted mode names stay stable`() {
        // requestDriverHomeMode writes mode.name and driverHomeMode matches on it;
        // renaming an entry would reset a Driver's saved mode without any error.
        assertEquals("OVERVIEW", DriverHomeMode.OVERVIEW.name)
        assertEquals("FIND_RIDER", DriverHomeMode.FIND_RIDER.name)
    }

    @Test
    fun `the mode key cannot collide with the find-rider request token`() {
        assertNotEquals(FIND_RIDER_REQUEST_KEY, DRIVER_HOME_MODE_KEY)
    }
}
