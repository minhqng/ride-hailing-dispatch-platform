package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriverOfferFormattingTest {

    @Test
    fun `countdown reads seconds under a minute and pads MM above`() {
        assertEquals("7 giây", formatOfferCountdown(7))
        assertEquals("28 giây", formatOfferCountdown(28))
        assertEquals("59 giây", formatOfferCountdown(59))
        assertEquals("01:30", formatOfferCountdown(90))
        assertEquals("10:00", formatOfferCountdown(600))
        assertEquals("0 giây", formatOfferCountdown(-4))
    }

    @Test
    fun `VND fare follows the app dot-grouping convention`() {
        assertEquals("185.000 ₫", formatOfferFare(185_000, "VND"))
        assertEquals("1.250.000 ₫", formatOfferFare(1_250_000, "vnd"))
    }

    @Test
    fun `foreign fare keeps its real currency code`() {
        assertEquals("12 USD", formatOfferFare(12, "USD"))
        assertEquals("0 USD", formatOfferFare(-3, "USD"))
    }

    @Test
    fun `distance renders metres below one kilometre and comma decimals above`() {
        assertEquals("0 m", formatOfferDistance(0.0))
        assertEquals("850 m", formatOfferDistance(850.0))
        assertEquals("1 km", formatOfferDistance(1_000.0))
        assertEquals("2,4 km", formatOfferDistance(2_400.0))
        assertEquals("2,5 km", formatOfferDistance(2_450.0))
        assertEquals("—", formatOfferDistance(Double.NaN))
        assertEquals("—", formatOfferDistance(-1.0))
    }

    @Test
    fun `eta rounds up to whole minutes without inventing zero`() {
        assertEquals("1 phút", formatOfferEta(0))
        assertEquals("1 phút", formatOfferEta(5))
        assertEquals("1 phút", formatOfferEta(60))
        assertEquals("2 phút", formatOfferEta(61))
        assertEquals("8 phút", formatOfferEta(430))
    }

    @Test
    fun `server deadline is labelled UTC instead of local time`() {
        assertEquals(
            "12:00:30 UTC",
            formatOfferServerDeadline(Instant.parse("2026-11-26T12:00:30Z"))
        )
    }

    @Test
    fun `trip reference is short but never fabricated`() {
        assertEquals("trip-101", shortTripReference("trip-101"))
        assertEquals("12345678", shortTripReference("1234567890"))
        assertEquals("—", shortTripReference("   "))
    }

    @Test
    fun `offer ready keeps optional real trip details and defaults them off`() {
        val ref = DriverOfferRef("trip-real")
        assertNull(DriverOfferUiState.OfferReady(offer = ref).details)

        val details = DriverOfferTripDetails(
            pickupLabel = "Điểm đón thật",
            dropoffLabel = "Điểm trả thật",
            fareAmountMinor = 185_000,
            fareCurrency = "VND",
            distanceMeters = 2_450.0,
            etaSeconds = 430
        )
        val state = DriverOfferUiState.OfferReady(offer = ref, details = details)
        assertEquals(details, state.details)
    }
}
