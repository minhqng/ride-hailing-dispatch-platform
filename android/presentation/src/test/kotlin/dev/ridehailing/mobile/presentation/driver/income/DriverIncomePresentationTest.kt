package dev.ridehailing.mobile.presentation.driver.income

import dev.ridehailing.mobile.domain.driver.DailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverIncomePresentationTest {

    private fun daily(vararg days: DailyEarnings, currency: String = "VND") =
        DriverDailyEarnings(
            driverId = "driver-a",
            currency = currency,
            from = "2026-11-01T00:00:00Z",
            to = "2026-11-30T00:00:00Z",
            days = days.toList()
        )

    private fun day(
        date: String,
        totalMinor: Long,
        trips: Int = 1
    ) = DailyEarnings(
        date = date,
        trips = trips,
        paymentAuthorizedTrips = trips,
        capturedTrips = trips,
        grossFareMinor = totalMinor,
        tipsMinor = 0L,
        totalMinor = totalMinor
    )

    private fun summary() = DriverEarningsSummary(
        driverId = "driver-a",
        currency = "VND",
        from = "2026-11-01T00:00:00Z",
        to = "2026-11-07T00:00:00Z",
        completedTrips = 1,
        paymentAuthorizedTrips = 1,
        capturedTrips = 1,
        grossFareMinor = 100_000L,
        tipsMinor = 0L,
        totalMinor = 100_000L
    )

    @Test
    fun `automatic refresh keeps settled earnings for the same period`() {
        val loaded = DriverEarningsUiState.Loaded(
            summary = summary(),
            daily = daily(day("2026-11-01", 100_000L)),
            periodDays = 7
        )

        assertSame(
            loaded,
            retainedEarningsState(DriverEarningsUiState.Loading, loaded, periodDays = 7)
        )
        assertSame(
            DriverEarningsUiState.Loading,
            retainedEarningsState(DriverEarningsUiState.Loading, loaded, periodDays = 30)
        )
        assertSame(
            loaded,
            retainedEarningsState(loaded, lastSettled = null, periodDays = 7)
        )
    }

    @Test
    fun `automatic refresh preserves a settled error for the manual retry`() {
        val error = DriverEarningsUiState.Error("offline")

        assertSame(
            error,
            retainedEarningsState(DriverEarningsUiState.Loading, error, periodDays = 7)
        )
        assertSame(
            DriverEarningsUiState.Unavailable,
            retainedEarningsState(
                DriverEarningsUiState.Unavailable,
                lastSettled = error,
                periodDays = 7
            )
        )
        assertSame(
            DriverEarningsUiState.Loading,
            retainedEarningsState(
                DriverEarningsUiState.Loading,
                lastSettled = DriverEarningsUiState.Unavailable,
                periodDays = 7
            )
        )
    }

    @Test
    fun `income polls every fifteen seconds`() {
        assertEquals(15.seconds, DriverIncomeRefreshInterval)
    }

    @Test
    fun `average per trip uses only the real total and completed trips`() {
        assertEquals(160_000L, incomeAveragePerTripMinor(480_000L, 3))
        assertEquals(0L, incomeAveragePerTripMinor(0L, 3))
    }

    @Test
    fun `average per trip is unavailable without completed trips`() {
        assertNull(incomeAveragePerTripMinor(480_000L, 0))
        assertNull(incomeAveragePerTripMinor(480_000L, -1))
    }

    @Test
    fun `daily bars normalize against the real maximum`() {
        val bars = incomeDailyBars(
            daily = daily(
                day("2026-11-01", 100_000L, trips = 1),
                day("2026-11-02", 200_000L, trips = 2),
                day("2026-11-03", 50_000L, trips = 1)
            ),
            useWeekdayLabels = false
        )

        assertEquals(3, bars.size)
        assertEquals(listOf("1", "2", "3"), bars.map { it.label })
        assertEquals(listOf(100_000L, 200_000L, 50_000L), bars.map { it.amountMinor })
        assertEquals(0.5f, bars[0].fraction, 0.0001f)
        assertEquals(1.0f, bars[1].fraction, 0.0001f)
        assertEquals(0.25f, bars[2].fraction, 0.0001f)
        assertTrue(bars[1].contentDescription.contains("2 chuyến"))
        assertTrue(bars[1].contentDescription.contains("200.000 ₫"))
    }

    @Test
    fun `daily bars show only the newest limit but keep real values`() {
        val bars = incomeDailyBars(
            daily = daily(
                day("2026-11-04", 80_000L),
                day("2026-11-01", 10_000L),
                day("2026-11-03", 40_000L),
                day("2026-11-02", 20_000L)
            ),
            useWeekdayLabels = false,
            limit = 2
        )

        assertEquals(2, bars.size)
        assertEquals(listOf("3", "4"), bars.map { it.label })
        assertEquals(listOf(40_000L, 80_000L), bars.map { it.amountMinor })
        assertEquals(0.5f, bars[0].fraction, 0.0001f)
        assertEquals(1.0f, bars[1].fraction, 0.0001f)
    }

    @Test
    fun `zero daily totals produce flat bars instead of NaN`() {
        val bars = incomeDailyBars(
            daily = daily(
                day("2026-11-01", 0L),
                day("2026-11-02", 0L)
            ),
            useWeekdayLabels = true
        )

        assertEquals(2, bars.size)
        assertTrue(bars.all { it.fraction == 0f })
    }

    @Test
    fun `weekday labels are derived from real server dates`() {
        assertEquals("T2", incomeWeekdayLabel("2026-11-02"))
        assertEquals("T6", incomeWeekdayLabel("2026-11-06"))
        assertEquals("CN", incomeWeekdayLabel("2026-11-08"))
        assertEquals("T2", incomeWeekdayLabel("2026-11-02T00:00:00Z"))
    }

    @Test
    fun `period and chart titles stay explicit about the selected window`() {
        assertEquals("Thu nhập hôm nay", incomePeriodTitle(1))
        assertEquals("Thu nhập tuần này", incomePeriodTitle(7))
        assertEquals("Thu nhập tháng này", incomePeriodTitle(30))
        assertEquals("Thu nhập 14 ngày", incomePeriodTitle(14))
        assertEquals("Thu nhập theo khung giờ", incomeChartTitle(1))
        assertEquals("Thu nhập theo ngày", incomeChartTitle(7))
        assertEquals("Thu nhập theo ngày", incomeChartTitle(30))
    }

    @Test
    fun `date labels fall back to the server value when parsing fails`() {
        assertEquals("not-a-date", incomeDayOfMonthLabel("not-a-date"))
        assertEquals("not-a-date", incomeFullDateLabel("not-a-date"))
    }
}
