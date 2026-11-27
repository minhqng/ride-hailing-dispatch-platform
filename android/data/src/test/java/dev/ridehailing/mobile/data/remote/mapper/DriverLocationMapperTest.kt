package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverLocationDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Pure driver-location mapping: no fallback coordinate may ever be produced. */
class DriverLocationMapperTest {

    @Test
    fun `maps the full 200 payload`() {
        val snapshot = DriverLocationMapper.toDomain(
            DriverLocationDto(
                driverId = "driver-1",
                latitude = 10.776,
                longitude = 106.700,
                capturedAt = "2026-11-27T10:00:00Z",
                accuracyMeters = 4.5,
                status = "STARTED",
            )
        )

        assertEquals("driver-1", snapshot.driverId)
        assertEquals(10.776, snapshot.point.latitude, 0.0)
        assertEquals(106.700, snapshot.point.longitude, 0.0)
        assertEquals("2026-11-27T10:00:00Z", snapshot.capturedAt)
        assertEquals(4.5, snapshot.accuracyMeters!!, 0.0)
        assertEquals("STARTED", snapshot.status)
    }

    @Test
    fun `optional metadata may be absent`() {
        val snapshot = DriverLocationMapper.toDomain(
            DriverLocationDto(driverId = "driver-1", latitude = 10.0, longitude = 106.0)
        )

        assertNull(snapshot.capturedAt)
        assertNull(snapshot.accuracyMeters)
        assertNull(snapshot.status)
    }

    @Test
    fun `blank driver id is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            DriverLocationMapper.toDomain(
                DriverLocationDto(driverId = " ", latitude = 10.0, longitude = 106.0)
            )
        }
    }

    @Test
    fun `out-of-range latitude is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            DriverLocationMapper.toDomain(
                DriverLocationDto(driverId = "driver-1", latitude = 91.0, longitude = 106.0)
            )
        }
    }

    @Test
    fun `non-finite coordinates are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            DriverLocationMapper.toDomain(
                DriverLocationDto(
                    driverId = "driver-1",
                    latitude = 10.0,
                    longitude = Double.NaN,
                )
            )
        }
    }

    @Test
    fun `negative accuracy is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            DriverLocationMapper.toDomain(
                DriverLocationDto(
                    driverId = "driver-1",
                    latitude = 10.0,
                    longitude = 106.0,
                    accuracyMeters = -2.0,
                )
            )
        }
    }
}
