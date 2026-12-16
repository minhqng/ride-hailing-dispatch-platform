package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-mapping proofs for A-W05-M01 (`TripSnapshot → RiderActiveTripUiState`).
 * No network, Activity or navigation infrastructure under test.
 */
class RiderActiveTripMapperTest {

    @Test
    fun `progress labels use canonical stages and unknown stays visible`() {
        for ((stage, label) in listOf("S0" to "Đang tìm tài xế gần bạn…", "S1" to "Đang mở rộng phạm vi tìm kiếm…", "S2" to "Đang mở rộng tìm kiếm lần cuối…")) {
            val mapped = RiderActiveTripMapper.map(snapshot("MATCHING").copy(matchingStage = stage, matchingStatus = "OPEN"))
                as RiderActiveTripUiState.Matching
            assertEquals(label, RiderActiveTripMapper.searchLabel(mapped.trip))
        }
        val exhausted = RiderActiveTripMapper.map(snapshot("MATCHING").copy(matchingStage = "S2", matchingStatus = "EXHAUSTED"))
            as RiderActiveTripUiState.Matching
        assertEquals("Đang kiểm tra kết quả tìm kiếm…", RiderActiveTripMapper.searchLabel(exhausted.trip))
        val unknown = RiderActiveTripMapper.map(snapshot("MATCHING").copy(matchingStage = "S1", matchingStatus = "UNKNOWN"))
            as RiderActiveTripUiState.Matching
        assertEquals("Đang khôi phục trạng thái tìm kiếm…", RiderActiveTripMapper.searchLabel(unknown.trip))
        val reserved = RiderActiveTripMapper.map(snapshot("MATCHING").copy(matchingStage = "S0", matchingStatus = "RESERVED"))
            as RiderActiveTripUiState.Matching
        assertEquals("Đang giữ chỗ tài xế…", RiderActiveTripMapper.searchLabel(reserved.trip))
        assertTrue(RiderActiveTripMapper.map(snapshot("MATCHING").copy(matchingStage = "S9")) is RiderActiveTripUiState.Inconsistent)
    }

    @Test
    fun `MATCHING with retained assignment fails closed`() {
        assertTrue(RiderActiveTripMapper.map(assigned("MATCHING")) is RiderActiveTripUiState.Inconsistent)
    }

    @Test
    fun `partial assignment fails closed even during recovery`() {
        assertTrue(RiderActiveTripMapper.map(snapshot("RECOVERING", assignedDriverId = "driver-a"))
            is RiderActiveTripUiState.Inconsistent)
    }

    @Test
    fun `RECOVERING preserves complete old assignment`() {
        val mapped = RiderActiveTripMapper.map(assigned("RECOVERING"))
        assertTrue(mapped is RiderActiveTripUiState.Recovering)
        assertEquals("driver-w05-a", (mapped as RiderActiveTripUiState.Recovering).trip.assignedDriverId)
    }

    @Test
    fun `onlinePaid and paid time map into the canonical trip info`() {
        val mapped = RiderActiveTripMapper.map(
            snapshot("COMPLETED").copy(
                onlinePaid = true,
                onlinePaidAt = "2026-12-08T12:00:00Z"
            )
        ) as RiderActiveTripUiState.Completed

        assertTrue(mapped.trip.onlinePaid)
        assertEquals("2026-12-08T12:00:00Z", mapped.trip.onlinePaidAt)
        assertTrue(RiderActiveTripPresentation.isOnlinePaid(mapped.trip))
        assertEquals(
            "Trực tuyến (Sandbox)",
            RiderActiveTripPresentation.paymentLabel(mapped.trip)
        )
    }

    private fun snapshot(
        state: String,
        assignedDriverId: String? = null,
        reservationId: String? = null,
        isPaymentAuthorized: Boolean = false,
        statusVersion: Long = 5L,
        matchingRound: Int = 1,
        fareAmountMinor: Long = 185000L
    ) = TripSnapshot(
        tripId = "trip-mapper-1",
        state = state,
        statusVersion = statusVersion,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = fareAmountMinor,
        fareCurrency = "VND",
        matchingRound = matchingRound,
        assignedDriverId = assignedDriverId,
        reservationId = reservationId,
        isPaymentAuthorized = isPaymentAuthorized,
        createdAt = "2026-10-11T00:00:00Z",
        lastUpdatedAt = "2026-10-11T00:01:00Z"
    )

    private fun assigned(
        state: String,
        statusVersion: Long = 5L,
        matchingRound: Int = 1
    ) = snapshot(
        state = state,
        assignedDriverId = "driver-w05-a",
        reservationId = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
        statusVersion = statusVersion,
        matchingRound = matchingRound
    )

    @Test
    fun `MATCHING maps to Matching`() {
        val mapped = RiderActiveTripMapper.map(snapshot("MATCHING"))

        assertTrue(mapped is RiderActiveTripUiState.Matching)
        assertEquals("trip-mapper-1", (mapped as RiderActiveTripUiState.Matching).trip.tripId)
        assertEquals(GeoPoint(10.772, 106.698), mapped.trip.pickup)
        assertEquals(GeoPoint(10.818, 106.652), mapped.trip.dropoff)
    }

