package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.RideReceiptDto
import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `reviewRequired` is a new additive wire field on two contracts:
 * `payment.reviewRequired` on the rider receipt and `reviewRequired` on the
 * driver trip snapshot.
 *
 * These tests prove the Android side is genuinely backward compatible rather
 * than assumed to be: [HttpClientFactory.defaultJson] sets
 * `ignoreUnknownKeys = true`, and the DTO members declare an explicit
 * `= false` default, so a payload from a backend that predates the field still
 * parses and never invents a review condition.
 */
class PaymentReviewFlagMappingTest {

    private val json = HttpClientFactory.defaultJson

    private fun receiptBody(payment: String) = """
        {
          "tripId": "44444444-4444-4444-4444-444444444444",
          "state": "COMPLETED",
          "serviceTier": "MOTORBIKE",
          "paymentMethod": "CASH",
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "distanceKm": 7.17,
          "fare": {
            "fareMinor": 120000, "tipMinor": 0, "discountMinor": 0,
            "totalMinor": 120000, "chargedMinor": 0, "currency": "VND"
          },
          "payment": $payment,
          "driverId": "driver-a",
          "requestedAt": "2026-12-01T11:30:00Z",
          "completedAt": "2026-12-01T11:45:00Z"
        }
    """.trimIndent()

    private fun snapshotBody(extra: String) = """
        {
          "tripId": "55555555-5555-5555-5555-555555555555",
          "state": "COMPLETED",
          "statusVersion": 7,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 120000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-12-01T11:30:00Z"},
          "matchingRound": 1,
          "assignedDriverId": "driver-a",
          "isPaymentAuthorized": true,
          "serviceTier": "MOTORBIKE",
          "paymentMethod": "CASH",
          "paymentStatus": "CASH_PENDING_COLLECTION",
          "createdAt": "2026-12-01T11:30:00Z",
          "lastUpdatedAt": "2026-12-01T11:45:00Z"$extra
        }
    """.trimIndent()

    // ---- rider receipt -------------------------------------------------

    @Test
    fun receiptWithoutTheFieldParsesAndReportsNoReview() {
        // Exact legacy shape: no `reviewRequired` member at all.
        val dto = json.decodeFromString<RideReceiptDto>(
            receiptBody("""{"method": "CASH", "authorized": false, "status": "CASH_PENDING_COLLECTION"}""")
        )
        assertFalse(dto.payment.reviewRequired)
        assertFalse(RideProductMapper.toDomain(dto).paymentReviewRequired)
    }

    @Test
    fun receiptWithTheFieldSurfacesTheReviewBesideTheCashStatus() {
        val dto = json.decodeFromString<RideReceiptDto>(
            receiptBody(
                """{"method": "CASH", "authorized": false, "status": "CASH_PENDING_COLLECTION", "reviewRequired": true}"""
            )
        )
        assertTrue(dto.payment.reviewRequired)
        val receipt = RideProductMapper.toDomain(dto)
        assertTrue(receipt.paymentReviewRequired)
        // The money status is untouched: the attestation truth still wins.
        assertFalse(receipt.paymentStatus == "REQUIRES_REVIEW")
    }

    @Test
    fun anUnknownFutureMemberDoesNotBreakReceiptParsing() {
        // Proves the JSON config really is ignoreUnknownKeys: a later backend
        // adding another member must not break this client.
        val dto = json.decodeFromString<RideReceiptDto>(
            receiptBody(
                """{"method": "CASH", "authorized": false, "status": "CASH_PENDING_COLLECTION",
                    "reviewRequired": true, "someFutureMember": {"nested": 1}}"""
            )
        )
        assertTrue(dto.payment.reviewRequired)
    }

    // ---- driver trip snapshot ------------------------------------------

    @Test
    fun snapshotWithoutTheFieldParsesAndReportsNoReview() {
        val dto = json.decodeFromString<TripSnapshotDto>(snapshotBody(""))
        assertFalse(dto.reviewRequired)
        assertFalse(TripSnapshotMapper.toDomain(dto).paymentReviewRequired)
    }

    @Test
    fun snapshotWithTheFieldKeepsCashAttestationAndAddsTheReview() {
        val dto = json.decodeFromString<TripSnapshotDto>(
            snapshotBody(""",
          "reviewRequired": true""")
        )
        assertTrue(dto.reviewRequired)
        val snapshot = TripSnapshotMapper.toDomain(dto)
        assertTrue(snapshot.paymentReviewRequired)
        // The CASH money state stays the attestation state; it is not replaced.
        assertTrue(
            snapshot.paymentReceiptState is
                dev.ridehailing.mobile.domain.trip.PaymentReceiptState.CashPendingCollection
        )
    }
}
