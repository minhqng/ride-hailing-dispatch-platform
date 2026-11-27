package dev.ridehailing.mobile.presentation.driver.income

import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure presentation helpers for the Driver Income tab.
 *
 * Every value here is derived only from server facts. The daily chart uses the
 * real per-day gross totals returned by the earnings projection; there is no
 * hourly endpoint, so the hourly card is left empty instead of fabricating bars.
 */
internal data class IncomeBar(
    val label: String,
    val amountMinor: Long,
    val trips: Int,
    val fraction: Float,
    val contentDescription: String
)

/**
 * Presentation-only retention for the automatic poll.
 *
 * While a refresh publishes [DriverEarningsUiState.Loading], keep the last
 * settled value visible when it still describes [periodDays]. A settled error
 * also stays visible during its retry so the error card and its manual retry
 * never flicker. Initial reads and period switches have no matching settled
 * value and therefore keep the normal loading state.
 */
internal fun retainedEarningsState(
    current: DriverEarningsUiState?,
    lastSettled: DriverEarningsUiState?,
    periodDays: Int
): DriverEarningsUiState? {
    if (current !is DriverEarningsUiState.Loading) return current
    return when {
        lastSettled is DriverEarningsUiState.Loaded &&
            lastSettled.periodDays == periodDays -> lastSettled
        lastSettled is DriverEarningsUiState.Error -> lastSettled
        else -> current
    }
}

internal fun incomePeriodTitle(periodDays: Int): String = when (periodDays) {
    1 -> "Thu nhập hôm nay"
    7 -> "Thu nhập tuần này"
    30 -> "Thu nhập tháng này"
    else -> "Thu nhập $periodDays ngày"
}

internal fun incomeChartTitle(periodDays: Int): String =
    if (periodDays == 1) "Thu nhập theo khung giờ" else "Thu nhập theo ngày"

/**
 * Mean gross fare per completed trip. Returns null when the server reports no
 * completed trips, so the UI can show "—" instead of dividing by zero or
 * inventing a trip count.
 */
internal fun incomeAveragePerTripMinor(totalMinor: Long, completedTrips: Int): Long? =
    if (completedTrips <= 0) null else totalMinor / completedTrips

/**
 * Maps real daily totals into chart bars. The most recent [limit] days are
 * used so a 30-day response stays legible; the full daily breakdown remains
 * available in the list below the chart. Bars are scaled against the real
 * maximum only.
 */
internal fun incomeDailyBars(
    daily: DriverDailyEarnings,
    useWeekdayLabels: Boolean,
    limit: Int = 14
): List<IncomeBar> {
    val window = daily.days
        .sortedBy { it.date }
        .takeLast(limit.coerceAtLeast(0))
    val maxAmount = window.maxOfOrNull { it.totalMinor } ?: 0L
    return window.map { day ->
        IncomeBar(
            label = if (useWeekdayLabels) {
                incomeWeekdayLabel(day.date)
            } else {
                incomeDayOfMonthLabel(day.date)
            },
            amountMinor = day.totalMinor,
            trips = day.trips,
            fraction = if (maxAmount > 0L) {
                (day.totalMinor.toDouble() / maxAmount.toDouble())
                    .toFloat()
                    .coerceIn(0f, 1f)
            } else {
                0f
            },
            contentDescription = "${incomeFullDateLabel(day.date)}: " +
                "${day.trips} chuyến, ${formatGrossAmount(day.totalMinor, daily.currency)}"
        )
    }
}

internal fun incomeWeekdayLabel(date: String): String {
    val parsed = parseIncomeDate(date) ?: return date
    return when (parsed.dayOfWeek) {
        DayOfWeek.MONDAY -> "T2"
        DayOfWeek.TUESDAY -> "T3"
        DayOfWeek.WEDNESDAY -> "T4"
        DayOfWeek.THURSDAY -> "T5"
        DayOfWeek.FRIDAY -> "T6"
        DayOfWeek.SATURDAY -> "T7"
        DayOfWeek.SUNDAY -> "CN"
    }
}

internal fun incomeDayOfMonthLabel(date: String): String =
    parseIncomeDate(date)?.dayOfMonth?.toString() ?: date

internal fun incomeFullDateLabel(date: String): String =
    parseIncomeDate(date)?.format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.US)) ?: date

private fun parseIncomeDate(date: String): LocalDate? =
    runCatching { LocalDate.parse(date) }
        .getOrElse {
            runCatching { LocalDate.parse(date.take(10)) }.getOrNull()
        }