    @Test
    fun `DRIVER_RESERVED maps to Assigned`() {
        val mapped = RiderActiveTripMapper.map(assigned("DRIVER_RESERVED"))

        assertTrue(mapped is RiderActiveTripUiState.Assigned)
        val trip = (mapped as RiderActiveTripUiState.Assigned).trip
        assertEquals("driver-w05-a", trip.assignedDriverId)
        assertEquals("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", trip.reservationId)
    }

    @Test
    fun `DRIVER_ACCEPTED maps to Accepted`() {
        val mapped = RiderActiveTripMapper.map(assigned("DRIVER_ACCEPTED"))

        assertTrue(mapped is RiderActiveTripUiState.Accepted)
    }

    @Test
    fun `DRIVER_ARRIVED maps to Accepted while preserving the canonical state`() {
        val mapped = RiderActiveTripMapper.map(assigned("DRIVER_ARRIVED"))

        assertTrue(mapped is RiderActiveTripUiState.Accepted)
        assertEquals("DRIVER_ARRIVED", (mapped as RiderActiveTripUiState.Accepted).trip.state)
    }

    @Test
    fun `READY_TO_START maps to Ready without inventing authorization`() {
        val mapped = RiderActiveTripMapper.map(assigned("READY_TO_START"))

        assertTrue(mapped is RiderActiveTripUiState.ReadyToStart)
        // The payment flag is server-derived and carried through, never invented.
        assertEquals(false, (mapped as RiderActiveTripUiState.ReadyToStart).trip.isPaymentAuthorized)
    }

    @Test
    fun `IN_PROGRESS maps to InProgress`() {
        val mapped = RiderActiveTripMapper.map(assigned("IN_PROGRESS"))

        assertTrue(mapped is RiderActiveTripUiState.InProgress)
    }

    @Test
    fun `COMPLETED maps to Completed`() {
        val mapped = RiderActiveTripMapper.map(assigned("COMPLETED", statusVersion = 15L))

        assertTrue(mapped is RiderActiveTripUiState.Completed)
    }

    @Test
    fun `CANCELLED maps to Cancelled`() {
        val mapped = RiderActiveTripMapper.map(snapshot("CANCELLED"))

        assertTrue(mapped is RiderActiveTripUiState.Cancelled)
    }

    @Test
    fun `MATCH_FAILED maps to MatchFailed`() {
        val mapped = RiderActiveTripMapper.map(snapshot("MATCH_FAILED"))

        assertTrue(mapped is RiderActiveTripUiState.MatchFailed)
    }

    @Test
    fun `RECOVERING maps to nonterminal Recovering`() {
        val mapped = RiderActiveTripMapper.map(snapshot("RECOVERING"))

        assertTrue(mapped is RiderActiveTripUiState.Recovering)
        assertTrue(mapped is RiderActiveTripUiState.Canonical)
    }

    @Test
    fun `assignment states without driver data map to Inconsistent`() {
        val states = listOf("DRIVER_RESERVED", "DRIVER_ACCEPTED", "READY_TO_START", "IN_PROGRESS")
        for (state in states) {
            val mapped = RiderActiveTripMapper.map(snapshot(state))
            assertTrue(
                "$state without assignment must never fabricate one, got $mapped.",
                mapped is RiderActiveTripUiState.Inconsistent
            )
        }
    }

    @Test
    fun `blank driver id never produces an assignment`() {
        val mapped = RiderActiveTripMapper.map(
            snapshot("DRIVER_RESERVED", assignedDriverId = "  ", reservationId = "r-1")
        )

        assertTrue(mapped is RiderActiveTripUiState.Inconsistent)
    }

    @Test
    fun `unknown server state maps to Inconsistent, never to Matching`() {
        val mapped = RiderActiveTripMapper.map(snapshot("SUPER_MATCHING"))

        assertTrue(mapped is RiderActiveTripUiState.Inconsistent)
        assertTrue(mapped !is RiderActiveTripUiState.Matching)
    }

    @Test
    fun `fare stays server-provided and version round are preserved`() {
        val mapped = RiderActiveTripMapper.map(
            assigned("DRIVER_ACCEPTED", statusVersion = 9L, matchingRound = 2)
        )

        val trip = (mapped as RiderActiveTripUiState.Accepted).trip
        assertEquals(185000L, trip.fareAmountMinor)
        assertEquals("VND", trip.fareCurrency)
        assertEquals(9L, trip.statusVersion)
        assertEquals(2, trip.matchingRound)
    }

    @Test
    fun `intermediate stops stay ordered on the active trip`() {
        val stops = listOf(
            GeoPoint(10.7725, 106.6980),
            GeoPoint(10.7950, 106.6750)
        )
        val mapped = RiderActiveTripMapper.map(
            assigned("DRIVER_ACCEPTED").copy(stops = stops)
        )

        val trip = (mapped as RiderActiveTripUiState.Accepted).trip
        assertEquals(stops, trip.stops)
    }

    @Test
    fun `terminal states remain distinguishable`() {
        val completed = RiderActiveTripMapper.map(snapshot("COMPLETED"))
        val cancelled = RiderActiveTripMapper.map(snapshot("CANCELLED"))
        val failed = RiderActiveTripMapper.map(snapshot("MATCH_FAILED"))

        assertTrue(completed is RiderActiveTripUiState.Completed)
        assertTrue(cancelled is RiderActiveTripUiState.Cancelled)
        assertTrue(failed is RiderActiveTripUiState.MatchFailed)
        assertTrue(completed::class != cancelled::class && cancelled::class != failed::class)
    }
}
