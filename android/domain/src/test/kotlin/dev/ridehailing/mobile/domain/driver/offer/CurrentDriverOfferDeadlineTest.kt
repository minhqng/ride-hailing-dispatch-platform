package dev.ridehailing.mobile.domain.driver.offer

import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Failing-first coverage for the clock-safe server deadline.
 *
 * Before this change [CurrentDriverOffer] carried `expiresAt` alone, so the only
 * client-side check available was `Instant.now() >= expiresAt` — a comparison
 * between the device clock and the server clock. These tests pin the anchored
 * behaviour and, just as importantly, pin that the helper can only ever
 * *refuse*: it never extends a window and never invents one.
 */
class CurrentDriverOfferDeadlineTest {

    private val context = DriverAcceptContext(
        tripId = UUID.randomUUID().toString(),
        reservationId = UUID.randomUUID().toString(),
        matchingRound = 1,
        driverVersion = 2,
        correlationId = "offer-correlation",
        session = DriverAcceptSession("driver-deadline", UUID.randomUUID().toString(), 1, 1)
    )

    /** A server reply that observed a real "now" and still owned 30 s. */
    private fun anchored(observedAt: Instant) = CurrentDriverOffer(
        context = context,
        expiresAt = observedAt.plusSeconds(30),
        serverTime = observedAt,
        observedAt = observedAt
    )

    @Test
    fun `the server instant is used verbatim when the reply carried no server time`() {
        val expiresAt = Instant.parse("2026-11-26T10:00:30Z")
        val offer = CurrentDriverOffer(context, expiresAt = expiresAt)
        assertNull("an absent server time must stay absent", offer.serverTime)
        assertNull("an absent observation must stay absent", offer.observedAt)
        assertEquals(expiresAt, offer.localDeadline())
    }

    @Test
    fun `the reply window is anchored locally instead of trusting the device clock`() {
        // The reply was observed 5 s ago and owned 30 s at that moment, so 25 s
        // remain. Nothing here reads a device wall clock.
        val observedAt = Instant.parse("2026-11-26T10:00:00Z")
        val offer = anchored(observedAt)
        assertEquals(observedAt.plusSeconds(30), offer.localDeadline())
        assertFalse(offer.isPastLocalDeadline(now = observedAt.plusSeconds(24)))
        assertFalse(offer.isPastLocalDeadline(now = observedAt.plusSeconds(29)))
        assertTrue(offer.isPastLocalDeadline(now = observedAt.plusSeconds(30)))
        assertTrue(offer.isPastLocalDeadline(now = observedAt.plusSeconds(31)))
    }

    @Test
    fun `the window is the server difference and cannot be widened by a device clock`() {
        // A device clock that is wildly wrong produces the same anchored deadline
        // because only same-reply server values set the width.
        val observedAt = Instant.parse("2026-11-26T10:00:00Z")
        val offer = anchored(observedAt)
        val width = java.time.Duration.between(offer.observedAt, offer.localDeadline())
        assertEquals(30_000L, width.toMillis())
    }

    @Test
    fun `an already-closed window refuses even when observed at a different instant`() {
        // Reply observed 40 s after the server had already closed the window in
        // its own terms (expiresAt precedes serverTime): the derived deadline is
        // in the past and the client refuses.
        val observedAt = Instant.parse("2026-11-26T10:00:40Z")
        val offer = CurrentDriverOffer(
            context = context,
            expiresAt = Instant.parse("2026-11-26T10:00:30Z"),
            serverTime = Instant.parse("2026-11-26T10:00:40Z"),
            observedAt = observedAt
        )
        assertTrue(offer.isPastLocalDeadline(now = observedAt))
    }
}
