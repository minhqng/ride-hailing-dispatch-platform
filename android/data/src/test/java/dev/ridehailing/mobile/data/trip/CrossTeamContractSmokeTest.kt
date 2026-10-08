package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import dev.ridehailing.mobile.data.remote.mapper.TripSnapshotMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossTeamContractSmokeTest {

    private val json = HttpClientFactory.defaultJson
    private val contractBasePath = "/contracts/trip/bb82c37e2d0c37f1e7543d1330954859eb71ca7b"

    private fun loadResourceJson(fileName: String): String {
        val stream = javaClass.getResourceAsStream("$contractBasePath/$fileName")
            ?: throw IllegalStateException("Contract resource not found: $contractBasePath/$fileName")
        return stream.bufferedReader().use { it.readText() }
    }

    @Test
    fun `deserializes and maps trip-snapshot-matching fixture`() {
        val rawJson = loadResourceJson("trip-snapshot-matching.json")
        val dto = json.decodeFromString<TripSnapshotDto>(rawJson)

        assertEquals("11111111-1111-1111-1111-111111111111", dto.tripId)
        assertEquals("MATCHING", dto.state)
        assertEquals(3L, dto.statusVersion)
        assertNotNull(dto.resolvedFare)
        assertEquals(185000L, dto.resolvedFare?.amountMinor)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertEquals("11111111-1111-1111-1111-111111111111", domain.tripId)
        assertEquals("MATCHING", domain.state)
        assertEquals(10.772, domain.pickup.latitude, 0.001)
        assertEquals(106.698, domain.pickup.longitude, 0.001)
        assertEquals(185000L, domain.fareAmountMinor)
        assertEquals("VND", domain.fareCurrency)
    }

    @Test
    fun `deserializes and maps trip-snapshot-driver-accepted fixture`() {
        val rawJson = loadResourceJson("trip-snapshot-driver-accepted.json")
        val dto = json.decodeFromString<TripSnapshotDto>(rawJson)

        assertEquals("22222222-2222-2222-2222-222222222222", dto.tripId)
        assertEquals("DRIVER_ACCEPTED", dto.state)
        assertEquals(7L, dto.statusVersion)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertEquals("DRIVER_ACCEPTED", domain.state)
        assertEquals(185000L, domain.fareAmountMinor)
    }

    @Test
    fun `deserializes and maps trip-snapshot-ready-to-start fixture`() {
        val rawJson = loadResourceJson("trip-snapshot-ready-to-start.json")
        val dto = json.decodeFromString<TripSnapshotDto>(rawJson)

        assertEquals("44444444-4444-4444-4444-444444444444", dto.tripId)
        assertEquals("READY_TO_START", dto.state)
        assertEquals(11L, dto.statusVersion)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertEquals("READY_TO_START", domain.state)
        assertEquals(185000L, domain.fareAmountMinor)
    }

    @Test
    fun `deserializes and maps trip-snapshot-recovering fixture`() {
        val rawJson = loadResourceJson("trip-snapshot-recovering.json")
        val dto = json.decodeFromString<TripSnapshotDto>(rawJson)

        assertEquals("33333333-3333-3333-3333-333333333333", dto.tripId)
        assertEquals("RECOVERING", dto.state)
        assertEquals(9L, dto.statusVersion)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertEquals("RECOVERING", domain.state)
        assertEquals(185000L, domain.fareAmountMinor)
    }

    @Test
    fun `deserializes and maps trip-snapshot-completed fixture`() {
        val rawJson = loadResourceJson("trip-snapshot-completed.json")
        val dto = json.decodeFromString<TripSnapshotDto>(rawJson)

        assertEquals("55555555-5555-5555-5555-555555555555", dto.tripId)
        assertEquals("COMPLETED", dto.state)
        assertEquals(15L, dto.statusVersion)

        val domain = TripSnapshotMapper.toDomain(dto)
        assertEquals("COMPLETED", domain.state)
        assertEquals(185000L, domain.fareAmountMinor)
    }

    @Test
    fun `all 5 fixtures map without domain exceptions`() {
        val fixtureNames = listOf(
            "trip-snapshot-matching.json",
            "trip-snapshot-driver-accepted.json",
            "trip-snapshot-ready-to-start.json",
            "trip-snapshot-recovering.json",
            "trip-snapshot-completed.json"
        )

        for (name in fixtureNames) {
            val rawJson = loadResourceJson(name)
            val dto = json.decodeFromString<TripSnapshotDto>(rawJson)
            val domain = TripSnapshotMapper.toDomain(dto)
            assertTrue("Trip ID must not be blank in $name", domain.tripId.isNotBlank())
            assertTrue("Pickup lat must be valid in $name", domain.pickup.latitude in -90.0..90.0)
            assertTrue("Pickup lon must be valid in $name", domain.pickup.longitude in -180.0..180.0)
        }
    }
}
