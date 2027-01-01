package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DTO/domain mapping tests for the wire extension
 * (TripContracts.cs: assignedDriverId, reservationId, isPaymentAuthorized).
 *
 * The wire contract pins: explicit nulls for absent assignment on new Trips,
 * camelCase names, and backward compatibility with older payloads that carry no
 * assignment fields at all.
 */
class TripSnapshotDtoMappingTest {

    private val json = HttpClientFactory.defaultJson

    private fun snapshotBody(
        state: String = "DRIVER_RESERVED",
        assignedDriverId: String? = "\"driver-assigned\"",
        reservationId: String? = "\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\"",
        isPaymentAuthorized: Boolean = false
    ): String = """
        {
          "tripId": "11111111-1111-1111-1111-111111111111",
          "state": "$state",
          "statusVersion": 5,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 185000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-10-05T09:00:00Z"},
          "matchingRound": 1,
          "assignedDriverId": ${assignedDriverId ?: "null"},
          "reservationId": ${reservationId ?: "null"},
          "isPaymentAuthorized": $isPaymentAuthorized,
          "createdAt": "2026-10-05T09:00:00Z",
          "lastUpdatedAt": "2026-10-05T09:01:00Z"
        }
    """.trimIndent()

    @Test
    fun `assigned payload maps assignment reference and payment flag`() {
        val dto = json.decodeFromString<TripSnapshotDto>(snapshotBody())

        assertEquals("driver-assigned", dto.assignedDriverId)
        assertEquals("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", dto.reservationId)
        assertFalse(dto.isPaymentAuthorized)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertEquals("driver-assigned", domain.assignedDriverId)
        assertEquals("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", domain.reservationId)
        assertFalse(domain.isPaymentAuthorized)
        assertEquals(1, domain.matchingRound)
        assertEquals(5L, domain.statusVersion)
    }

    @Test
    fun `matching payload keeps explicit null assignment`() {
        val dto = json.decodeFromString<TripSnapshotDto>(
            snapshotBody(state = "MATCHING", assignedDriverId = null, reservationId = null)
        )

        assertNull(dto.assignedDriverId)
        assertNull(dto.reservationId)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertNull(domain.assignedDriverId)
        assertNull(domain.reservationId)
    }

    @Test
    fun `legacy payload without assignment fields defaults safely`() {
        val legacy = """
            {
              "tripId": "11111111-1111-1111-1111-111111111111",
              "state": "MATCHING",
              "statusVersion": 1,
              "pickup": {"latitude": 10.772, "longitude": 106.698},
              "dropoff": {"latitude": 10.818, "longitude": 106.652},
              "fare": {"amountMinor": 185000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-10-05T09:00:00Z"},
              "matchingRound": 0,
              "createdAt": "2026-10-05T09:00:00Z",
              "lastUpdatedAt": "2026-10-05T09:00:00Z"
            }
        """.trimIndent()
        val dto = json.decodeFromString<TripSnapshotDto>(legacy)

        assertNull(dto.assignedDriverId)
        assertNull(dto.reservationId)
        assertFalse(dto.isPaymentAuthorized)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertNull(domain.assignedDriverId)
        assertNull(domain.reservationId)
        assertFalse(domain.isPaymentAuthorized)
        assertEquals(185000L, domain.fareAmountMinor)
    }

    @Test
    fun `accepted payload carries authorized payment flag`() {
        val dto = json.decodeFromString<TripSnapshotDto>(
            snapshotBody(state = "READY_TO_START", isPaymentAuthorized = true)
        )

        assertTrue(dto.isPaymentAuthorized)
        assertEquals("driver-assigned", TripSnapshotMapper.toDomain(dto).assignedDriverId)
        assertTrue(TripSnapshotMapper.toDomain(dto).isPaymentAuthorized)
    }

