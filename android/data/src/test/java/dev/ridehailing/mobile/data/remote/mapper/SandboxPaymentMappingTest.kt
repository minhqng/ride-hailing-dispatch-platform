package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.RideReceiptDto
import dev.ridehailing.mobile.data.remote.dto.SandboxPaymentDto
import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.SandboxPaymentStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mapping proofs for the internal mock PSP (sandbox) wire extension:
 * `onlinePaid` / `onlinePaidAt` on Trip snapshots and the sandbox session DTO.
 *
 * Invariants: absent/null means "not paid"; ONLINE_PAID takes precedence over
 * cash collection; an unknown status is never PAID.
 */
class SandboxPaymentMappingTest {

    private val json = HttpClientFactory.defaultJson

    private fun snapshotBody(
        onlinePaid: Boolean = true,
        onlinePaidAt: String? = "2026-12-08T12:00:00Z",
        cashCollected: Boolean = true,
        paymentStatus: String = "ONLINE_PAID"
    ): String = """
        {
          "tripId": "11111111-1111-1111-1111-111111111111",
          "state": "COMPLETED",
          "statusVersion": 9,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 156545, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-12-08T11:50:00Z"},
          "matchingRound": 1,
          "assignedDriverId": "driver-1",
          "reservationId": "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
          "isPaymentAuthorized": true,
          "createdAt": "2026-12-08T11:50:00Z",
          "lastUpdatedAt": "2026-12-08T12:00:00Z",
          "paymentMethod": "CASH",
          "paymentStatus": "$paymentStatus",
          "cashCollected": $cashCollected,
          "cashCollectedAt": "2026-12-08T11:59:00Z",
          "onlinePaid": $onlinePaid,
          "onlinePaidAt": ${onlinePaidAt?.let { "\"$it\"" } ?: "null"}
        }
    """.trimIndent()

    @Test
    fun `onlinePaid and paid time map through and beat cash collection`() {
        val domain = TripSnapshotMapper.toDomain(
            json.decodeFromString<TripSnapshotDto>(snapshotBody())
        )

        assertTrue(domain.onlinePaid)
        assertEquals("2026-12-08T12:00:00Z", domain.onlinePaidAt)
        assertTrue(domain.paymentReceiptState is PaymentReceiptState.OnlinePaid)
        assertEquals(
            "2026-12-08T12:00:00Z",
            (domain.paymentReceiptState as PaymentReceiptState.OnlinePaid).paidAt
        )
    }

    @Test
    fun `absent onlinePaid is unpaid and never invents a paid state`() {
        val domain = TripSnapshotMapper.toDomain(
            json.decodeFromString<TripSnapshotDto>(
                snapshotBody(
                    onlinePaid = false,
                    onlinePaidAt = null,
                    cashCollected = false,
                    paymentStatus = "CASH_PENDING_COLLECTION"
                )
            )
        )

        assertFalse(domain.onlinePaid)
        assertNull(domain.onlinePaidAt)
        assertEquals(PaymentReceiptState.CashPendingCollection, domain.paymentReceiptState)
    }

    @Test
    fun `legacy payload without the onlinePaid fields stays unpaid`() {
        val legacy = """
            {
              "tripId": "11111111-1111-1111-1111-111111111111",
              "state": "IN_PROGRESS",
              "statusVersion": 3,
              "pickup": {"latitude": 10.772, "longitude": 106.698},
              "dropoff": {"latitude": 10.818, "longitude": 106.652},
              "fare": {"amountMinor": 156545, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-12-08T11:50:00Z"},
              "matchingRound": 0,
              "createdAt": "2026-12-08T11:50:00Z",
              "lastUpdatedAt": "2026-12-08T11:55:00Z"
            }
        """.trimIndent()
        val domain = TripSnapshotMapper.toDomain(json.decodeFromString<TripSnapshotDto>(legacy))

        assertFalse(domain.onlinePaid)
        assertNull(domain.onlinePaidAt)
    }

    @Test
    fun `sandbox session maps every canonical status and none`() {
        val pending = SandboxPaymentMapper.toDomain(
            json.decodeFromString<SandboxPaymentDto>(
                """
                {
                  "sessionId": "sess-1",
                  "status": "PENDING",
                  "amountMinor": 156545,
                  "currency": "VND",
                  "expiresAt": "2026-12-08T12:00:00Z",
                  "checkoutUrl": "https://host/sandbox/checkout/sess-1",
                  "paidAt": null
                }
                """.trimIndent()
            )
        )
        assertEquals(SandboxPaymentStatus.PENDING, pending.status)
        assertEquals("sess-1", pending.sessionId)
        assertEquals(156545L, pending.amountMinor)
        assertEquals("VND", pending.currency)
        assertEquals("https://host/sandbox/checkout/sess-1", pending.checkoutUrl)
        assertNull(pending.paidAt)

        val none = SandboxPaymentMapper.toDomain(
            json.decodeFromString<SandboxPaymentDto>("""{"status":"NONE"}""")
        )
        assertEquals(SandboxPaymentStatus.NONE, none.status)
        assertNull(none.sessionId)
        assertNull(none.checkoutUrl)
    }

    @Test
    fun `unknown sandbox status is never treated as paid`() {
        assertEquals(SandboxPaymentStatus.UNKNOWN, SandboxPaymentMapper.toStatus("SOMETHING_NEW"))
        assertEquals(SandboxPaymentStatus.PAID, SandboxPaymentMapper.toStatus("paid"))
        assertEquals(SandboxPaymentStatus.CANCELLED, SandboxPaymentMapper.toStatus("CANCELLED"))
        assertEquals(SandboxPaymentStatus.EXPIRED, SandboxPaymentMapper.toStatus("EXPIRED"))
    }

    @Test
    fun `receipt onlinePaid and paid time map next to the cash fields`() {
        val dto = json.decodeFromString<RideReceiptDto>(
            """
            {
              "tripId": "t1",
              "state": "COMPLETED",
              "serviceTier": "CAR",
              "paymentMethod": "CASH",
              "pickup": {"latitude": 10.772, "longitude": 106.698},
              "dropoff": {"latitude": 10.818, "longitude": 106.652},
              "distanceKm": 3.2,
              "fare": {
                "fareMinor": 156545, "tipMinor": 0, "discountMinor": 0,
                "totalMinor": 156545, "chargedMinor": 156545, "currency": "VND"
              },
              "payment": {"method": "CASH", "authorized": true, "status": "ONLINE_PAID"},
              "requestedAt": "2026-12-08T11:50:00Z",
              "onlinePaid": true,
              "onlinePaidAt": "2026-12-08T12:00:00Z"
            }
            """.trimIndent()
        )
        val receipt = RideProductMapper.toDomain(dto)

        assertTrue(receipt.onlinePaid)
        assertEquals("2026-12-08T12:00:00Z", receipt.onlinePaidAt)
        assertEquals("ONLINE_PAID", receipt.paymentStatus)
    }
}
