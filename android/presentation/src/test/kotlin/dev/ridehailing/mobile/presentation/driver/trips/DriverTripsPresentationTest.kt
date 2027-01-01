package dev.ridehailing.mobile.presentation.driver.trips

import dev.ridehailing.mobile.domain.driver.DailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsTrip
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DriverTripsPresentationTest {

    private val today = LocalDate.of(2026, 11, 27)

    private fun day(
        date: String,
        trips: Int = 2,
        authorized: Int = 2,
        captured: Int = 1,
        gross: Long = 200_000L,
        tips: Long = 20_000L,
        total: Long = 220_000L
    ) = DailyEarnings(
        date = date,
        trips = trips,
        paymentAuthorizedTrips = authorized,
        capturedTrips = captured,
        grossFareMinor = gross,
        tipsMinor = tips,
        totalMinor = total
    )

    private fun daily(vararg days: DailyEarnings) = DriverDailyEarnings(
        driverId = "driver-1",
        currency = "VND",
        from = "2026-10-29T00:00:00Z",
        to = "2026-11-28T00:00:00Z",
        days = days.toList()
    )

    @Test
    fun `day labels use today yesterday and day month`() {
        assertEquals("Hôm nay", driverTripDayLabel("2026-11-27", today))
        assertEquals("Hôm qua", driverTripDayLabel("2026-11-26", today))
        assertEquals("25/11", driverTripDayLabel("2026-11-25", today))
    }

    @Test
    fun `day label keeps the year when it is not the current year`() {
        assertEquals("31/12/2025", driverTripDayLabel("2025-12-31", today))
    }

    @Test
    fun `day label leaves an unparseable server value untouched`() {
        assertEquals("not-a-date", driverTripDayLabel("not-a-date", today))
    }

    @Test
    fun `build keeps only real trip days newest first`() {
        val days = buildDriverTripDays(
            daily(
                day("2026-11-25"),
                day("2026-11-27", trips = 1),
                day("2026-11-20", trips = 0)
            ),
            today
        )

        assertEquals(listOf("2026-11-27", "2026-11-25"), days.map { it.dateIso })
        assertEquals("Hôm nay", days.first().label)
        assertEquals("25/11", days.last().label)
        assertEquals(1, days.first().trips)
        assertEquals("VND", days.first().currency)
        assertEquals(200_000L, days.first().grossFareMinor)
        assertEquals(20_000L, days.first().tipsMinor)
        assertEquals(220_000L, days.first().totalMinor)
    }

    @Test
    fun `today filter keeps only the server day matching today`() {
        val days = buildDriverTripDays(
            daily(
                day("2026-11-27", trips = 1),
                day("2026-11-26", trips = 3)
            ),
            today
        )

        val todayOnly = filterDriverTripDays(days, DriverTripsFilter.TODAY, today)

        assertEquals(1, todayOnly.size)
        assertEquals("2026-11-27", todayOnly.single().dateIso)
    }

    @Test
    fun `all and completed filters keep every real day`() {
        val days = buildDriverTripDays(
            daily(
                day("2026-11-27", trips = 1),
                day("2026-11-25", trips = 3)
            ),
            today
        )

        assertEquals(days, filterDriverTripDays(days, DriverTripsFilter.ALL, today))
        assertEquals(days, filterDriverTripDays(days, DriverTripsFilter.COMPLETED, today))
    }

    @Test
    fun `driver status labels are product facing`() {
        assertEquals("Đang ngoại tuyến", driverTripStatusLabel(DriverStatus.OFFLINE))
        assertEquals("Đang trực tuyến", driverTripStatusLabel(DriverStatus.AVAILABLE))
        assertEquals("Đã giữ chuyến", driverTripStatusLabel(DriverStatus.RESERVED))
        assertEquals("Đang phục vụ", driverTripStatusLabel(DriverStatus.ON_TRIP))
        assertEquals("Chưa xác định", driverTripStatusLabel(null))
    }

    @Test
    fun `assignment states keep their status style`() {
        assertEquals(StatusStyle.SUCCESS, driverTripStatusStyle(DriverStatus.ON_TRIP))
        assertEquals(StatusStyle.WARNING, driverTripStatusStyle(DriverStatus.RESERVED))
        assertEquals(StatusStyle.NEUTRAL, driverTripStatusStyle(DriverStatus.AVAILABLE))
        assertEquals(StatusStyle.NEUTRAL, driverTripStatusStyle(DriverStatus.OFFLINE))
        assertEquals(StatusStyle.NEUTRAL, driverTripStatusStyle(null))
    }

    @Test
    fun `count label comes from the server completed trip total`() {
        val loaded = DriverEarningsUiState.Loaded(
            summary = DriverEarningsSummary(
                driverId = "driver-1",
                currency = "VND",
                from = "2026-10-29T00:00:00Z",
                to = "2026-11-28T00:00:00Z",
                completedTrips = 7,
                paymentAuthorizedTrips = 6,
                capturedTrips = 5,
                grossFareMinor = 500_000L,
                tipsMinor = 20_000L,
                totalMinor = 520_000L
            ),
            daily = daily(day("2026-11-27", trips = 1)),
            periodDays = 30
        )

        assertEquals("7 chuyến", driverTripsCountLabel(loaded, hasActiveTrip = false))
        assertEquals("7 chuyến", driverTripsCountLabel(loaded, hasActiveTrip = true))
    }

    @Test
    fun `count label falls back to the active assignment when history is unavailable`() {
        assertEquals(
            "Đang phục vụ",
            driverTripsCountLabel(DriverEarningsUiState.Unavailable, hasActiveTrip = true)
        )
        assertNull(
            driverTripsCountLabel(DriverEarningsUiState.Unavailable, hasActiveTrip = false)
        )
        assertTrue(
            driverTripsCountLabel(DriverEarningsUiState.Loading, hasActiveTrip = true) ==
                "Đang phục vụ"
        )
    }

    private fun earningsTrip(
        paymentMethod: String = "CASH",
        paymentStatus: String? = "CASH_PENDING_COLLECTION",
        cashConfirmed: Boolean? = false
    ) = DriverEarningsTrip(
        tripId = "trip-1",
        completedAt = "2026-12-20T08:00:00Z",
        serviceTier = "MOTORBIKE",
        paymentMethod = paymentMethod,
        fareMinor = 50_000L,
        paymentStatus = paymentStatus,
        cashConfirmed = cashConfirmed
    )

    @Test
    fun `cash trip paid online shows online paid instead of pending cash`() {
        val trip = earningsTrip(paymentStatus = "ONLINE_PAID", cashConfirmed = false)

        assertEquals("Đã thanh toán online", earningsTripMoneyStatusLabel(trip))
        assertEquals(StatusStyle.SUCCESS, earningsTripMoneyStatusStyle(trip))
    }

    @Test
    fun `unpaid cash trip still waits for cash collection`() {
        val trip = earningsTrip()

        assertEquals("Chờ thu tiền mặt", earningsTripMoneyStatusLabel(trip))
        assertEquals(StatusStyle.NEUTRAL, earningsTripMoneyStatusStyle(trip))
    }

    @Test
    fun `confirmed cash collection is a settled chip`() {
        val trip = earningsTrip(paymentStatus = "CASH_COLLECTED", cashConfirmed = true)

        assertEquals("Đã thu (tài xế xác nhận)", earningsTripMoneyStatusLabel(trip))
        assertEquals(StatusStyle.SUCCESS, earningsTripMoneyStatusStyle(trip))
    }

    @Test
    fun `simulated non-cash capture keeps its own status`() {
        val captured = earningsTrip(paymentMethod = "CARD", paymentStatus = "CAPTURED", cashConfirmed = false)
        val authorized = earningsTrip(paymentMethod = "CARD", paymentStatus = "AUTHORIZED", cashConfirmed = false)

        assertEquals("Đã thanh toán (mô phỏng)", earningsTripMoneyStatusLabel(captured))
        assertEquals(StatusStyle.SUCCESS, earningsTripMoneyStatusStyle(captured))
        assertEquals("Đã uỷ quyền", earningsTripMoneyStatusLabel(authorized))
        assertEquals(StatusStyle.NEUTRAL, earningsTripMoneyStatusStyle(authorized))
    }

    @Test
    fun `unresolved capture and missing authorization have their own labels`() {
        val review = earningsTrip(paymentMethod = "CARD", paymentStatus = "REQUIRES_REVIEW", cashConfirmed = false)
        val notAuthorized = earningsTrip(paymentMethod = "WALLET", paymentStatus = "NOT_AUTHORIZED", cashConfirmed = false)

        assertEquals("Đang chờ duyệt", earningsTripMoneyStatusLabel(review))
        assertEquals(StatusStyle.WARNING, earningsTripMoneyStatusStyle(review))
        assertEquals("Chưa uỷ quyền", earningsTripMoneyStatusLabel(notAuthorized))
        assertEquals(StatusStyle.NEUTRAL, earningsTripMoneyStatusStyle(notAuthorized))
    }

    @Test
    fun `status the server never sent stays unknown`() {
        val missing = earningsTrip(paymentMethod = "CARD", paymentStatus = null, cashConfirmed = null)

        assertEquals("Không rõ trạng thái", earningsTripMoneyStatusLabel(missing))
        assertEquals(StatusStyle.NEUTRAL, earningsTripMoneyStatusStyle(missing))
    }
}
