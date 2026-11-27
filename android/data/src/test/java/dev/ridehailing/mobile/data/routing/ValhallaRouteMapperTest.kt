package dev.ridehailing.mobile.data.routing

import dev.ridehailing.mobile.domain.map.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Pure mapper proofs for the Gateway Valhalla route proxy. A malformed or
 * invalid route must fail so the Rider map never draws a fabricated line.
 */
class ValhallaRouteMapperTest {

    private val pickup = GeoPoint(latitude = 10.0, longitude = 106.0)
    private val dropoff = GeoPoint(latitude = 10.1, longitude = 106.1)

    private fun response(
        shape: String = encodePolyline6(pickup, dropoff),
        length: Double = 12.5,
        time: Double = 900.0,
    ) = ValhallaRouteResponseDto(
        trip = ValhallaTripDto(
            summary = ValhallaSummaryDto(length = length, time = time),
            legs = listOf(ValhallaLegDto(shape = shape)),
        )
    )

    @Test
    fun `decodes precision-six polyline into route points`() {
        val route = response().toDomain()

        assertEquals(2, route.points.size)
        assertEquals(pickup.latitude, route.points[0].latitude, 1e-6)
        assertEquals(pickup.longitude, route.points[0].longitude, 1e-6)
        assertEquals(dropoff.latitude, route.points[1].latitude, 1e-6)
        assertEquals(dropoff.longitude, route.points[1].longitude, 1e-6)
    }

    @Test
    fun `passes backend distance and duration through verbatim`() {
        val route = response(length = 7.25, time = 660.0).toDomain()

        assertEquals(7.25, route.distanceKm, 0.0)
        assertEquals(660.0, route.durationSeconds, 0.0)
    }

    @Test
    fun `uses the first leg when the response has multiple legs`() {
        val response = ValhallaRouteResponseDto(
            trip = ValhallaTripDto(
                summary = ValhallaSummaryDto(length = 3.0, time = 120.0),
                legs = listOf(
                    ValhallaLegDto(shape = encodePolyline6(pickup, dropoff)),
                    ValhallaLegDto(shape = encodePolyline6(dropoff, pickup)),
                ),
            )
        )

        val route = response.toDomain()

        assertEquals(pickup.latitude, route.points.first().latitude, 1e-6)
        assertEquals(dropoff.latitude, route.points.last().latitude, 1e-6)
    }

    @Test
    fun `empty shape fails instead of returning a fallback route`() {
        assertThrows(IllegalArgumentException::class.java) {
            response(shape = "").toDomain()
        }
    }

    @Test
    fun `truncated shape fails`() {
        assertThrows(IllegalArgumentException::class.java) {
            response(shape = "_gjaR").toDomain()
        }
    }

    @Test
    fun `invalid polyline character fails`() {
        assertThrows(IllegalArgumentException::class.java) {
            response(shape = "!!!!").toDomain()
        }
    }

    @Test
    fun `a single decoded point is not a route`() {
        assertThrows(IllegalArgumentException::class.java) {
            response(shape = encodePolyline6(pickup)).toDomain()
        }
    }

    @Test
    fun `out-of-range decoded latitude fails`() {
        val invalid = encodeRaw(100_000_000L, 106_000_000L, 101_000_000L, 106_100_000L)
        assertThrows(IllegalArgumentException::class.java) {
            response(shape = invalid).toDomain()
        }
    }

    @Test
    fun `negative distance fails`() {
        assertThrows(IllegalArgumentException::class.java) {
            response(length = -1.0).toDomain()
        }
    }

    @Test
    fun `non-finite duration fails`() {
        assertThrows(IllegalArgumentException::class.java) {
            response(time = Double.NaN).toDomain()
        }
    }

    @Test
    fun `missing legs fail`() {
        val response = ValhallaRouteResponseDto(
            trip = ValhallaTripDto(
                summary = ValhallaSummaryDto(length = 1.0, time = 10.0),
                legs = emptyList(),
            )
        )
        assertThrows(IllegalArgumentException::class.java) { response.toDomain() }
    }

    private fun encodePolyline6(vararg points: GeoPoint): String =
        encodeRaw(*points.flatMap {
            listOf(
                Math.round(it.latitude * 1_000_000.0),
                Math.round(it.longitude * 1_000_000.0),
            )
        }.toLongArray())

    private fun encodeRaw(vararg values: Long): String {
        require(values.size % 2 == 0) { "Coordinates must be lat/lon pairs." }
        val result = StringBuilder()
        var lastLatitude = 0L
        var lastLongitude = 0L
        values.toList().chunked(2).forEach { (latitude, longitude) ->
            encodeValue(latitude - lastLatitude, result)
            encodeValue(longitude - lastLongitude, result)
            lastLatitude = latitude
            lastLongitude = longitude
        }
        return result.toString()
    }

    private fun encodeValue(delta: Long, result: StringBuilder) {
        var value = if (delta < 0) (delta shl 1).inv() else delta shl 1
        while (value >= 0x20) {
            result.append(((0x20 or (value and 0x1f).toInt()) + 63).toChar())
            value = value shr 5
        }
        result.append((value.toInt() + 63).toChar())
    }
}
