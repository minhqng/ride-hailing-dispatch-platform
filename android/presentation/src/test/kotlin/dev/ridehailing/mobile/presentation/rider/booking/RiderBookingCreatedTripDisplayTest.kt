package dev.ridehailing.mobile.presentation.rider.booking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Display rules for the created-Trip confirmation.
 *
 * The tester bug was a back press after a Rider cancellation resurrecting the
 * pre-booking "Chuyến đi đã tạo" card with a raw "20000 VND" fare. These are
 * the pure predicates the screen uses: the fare goes through the shared
 * formatter, a cancelled Trip has no fare, and a handed-off/cancelled
 * confirmation leaves for Home instead of being shown again.
 */
class RiderBookingCreatedTripDisplayTest {

    @Test
    fun `created fare uses the shared currency formatter`() {
        assertEquals("20.000 ₫", createdTripFareLabel(20_000L, "VND"))
        assertEquals("20.000 ₫", createdTripFareLabel(20_000L, "vnd"))
        assertEquals("20.000 USD", createdTripFareLabel(20_000L, "USD"))
        assertEquals("0 ₫", createdTripFareLabel(0L, "VND"))
        assertFalse(createdTripFareLabel(20_000L, "VND").contains("VND"))
        assertFalse(createdTripFareLabel(20_000L, "VND").contains("20000"))
    }

    @Test
    fun `a cancelled trip never shows a fare`() {
        assertFalse(createdTripShowsFare("CANCELLED"))
        assertFalse(createdTripShowsFare("cancelled"))
        assertTrue(createdTripShowsFare("MATCHING"))
        assertTrue(createdTripShowsFare("COMPLETED"))
        assertTrue(createdTripShowsFare("MATCH_FAILED"))
    }

    @Test
    fun `returning after the trip handoff leaves the confirmation`() {
        // The screen already opened RiderTrip for this id: Back must go Home
        // instead of resurrecting the created-Trip card.
        assertTrue(shouldLeaveCreatedConfirmation("trip-1", "trip-1", "MATCHING"))
        assertTrue(shouldLeaveCreatedConfirmation("trip-1", "trip-1", "COMPLETED"))
        assertTrue(shouldLeaveCreatedConfirmation("trip-1", "trip-1", "CANCELLED"))
    }

    @Test
    fun `a cancelled created trip leaves even when the handoff id was lost`() {
        // Process death can drop the saved handoff id; the terminal server
        // state alone must still prevent the confirmation from returning.
        assertTrue(shouldLeaveCreatedConfirmation("trip-1", "", "CANCELLED"))
        assertTrue(shouldLeaveCreatedConfirmation("trip-1", "trip-other", "cancelled"))
    }

    @Test
    fun `an unhanded live confirmation stays put`() {
        assertFalse(shouldLeaveCreatedConfirmation("trip-1", "", "MATCHING"))
        assertFalse(shouldLeaveCreatedConfirmation("trip-1", "trip-other", "MATCHING"))
        assertFalse(shouldLeaveCreatedConfirmation("", "trip-1", "MATCHING"))
    }
}
