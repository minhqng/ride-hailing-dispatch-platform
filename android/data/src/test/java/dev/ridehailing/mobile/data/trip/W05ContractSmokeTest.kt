package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import dev.ridehailing.mobile.data.remote.mapper.TripSnapshotMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Cross-layer contract pins for the A-W05 backend wire shape
 * (TripContracts.cs `TripSnapshotDto` + `TripLifecycleApiTests`).
 *
 * Asserts the newly added fields are actually consumed with exact values —
 * `ignoreUnknownKeys` alone never proves consumption — and that legacy
 * W04-like payloads without those fields still parse with safe defaults.
 */
class W05ContractSmokeTest {

    private val json = HttpClientFactory.defaultJson
    private val contractBasePath = "/contracts/trip/w05"

    private fun loadResourceJson(fileName: String): String {
        val stream = javaClass.getResourceAsStream("$contractBasePath/$fileName")
            ?: throw IllegalStateException("Contract resource not found: $contractBasePath/$fileName")
        return stream.bufferedReader().use { it.readText() }
    }

    @Test
    fun `w05 matching snapshot carries explicit null assignment`() {
        val dto = json.decodeFromString<TripSnapshotDto>(
            loadResourceJson("trip-snapshot-w05-matching.json")
        )

        assertEquals("11111111-1111-1111-1111-111111111111", dto.tripId)
        assertEquals("MATCHING", dto.state)
        assertEquals(1L, dto.statusVersion)
        assertEquals(0, dto.matchingRound)
        assertNull(dto.assignedDriverId)
        assertNull(dto.reservationId)
        assertFalse(dto.isPaymentAuthorized)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertNull(domain.assignedDriverId)
        assertNull(domain.reservationId)
        assertFalse(domain.isPaymentAuthorized)
        assertEquals(185000L, domain.fareAmountMinor)
        assertEquals("VND", domain.fareCurrency)
    }

    @Test
    fun `w05 assigned snapshot consumes assignment fields with exact values`() {
        val dto = json.decodeFromString<TripSnapshotDto>(
            loadResourceJson("trip-snapshot-w05-assigned.json")
        )

        // Exact-value assertions: proves consumption, not just tolerance.
        assertEquals("DRIVER_RESERVED", dto.state)
        assertEquals("driver-w05-a", dto.assignedDriverId)
        assertEquals("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", dto.reservationId)
        assertFalse(dto.isPaymentAuthorized)
        assertEquals(1, dto.matchingRound)
        assertEquals(5L, dto.statusVersion)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertEquals("driver-w05-a", domain.assignedDriverId)
        assertEquals("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", domain.reservationId)
        assertEquals(1, domain.matchingRound)
        assertEquals(5L, domain.statusVersion)
    }

    @Test
    fun `w04-like payload without assignment fields keeps backward compatibility`() {
        val legacy = """
            {
              "tripId": "11111111-1111-1111-1111-111111111111",
              "state": "MATCHING",
              "statusVersion": 3,
              "pickup": {"latitude": 10.772, "longitude": 106.698},
              "dropoff": {"latitude": 10.818, "longitude": 106.652},
              "fareSnapshot": {"amountMinor": 185000, "currency": "VND", "priceVersion": "v1", "frozenAt": "2026-09-30T08:00:00Z"},
              "createdAt": "2026-09-30T08:00:00Z",
              "lastUpdatedAt": "2026-09-30T08:01:00Z"
            }
        """.trimIndent()
        val dto = json.decodeFromString<TripSnapshotDto>(legacy)

        assertNull(dto.assignedDriverId)
        assertNull(dto.reservationId)
        assertFalse(dto.isPaymentAuthorized)
        assertEquals(0, dto.matchingRound)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertNull(domain.assignedDriverId)
        assertEquals(185000L, domain.fareAmountMinor)
    }
}
