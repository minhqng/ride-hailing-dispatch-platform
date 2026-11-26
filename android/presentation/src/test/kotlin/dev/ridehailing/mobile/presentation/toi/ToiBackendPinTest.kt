package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.presentation.toi.backend.isValidToiPickupPin
import dev.ridehailing.mobile.presentation.toi.backend.toiOfferSecondsRemaining
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToiBackendPinTest {
    @Test
    fun sixDigits_areValid() {
        assertTrue(isValidToiPickupPin("415064"))
        assertTrue(isValidToiPickupPin("000000"))
    }

    @Test
    fun otherShapes_areRejected() {
        assertFalse(isValidToiPickupPin(""))
        assertFalse(isValidToiPickupPin("41506"))
        assertFalse(isValidToiPickupPin("4150644"))
        assertFalse(isValidToiPickupPin("41506a"))
        assertFalse(isValidToiPickupPin(" 41506"))
        assertFalse(isValidToiPickupPin("41 506"))
    }

    @Test
    fun offerCountdown_usesServerExpiry() {
        val now = Instant.parse("2026-11-27T10:00:00Z").toEpochMilli()
        assertEquals(30, toiOfferSecondsRemaining("2026-11-27T10:00:30Z", now))
        assertEquals(0, toiOfferSecondsRemaining("2026-11-27T09:59:00Z", now))
    }

    @Test
    fun offerCountdown_fallsBackToDemoWindow() {
        assertEquals(15, toiOfferSecondsRemaining(null))
        assertEquals(15, toiOfferSecondsRemaining("not-an-instant"))
    }
}