    @Test
    fun `future unknown wire fields are ignored without losing canonical data`() {
        val withFuture = snapshotBody().replace(
            "\"matchingRound\": 1,",
            "\"matchingRound\": 1,\"rescueSummary\": null,\"pickupVerification\": {\"state\": \"PENDING\"},"
        )
        val domain = TripSnapshotMapper.toDomain(json.decodeFromString(withFuture))

        assertEquals("driver-assigned", domain.assignedDriverId)
        assertEquals(1, domain.matchingRound)
        assertEquals(185000L, domain.fareAmountMinor)
    }

    private fun cashBody(
        cashCollected: Boolean,
        cashCollectedAt: String? = null,
        paymentStatus: String = "CASH_PENDING_COLLECTION",
        fact: String? = null
    ): String = """
        {
          "tripId": "11111111-1111-1111-1111-111111111111",
          "state": "COMPLETED",
          "statusVersion": 6,
          "pickup": {"latitude": 10.772, "longitude": 106.698},
          "dropoff": {"latitude": 10.818, "longitude": 106.652},
          "fare": {"amountMinor": 185000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-10-05T09:00:00Z"},
          "matchingRound": 1,
          "assignedDriverId": "driver-assigned",
          "reservationId": "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
          "isPaymentAuthorized": true,
          "createdAt": "2026-10-05T09:00:00Z",
          "lastUpdatedAt": "2026-10-05T09:05:00Z",
          "paymentMethod": "CASH",
          "paymentStatus": "$paymentStatus",
          "cashCollected": $cashCollected,
          "cashCollectedAt": ${cashCollectedAt?.let { "\"$it\"" } ?: "null"},
          "cashCollection": $fact
        }
    """.trimIndent()

    @Test
    fun `cashCollected flag alone maps a completed cash trip to collected`() {
        val dto = json.decodeFromString<TripSnapshotDto>(
            cashBody(
                cashCollected = true,
                cashCollectedAt = "2026-12-08T09:15:00Z",
                paymentStatus = "CASH_COLLECTED"
            )
        )
        val domain = TripSnapshotMapper.toDomain(dto)

        assertTrue(domain.cashCollected)
        assertEquals("2026-12-08T09:15:00Z", domain.cashCollectedAt)
        val payment = domain.paymentReceiptState as PaymentReceiptState.CashCollected
        assertEquals(null, payment.collectedAmountMinor)
        assertEquals("2026-12-08T09:15:00Z", payment.confirmedAt)
    }

    @Test
    fun `cashCollected false keeps the receipt pending and never fake paid`() {
        val pending = TripSnapshotMapper.toDomain(
            json.decodeFromString<TripSnapshotDto>(
                cashBody(cashCollected = false, paymentStatus = "CASH_PENDING_COLLECTION")
            )
        )
        assertFalse(pending.cashCollected)
        assertEquals(PaymentReceiptState.CashPendingCollection, pending.paymentReceiptState)

        // A contradictory legacy status without the server flag or a matching
        // fact stays unavailable rather than claiming money was collected.
        val inconsistent = TripSnapshotMapper.toDomain(
            json.decodeFromString<TripSnapshotDto>(
                cashBody(cashCollected = false, paymentStatus = "CASH_COLLECTED")
            )
        )
        assertEquals(PaymentReceiptState.Unavailable, inconsistent.paymentReceiptState)
    }

    @Test
    fun `legacy cash fact remains valid when the new flag is absent`() {
        val fact = """
            {"tripId":"11111111-1111-1111-1111-111111111111","collectedAmountMinor":185000,
             "currency":"VND","confirmedAt":"2026-12-08T09:15:00Z","confirmedByDriverId":"driver-assigned"}
        """.trimIndent()
        val legacy = cashBody(
            cashCollected = false,
            paymentStatus = "CASH_COLLECTED",
            fact = fact
        )
        val domain = TripSnapshotMapper.toDomain(json.decodeFromString(legacy))
        val payment = domain.paymentReceiptState as PaymentReceiptState.CashCollected
        assertEquals(185000L, payment.collectedAmountMinor)
        assertEquals("driver-assigned", payment.confirmedByDriverId)
    }
}
