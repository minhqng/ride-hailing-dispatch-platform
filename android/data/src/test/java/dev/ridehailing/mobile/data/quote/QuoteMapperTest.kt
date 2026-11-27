package dev.ridehailing.mobile.data.quote

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire-to-domain proofs for the quote contract. Every monetary field is
 * asserted verbatim; absent promo and membership projections must stay null
 * rather than being replaced by a synthetic code, tier or discount.
 */
class QuoteMapperTest {

    private fun pricing(
        promoCode: String? = "RIDE20",
        membershipTier: String? = "GOLD",
        membershipDiscountMinor: Long? = 15_000L
    ) = QuotePricingDto(
        priceVersion = "p1-v1",
        currency = "VND",
        baseMinor = 20_000L,
        distanceMinor = 35_000L,
        timeMinor = 8_000L,
        bookingMinor = 5_000L,
        tollMinor = 0L,
        parkingMinor = 0L,
        waitingMinor = 0L,
        subtotalMinor = 68_000L,
        minFareAdjustmentMinor = 0L,
        surgeMinor = 6_000L,
        surgeMultiplier = 1.1,
        promoCode = promoCode,
        promoDiscountMinor = if (promoCode == null) 0L else 10_000L,
        taxMinor = 5_800L,
        taxMode = "INCLUDED",
        commissionMinor = 12_000L,
        driverNetMinor = 56_000L,
        totalMinor = 49_000L,
        distanceMeters = 4_300.0,
        durationSeconds = 660.0,
        distanceSource = "VALHALLA",
        membershipTier = membershipTier,
        membershipDiscountMinor = membershipDiscountMinor
    )

    private fun dto(
        pricing: QuotePricingDto = pricing(),
        promoCode: String? = "RIDE20"
    ) = RideQuoteDto(
        quoteId = "7f1d7c8e-1b2a-4c3d-9e4f-0123456789ab",
        fare = QuoteFareDto(
            amountMinor = 49_000L,
            currency = "VND",
            priceVersion = "p1-v1",
            frozenAt = "2026-11-27T08:00:00.1234567+07:00"
        ),
        distanceKm = 4.3,
        etaMinutes = 11,
        expiresAt = "2026-11-27T08:05:00Z",
        quoteVersion = "quote-v2",
        pricing = pricing,
        promoCode = promoCode,
        distanceSource = "VALHALLA"
    )

    @Test
    fun `maps every fare and pricing field from the server payload`() {
        val quote = QuoteMapper.toDomain(dto())

        assertEquals("7f1d7c8e-1b2a-4c3d-9e4f-0123456789ab", quote.quoteId)
        assertEquals(49_000L, quote.fareAmountMinor)
        assertEquals("VND", quote.currency)
        assertEquals("p1-v1", quote.priceVersion)
        assertEquals(Instant.parse("2026-11-27T01:00:00.1234567Z"), quote.frozenAt)
        assertEquals(4.3, quote.distanceKm, 0.0001)
        assertEquals(11, quote.etaMinutes)
        assertEquals(Instant.parse("2026-11-27T08:05:00Z"), quote.expiresAt)
        assertEquals("quote-v2", quote.quoteVersion)
        assertEquals("RIDE20", quote.promoCode)
        assertEquals("VALHALLA", quote.distanceSource)

        val pricing = quote.pricing
        assertEquals(20_000L, pricing.baseMinor)
        assertEquals(35_000L, pricing.distanceMinor)
        assertEquals(8_000L, pricing.timeMinor)
        assertEquals(5_000L, pricing.bookingMinor)
        assertEquals(0L, pricing.tollMinor)
        assertEquals(0L, pricing.parkingMinor)
        assertEquals(0L, pricing.waitingMinor)
        assertEquals(68_000L, pricing.subtotalMinor)
        assertEquals(0L, pricing.minFareAdjustmentMinor)
        assertEquals(6_000L, pricing.surgeMinor)
        assertEquals(1.1, pricing.surgeMultiplier, 0.0001)
        assertEquals("RIDE20", pricing.promoCode)
        assertEquals(10_000L, pricing.promoDiscountMinor)
        assertEquals(5_800L, pricing.taxMinor)
        assertEquals("INCLUDED", pricing.taxMode)
        assertEquals(12_000L, pricing.commissionMinor)
        assertEquals(56_000L, pricing.driverNetMinor)
        assertEquals(49_000L, pricing.totalMinor)
        assertEquals(4_300.0, pricing.distanceMeters, 0.0001)
        assertEquals(660.0, pricing.durationSeconds, 0.0001)
        assertEquals("VALHALLA", pricing.distanceSource)
        assertEquals("GOLD", pricing.membershipTier)
        assertEquals(15_000L, pricing.membershipDiscountMinor)
    }

    @Test
    fun `null promo and membership projections stay null with zero discount`() {
        val quote = QuoteMapper.toDomain(
            dto(
                pricing = pricing(
                    promoCode = null,
                    membershipTier = null,
                    membershipDiscountMinor = null
                ),
                promoCode = null
            )
        )

        assertNull(quote.promoCode)
        assertNull(quote.pricing.promoCode)
        assertNull(quote.pricing.membershipTier)
        assertEquals(0L, quote.pricing.membershipDiscountMinor)
        assertEquals(0L, quote.pricing.promoDiscountMinor)
    }

    @Test
    fun `blank optional fields are treated as absent`() {
        val quote = QuoteMapper.toDomain(
            dto(
                pricing = pricing(
                    promoCode = " ",
                    membershipTier = "",
                    membershipDiscountMinor = 0L
                ),
                promoCode = ""
            )
        )

        assertNull(quote.promoCode)
        assertNull(quote.pricing.promoCode)
        assertNull(quote.pricing.membershipTier)
    }

    @Test
    fun `create ride request serializes quoteId and promoCode`() {
        val body = dev.ridehailing.mobile.data.remote.dto.CreateRideRequestDto(
            pickup = dev.ridehailing.mobile.data.remote.dto.GeoDto(10.772, 106.698),
            dropoff = dev.ridehailing.mobile.data.remote.dto.GeoDto(10.818, 106.652),
            serviceTier = "CAR",
            paymentMethod = "CASH",
            quoteId = "7f1d7c8e-1b2a-4c3d-9e4f-0123456789ab",
            promoCode = "RIDE20"
        )
        val encoded = dev.ridehailing.mobile.data.remote.client.HttpClientFactory.defaultJson
            .encodeToString(
                dev.ridehailing.mobile.data.remote.dto.CreateRideRequestDto.serializer(),
                body
            )

        assertTrue(encoded.contains("\"quoteId\":\"7f1d7c8e-1b2a-4c3d-9e4f-0123456789ab\""))
        assertTrue(encoded.contains("\"promoCode\":\"RIDE20\""))
    }
}
