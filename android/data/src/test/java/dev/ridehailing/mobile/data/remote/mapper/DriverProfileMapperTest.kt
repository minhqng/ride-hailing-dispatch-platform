package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverProfileDto
import dev.ridehailing.mobile.data.remote.dto.DriverSelfProfileDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure mapper proofs for the Rider driver-profile read. Missing fields stay
 * null (rendered as "Đang cập nhật"); no identity or rating is invented.
 */
class DriverProfileMapperTest {

    @Test
    fun `nullable fields are preserved without inventing identity`() {
        val mapped = DriverProfileMapper.toDomain(
            DriverProfileDto(
                driverId = "driver-1",
                displayName = null,
                vehicleModel = null,
                vehicleColor = null,
                vehiclePlate = null,
                ratingAverage = null,
                ratingCount = 0
            )
        )

        assertEquals("driver-1", mapped.driverId)
        assertNull(mapped.displayName)
        assertNull(mapped.vehicleModel)
        assertNull(mapped.vehicleColor)
        assertNull(mapped.vehiclePlate)
        assertNull(mapped.ratingAverage)
        assertEquals(0, mapped.ratingCount)
    }

    @Test
    fun `blank strings normalize to null instead of empty renders`() {
        val mapped = DriverProfileMapper.toDomain(
            DriverProfileDto(
                driverId = "driver-1",
                displayName = "  ",
                vehicleModel = " ",
                vehicleColor = "",
                vehiclePlate = " 51A-123.45 ",
                ratingAverage = 4.75,
                ratingCount = 8
            )
        )

        assertNull(mapped.displayName)
        assertNull(mapped.vehicleModel)
        assertNull(mapped.vehicleColor)
        assertEquals("51A-123.45", mapped.vehiclePlate)
        assertEquals(4.75, mapped.ratingAverage!!, 0.0)
        assertEquals(8, mapped.ratingCount)
    }

    @Test
    fun `invalid rating aggregates fail instead of fabricating a score`() {
        assertTrue(
            runCatching {
                DriverProfileMapper.toDomain(
                    DriverProfileDto(driverId = "driver-1", ratingAverage = 9.0, ratingCount = 1)
                )
            }.isFailure
        )
        assertTrue(
            runCatching {
                DriverProfileMapper.toDomain(
                    DriverProfileDto(driverId = "driver-1", ratingAverage = 4.0, ratingCount = -1)
                )
            }.isFailure
        )
        assertTrue(
            runCatching {
                DriverProfileMapper.toDomain(
                    DriverProfileDto(driverId = "driver-1", ratingAverage = null, ratingCount = 3)
                )
            }.isFailure
        )
    }

    @Test
    fun `missing driver id fails closed`() {
        assertTrue(
            runCatching {
                DriverProfileMapper.toDomain(DriverProfileDto(driverId = " "))
            }.isFailure
        )
    }

    @Test
    fun `self profile keeps nullable identity and absent rating aggregates`() {
        val mapped = DriverProfileMapper.toDomain(
            DriverSelfProfileDto(
                driverId = "driver-1",
                displayName = " Nguyen An ",
                vehicleModel = " Honda Vision ",
                vehicleColor = " Đen ",
                vehiclePlate = " 51A-123.45 ",
                ratingAverage = null,
                ratingCount = null
            )
        )

        assertEquals("driver-1", mapped.driverId)
        assertEquals("Nguyen An", mapped.displayName)
        assertEquals("Honda Vision", mapped.vehicleModel)
        assertEquals("Đen", mapped.vehicleColor)
        assertEquals("51A-123.45", mapped.vehiclePlate)
        assertNull(mapped.ratingAverage)
        assertNull(mapped.ratingCount)
    }

    @Test
    fun `self profile normalizes blank identity to null and fails closed on invalid ratings`() {
        val mapped = DriverProfileMapper.toDomain(
            DriverSelfProfileDto(driverId = "driver-1", displayName = "  ", vehiclePlate = "")
        )
        assertNull(mapped.displayName)
        assertNull(mapped.vehiclePlate)

        assertTrue(
            runCatching {
                DriverProfileMapper.toDomain(
                    DriverSelfProfileDto(driverId = "driver-1", ratingAverage = 9.0, ratingCount = 1)
                )
            }.isFailure
        )
        assertTrue(
            runCatching {
                DriverProfileMapper.toDomain(
                    DriverSelfProfileDto(driverId = "driver-1", ratingAverage = 4.0, ratingCount = -1)
                )
            }.isFailure
        )
    }
}
