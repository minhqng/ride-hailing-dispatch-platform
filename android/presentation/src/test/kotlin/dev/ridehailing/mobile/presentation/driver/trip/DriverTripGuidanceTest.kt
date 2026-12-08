package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM proofs for the driver guidance math: remaining distance along the
 * routed polyline, ETA (duration share + 20 km/h fallback), and maneuver
 * detection. No Android types are involved, so these run on the local JVM.
 */
class DriverTripGuidanceTest {

    private val leftTurnRoute = listOf(
        GeoPoint(10.0, 106.0),
        GeoPoint(10.0, 106.01),
        GeoPoint(10.01, 106.01),
        GeoPoint(10.01, 106.02),
    )

    private val rightTurnRoute = listOf(
        GeoPoint(10.0, 106.0),
        GeoPoint(10.01, 106.0),
        GeoPoint(10.01, 106.01),
    )

    private val straightRoute = listOf(
        GeoPoint(10.0, 106.0),
        GeoPoint(10.0, 106.01),
        GeoPoint(10.0, 106.02),
    )

    @Test
    fun `remaining distance from the start sums every segment of the polyline`() {
        val remaining = DriverGuidanceEngine.remainingDistanceMeters(
            points = leftTurnRoute,
            fix = leftTurnRoute.first(),
        )

        // ~1095 m east + ~1112 m north + ~1095 m east.
        assertEquals(3_302.0, remaining!!, 30.0)
    }

    @Test
    fun `remaining distance shrinks when the fix is projected mid-segment`() {
        val halfway = GeoPoint(10.0, 106.005)

        val remaining = DriverGuidanceEngine.remainingDistanceMeters(leftTurnRoute, halfway)

        // Half of the first ~1095 m segment is behind the car.
        assertEquals(2_754.0, remaining!!, 30.0)
    }

    @Test
    fun `eta uses the routed duration share and falls back to urban speed`() {
        assertEquals(10, DriverGuidanceEngine.estimateEtaMinutes(1_000.0, 600.0, 1_000.0))
        assertEquals(5, DriverGuidanceEngine.estimateEtaMinutes(500.0, 600.0, 1_000.0))
        // 1 km at 20 km/h = 3 minutes.
        assertEquals(3, DriverGuidanceEngine.estimateEtaMinutes(1_000.0, null, null))
        assertEquals(0, DriverGuidanceEngine.estimateEtaMinutes(0.0, 600.0, 1_000.0))
    }

    @Test
    fun `next maneuver is the first vertex that turns more than 25 degrees`() {
        val maneuver = DriverGuidanceEngine.nextManeuver(leftTurnRoute, leftTurnRoute.first())

        assertEquals(ManeuverDirection.LEFT, maneuver!!.direction)
        assertEquals(1_095.0, maneuver.distanceMeters, 30.0)
    }

    @Test
    fun `a clockwise bearing change is a right turn`() {
        val maneuver = DriverGuidanceEngine.nextManeuver(rightTurnRoute, rightTurnRoute.first())

        assertEquals(ManeuverDirection.RIGHT, maneuver!!.direction)
        assertEquals(1_112.0, maneuver.distanceMeters, 30.0)
    }

    @Test
    fun `a straight polyline has no maneuver and announces straight ahead`() {
        assertNull(DriverGuidanceEngine.nextManeuver(straightRoute, straightRoute.first()))

        val guidance = DriverGuidanceEngine.build(
            points = straightRoute,
            fix = straightRoute.first(),
            routeDurationSeconds = 600.0,
        )!!

        assertEquals(DriverGuidanceEngine.STRAIGHT_INSTRUCTION, guidance.instruction)
        assertEquals(ManeuverDirection.STRAIGHT, guidance.direction)
        assertEquals("straight", guidance.maneuverKey)
    }

    @Test
    fun `instruction carries the rounded distance to the turn`() {
        val guidance = DriverGuidanceEngine.build(
            points = leftTurnRoute,
            fix = leftTurnRoute.first(),
            routeDurationSeconds = 600.0,
        )!!

        assertEquals("Sau 1,1 km, rẽ trái", guidance.instruction)
        assertTrue(guidance.etaMinutes > 0)
        assertEquals(3_302.0, guidance.remainingDistanceMeters, 30.0)
    }

    @Test
    fun `no route geometry yields no guidance`() {
        assertNull(
            DriverGuidanceEngine.build(
                points = emptyList(),
                fix = GeoPoint(10.0, 106.0),
                routeDurationSeconds = 600.0,
            )
        )
        assertNull(
            DriverGuidanceEngine.remainingDistanceMeters(
                points = listOf(GeoPoint(10.0, 106.0)),
                fix = GeoPoint(10.0, 106.0),
            )
        )
    }

    @Test
    fun `banner distance formatting uses metres and Vietnamese kilometres`() {
        assertEquals("180 m", formatGuidanceDistance(180.0))
        assertEquals("2,3 km", formatGuidanceDistance(2_300.0))
    }
}
