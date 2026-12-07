package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.RideReceiptDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Adjudication proof for the residual finding "`priceVersion` /
 * `minFareAdjustmentMinor` are declared by Android but never emitted by the
 * backend, so the legacy-price note is dead code".
 *
 * That premise is false for the receipt: `RiderProductEndpoints` always sets
 * `Pricing = PricingBreakdownDto.From(domain.Fare)`, and `PricingBreakdownDto`
 * (TripContracts.cs:20-45) carries `PriceVersion` and `MinFareAdjustmentMinor`
 * as required members. The receipt therefore emits them **nested under
 * `fare.pricing`**, not at `fare.<name>`, and `RideProductMapper` reads exactly
 * that (`dto.fare.priceVersion ?: dto.fare.pricing?.priceVersion`).
 *
 * These tests decode the real wire shape the server produces — no top-level
 * `fare.priceVersion` / `fare.minFareAdjustmentMinor` — and prove the values
 * reach the domain model, so the legacy-price note and the min-fare line are
 * live rather than dead code.
 */
class ReceiptPricingFieldMappingTest {

    private val json = HttpClientFactory.defaultJson

    /** The shape `RiderProductEndpoints` returns for a completed, priced trip. */
    private fun receiptBody(
        method: String = "CARD",
        status: String = "CAPTURED",
        priceVersion: String = "p1-v1",
        minFareAdjustmentMinor: Long = 12_000L
    ): String = """
        {
          "tripId": "22222222-2222-2222-2222-222222222222",
          "state": "COMPLETED",
          "serviceTier": "CAR",
          "paymentMethod": "$method",
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "distanceKm": 7.17,
          "fare": {
            "fareMinor": 152000,
            "tipMinor": 0,
            "discountMinor": 0,
            "totalMinor": 152000,
            "chargedMinor": 152000,
            "currency": "VND",
            "taxMinor": 10944,
            "taxMode": "INCLUDED",
            "commissionMinor": 30400,
            "driverNetMinor": 110656,
            "pricing": {
              "priceVersion": "$priceVersion",
              "currency": "VND",
              "baseMinor": 20000,
              "distanceMinor": 100000,
              "timeMinor": 20000,
              "bookingMinor": 0,
              "tollMinor": 0,
              "parkingMinor": 0,
              "waitingMinor": 0,
              "subtotalMinor": 140000,
              "minFareAdjustmentMinor": $minFareAdjustmentMinor,
              "surgeMinor": 0,
              "surgeMultiplier": 1.0,
              "promoCode": null,
              "promoDiscountMinor": 0,
              "taxMinor": 10944,
              "taxMode": "INCLUDED",
              "commissionMinor": 30400,
              "driverNetMinor": 110656,
              "totalMinor": 152000,
              "distanceMeters": 7170.0,
              "durationSeconds": 900.0,
              "distanceSource": "HAVERSINE",
              "membershipTier": "NONE",
              "membershipDiscountMinor": 0
            },
            "grossBeforeDiscountMinor": 140000,
            "membershipDiscountMinor": 0,
            "tipStatus": "NONE"
          },
          "payment": {"method": "$method", "authorized": true, "status": "$status"},
          "driverId": "driver-a",
          "requestedAt": "2026-12-01T11:30:00Z",
          "completedAt": "2026-12-01T11:45:00Z"
        }
    """.trimIndent()

    @Test
    fun nestedPricingPriceVersionReachesTheDomainReceipt() {
        val dto = json.decodeFromString<RideReceiptDto>(receiptBody())
        // The wire carries it only under fare.pricing.
        assertNull("the server does not emit fare.priceVersion", dto.fare.priceVersion)
        assertEquals("p1-v1", dto.fare.pricing?.priceVersion)

        val receipt = RideProductMapper.toDomain(dto)
        assertEquals("p1-v1", receipt.priceVersion)
    }

    @Test
    fun legacyPriceVersionReachesTheDomainReceipt() {
        // "p0-v1*" rows carry no breakdown; the presentation layer keys its
        // legacy-price note off this exact value.
        val dto = json.decodeFromString<RideReceiptDto>(receiptBody(priceVersion = "p0-v1-car"))
        val receipt = RideProductMapper.toDomain(dto)
        assertEquals("p0-v1-car", receipt.priceVersion)
    }

    @Test
    fun nestedPricingMinFareAdjustmentReachesTheDomainReceipt() {
        val dto = json.decodeFromString<RideReceiptDto>(receiptBody(minFareAdjustmentMinor = 12_000L))
        assertNull("the server does not emit fare.minFareAdjustmentMinor", dto.fare.minFareAdjustmentMinor)
        assertEquals(12_000L, dto.fare.pricing?.minFareAdjustmentMinor)

        val receipt = RideProductMapper.toDomain(dto)
        assertEquals(12_000L, receipt.minFareAdjustmentMinor)
    }

    @Test
    fun anAbsentPricingBlockStaysAbsentInsteadOfBecomingZero() {
        // Missing-vs-zero: a receipt from a backend that predates the block must
        // not fabricate a price version or a min-fare adjustment of zero.
        val body = """
            {
              "tripId": "33333333-3333-3333-3333-333333333333",
              "state": "COMPLETED",
              "serviceTier": "CAR",
              "paymentMethod": "CASH",
              "pickup": {"latitude": 10.772, "longitude": 106.698},
              "dropoff": {"latitude": 10.818, "longitude": 106.652},
              "distanceKm": 7.17,
              "fare": {
                "fareMinor": 152000, "tipMinor": 0, "discountMinor": 0,
                "totalMinor": 152000, "chargedMinor": 0, "currency": "VND"
              },
              "payment": {"method": "CASH", "authorized": false, "status": "CASH_PENDING_COLLECTION"},
              "requestedAt": "2026-12-01T11:30:00Z",
              "completedAt": "2026-12-01T11:45:00Z"
            }
        """.trimIndent()
        val receipt = RideProductMapper.toDomain(json.decodeFromString<RideReceiptDto>(body))
        assertNull(receipt.priceVersion)
        assertNull(receipt.minFareAdjustmentMinor)
    }
}
