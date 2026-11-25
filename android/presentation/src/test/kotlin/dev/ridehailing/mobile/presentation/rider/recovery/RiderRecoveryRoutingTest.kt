package dev.ridehailing.mobile.presentation.rider.recovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recovery routing table proofs (A-W13-M01, docs/05A §17.3).
 *
 * Every canonical server state has exactly one destination; unknown or null
 * states fail closed; only canonical terminal states clear the recovery marker.
 */
class RiderRecoveryRoutingTest {

    @Test
    fun `every canonical state maps to its documented destination`() {
        val expected = mapOf(
            "MATCHING" to RiderRecoveryDestination.Matching,
            "DRIVER_RESERVED" to RiderRecoveryDestination.Assigned,
            "DRIVER_ACCEPTED" to RiderRecoveryDestination.Assigned,
            "READY_TO_START" to RiderRecoveryDestination.Pickup,
            "IN_PROGRESS" to RiderRecoveryDestination.Live,
            "RECOVERING" to RiderRecoveryDestination.Rescue,
            "COMPLETED" to RiderRecoveryDestination.Receipt,
            "CANCELLED" to RiderRecoveryDestination.Home,
            "MATCH_FAILED" to RiderRecoveryDestination.Home
        )

        expected.forEach { (state, destination) ->
            assertEquals(state, destination, RiderRecoveryRouting.destinationFor(state))
        }
        assertEquals(9, expected.size)
    }

    @Test
    fun `recovering routes to rescue not a terminal destination`() {
        assertEquals(
            RiderRecoveryDestination.Rescue,
            RiderRecoveryRouting.destinationFor("RECOVERING")
        )
        assertFalse(RiderRecoveryRouting.clearsRecoveryMarker("RECOVERING"))
    }

    @Test
    fun `unknown and null states fail closed to no destination`() {
        assertNull(RiderRecoveryRouting.destinationFor("SOMETHING_NEW"))
        assertNull(RiderRecoveryRouting.destinationFor(""))
        assertNull(RiderRecoveryRouting.destinationFor(null))
    }

    @Test
    fun `only canonical terminal states clear the recovery marker`() {
        assertTrue(RiderRecoveryRouting.clearsRecoveryMarker("COMPLETED"))
        assertTrue(RiderRecoveryRouting.clearsRecoveryMarker("CANCELLED"))
        assertTrue(RiderRecoveryRouting.clearsRecoveryMarker("MATCH_FAILED"))

        listOf(
            "MATCHING",
            "DRIVER_RESERVED",
            "DRIVER_ACCEPTED",
            "READY_TO_START",
            "IN_PROGRESS",
            "RECOVERING",
            "UNKNOWN",
            "",
            null
        ).forEach { state ->
            assertFalse("'$state' must not clear the marker", RiderRecoveryRouting.isTerminal(state))
            assertFalse(
                "'$state' must not clear the marker",
                RiderRecoveryRouting.clearsRecoveryMarker(state)
            )
        }
    }
}
