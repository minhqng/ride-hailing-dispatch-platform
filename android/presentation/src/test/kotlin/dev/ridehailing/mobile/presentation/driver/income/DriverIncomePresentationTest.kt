package dev.ridehailing.mobile.presentation.driver.income

import dev.ridehailing.mobile.domain.driver.DailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverOverviewEarnings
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
        assertEquals("Hôm nay", incomePeriodLabel(1))
        assertEquals("7 ngày", incomePeriodLabel(7))
        assertEquals("30 ngày", incomePeriodLabel(30))
        assertEquals("Thu nhập hôm nay", incomePeriodTitle(1))
        assertEquals("Thu nhập 7 ngày gần nhất", incomePeriodTitle(7))
        assertEquals("Thu nhập 30 ngày gần nhất", incomePeriodTitle(30))
        assertEquals("Thu nhập 14 ngày gần nhất", incomePeriodTitle(14))
        assertEquals("Thu nhập theo khung giờ", incomeChartTitle(1))
        assertEquals("Thu nhập theo ngày", incomeChartTitle(7))
        assertEquals("Thu nhập theo ngày", incomeChartTitle(30))
    }

    @Test
    fun `rating chip renders only the real profile aggregate`() {
        assertEquals("4,8", incomeRatingLabel(4.8, 12))
        assertEquals("5,0", incomeRatingLabel(5.0, null))
        assertEquals("Đánh giá 4,8 trên 5 từ 12 lượt", incomeRatingDescription(4.8, 12))
        assertEquals("Đánh giá 5,0 trên 5", incomeRatingDescription(5.0, null))
    }

    @Test
    fun `rating chip keeps the no-rating fallback instead of inventing stars`() {
        assertNull(incomeRatingLabel(null, null))
        assertNull(incomeRatingLabel(null, 12))
        assertNull(incomeRatingLabel(4.8, 0))
        assertNull(incomeRatingLabel(Double.NaN, 3))
        assertEquals("Chưa có đánh giá", incomeRatingDescription(null, null))
        assertEquals("Chưa có đánh giá", incomeRatingDescription(4.8, 0))
    }

    @Test
    fun `rating stars fill only from a real positive aggregate`() {
        assertEquals(5, incomeFilledStarCount(4.8, 12))
        assertEquals(4, incomeFilledStarCount(4.2, 3))
        assertEquals(1, incomeFilledStarCount(1.4, 1))
        assertEquals(0, incomeFilledStarCount(null, 12))
        assertEquals(0, incomeFilledStarCount(4.8, 0))
        assertEquals(0, incomeFilledStarCount(Double.NaN, 5))
        assertEquals("12 đánh giá", incomeRatingCountLabel(12))
    }

    @Test
    fun `overview and income show the same net fare before a nonzero tip`() {
        val summary = summary().copy(
            grossFareMinor = 20_000L,
            tipsMinor = 3_000L,
            totalMinor = 23_000L,
            taxMinor = 1_481L,
            commissionMinor = 3_704L,
            driverNetMinor = 14_815L,
            netTotalMinor = 17_815L,
            legacyTrips = 0
        )
        assertEquals(summary.driverNetMinor, summary.grossFareMinor - 1_481L - 3_704L)
        assertEquals("14.815 ₫", incomeNetHeadline(summary))
        assertEquals(incomeNetHeadline(summary), DriverOverviewEarnings.netHeadline(summary))
        val rows = DriverOverviewEarnings.rows(summary).associate { it.label to it.value }
        assertEquals(
            mapOf(
                "Cước gộp" to "20.000 ₫",
                "Hoa hồng nền tảng" to "-3.704 ₫",
                "VAT (đã bao gồm trong cước)" to "-1.481 ₫",
                "Tip đã ghi nhận" to "3.000 ₫"
            ),
            rows
        )
        assertNull(earningsLegacyNote(summary.legacyTrips))
        assertEquals(
            "30 ngày gần nhất · đã trừ VAT và hoa hồng · chưa gồm tip.",
            DriverOverviewEarnings.caption(30, summary)
        )
    }

    @Test
    fun `missing net and deductions stay unavailable despite a populated gross`() {
        val summary = summary()
        assertNull(incomeNetHeadline(summary))
        assertNull(DriverOverviewEarnings.netHeadline(summary))
        val rows = DriverOverviewEarnings.rows(summary).associate { it.label to it.value }
        assertEquals("—", rows[EarningsCommissionLabel])
        assertEquals("—", rows[EarningsVatLabel])
    }

    @Test
    fun `a legacy trip uses the server fallback and discloses the missing breakdown`() {
        val summary = summary().copy(
            driverNetMinor = 100_000L,
            taxMinor = 0,
            commissionMinor = 0,
            legacyTrips = 1
        )
        assertEquals("100.000 ₫", DriverOverviewEarnings.netHeadline(summary))
        assertEquals(
            "1 chuyến dùng bảng giá cũ. Các chuyến này chưa tách hoa hồng và VAT.",
            earningsLegacyNote(summary.legacyTrips)
        )
        assertEquals("0 ₫", formatEarningsDeduction(summary.taxMinor, summary.currency))
        assertEquals("30 ngày gần nhất · chưa gồm tip.", DriverOverviewEarnings.caption(30, summary))
    }

    @Test
    fun `date labels fall back to the server value when parsing fails`() {
        assertEquals("not-a-date", incomeDayOfMonthLabel("not-a-date"))
        assertEquals("not-a-date", incomeFullDateLabel("not-a-date"))
    }

    @Test
    fun `window last day names the inclusive day behind the exclusive upper bound`() {
        // The server sends `to` exclusive (tomorrow 00:00Z); the label must show
        // the last day that actually contributes to the window.
        assertEquals("2026-12-06T00:00:00Z", incomeWindowLastDay("2026-12-07T00:00:00Z"))
        assertEquals("06/12/2026", incomeFullDateLabel(incomeWindowLastDay("2026-12-07T00:00:00Z")))
        assertEquals("2026-12-06", incomeWindowLastDay("2026-12-07"))

        // Blank or unparseable input is returned untouched, never invented.
        assertEquals("", incomeWindowLastDay(""))
        assertEquals("not-a-date", incomeWindowLastDay("not-a-date"))
    }
}
