package dev.ridehailing.mobile.presentation.driver.income

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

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
    7 -> "Thu nhập 7 ngày gần nhất"
    30 -> "Thu nhập 30 ngày gần nhất"
    else -> "Thu nhập $periodDays ngày gần nhất"
}

/**
 * Real Trip-owned aggregate rating, or null when the profile has no rating to
 * show. A zero count is a settled "no ratings yet", never a 0-star score.
 */
internal fun incomeRatingLabel(average: Double?, count: Int?): String? {
    if (average == null || !average.isFinite() || average < 0.0 || average > 5.0) return null
    if (count != null && count <= 0) return null
    return String.format(Locale.US, "%.1f", average).replace('.', ',')
}

internal fun incomeRatingDescription(average: Double?, count: Int?): String {
    val rating = incomeRatingLabel(average, count) ?: return "Chưa có đánh giá"
    return if (count != null && count > 0) {
        "Đánh giá $rating trên 5 từ $count lượt"
    } else {
        "Đánh giá $rating trên 5"
    }
}

internal fun incomeRatingCountLabel(count: Int): String = "$count đánh giá"

/**
 * Filled stars for the real average, rounded to the nearest whole star.
 * No loaded rating (null/zero/out-of-range) fills none, so the card never
 * draws a fabricated star row.
 */
internal fun incomeFilledStarCount(average: Double?, count: Int): Int {
    if (count <= 0) return 0
    val rating = incomeRatingLabel(average, count) ?: return 0
    return rating.replace(',', '.').toDoubleOrNull()
        ?.roundToInt()
        ?.coerceIn(0, 5)
        ?: 0
}

internal fun incomeChartTitle(periodDays: Int): String =
    if (periodDays == 1) "Thu nhập theo khung giờ" else "Thu nhập theo ngày"

/**
 * Mean gross fare per completed trip. Returns null when the server reports no
 * completed trips, so the UI can show "—" instead of dividing by zero or
 * inventing a trip count. The quotient rounds half away from zero.
 */
internal fun incomeAveragePerTripMinor(totalMinor: Long, completedTrips: Int): Long? {
    if (completedTrips <= 0) return null
    // Non-negative amounts: Math.round is half-away-from-zero here, matching
    // the contract's rounding rule for derived display values.
    return Math.round(totalMinor.toDouble() / completedTrips)
}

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

/**
 * The server's `to` is an EXCLUSIVE UTC upper bound (tomorrow 00:00Z), so it is
 * shifted back one day to name the last day that actually contributes.
 */
internal fun incomeWindowLastDay(to: String): String {
    val parsed = parseIncomeDate(to) ?: return to
    val lastDay = parsed.minusDays(1).toString()
    // Keep the server's wire shape: an ISO date-time keeps its time suffix.
    val timePart = to.indexOf('T')
    return if (timePart >= 0) lastDay + to.substring(timePart) else lastDay
}

private fun parseIncomeDate(date: String): LocalDate? =
    runCatching { LocalDate.parse(date) }
        .getOrElse {
            runCatching { LocalDate.parse(date.take(10)) }.getOrNull()
        }

internal const val EarningsCommissionLabel = "Hoa hồng nền tảng"
internal const val EarningsVatLabel = "VAT (đã bao gồm trong cước)"

internal fun incomeNetHeadline(summary: DriverEarningsSummary): String? =
    summary.driverNetMinor?.let { formatGrossAmount(it, summary.currency) }

internal fun formatEarningsDeduction(amountMinor: Long?, currency: String): String =
    amountMinor?.let { amount ->
        val formatted = formatGrossAmount(amount, currency)
        if (amount > 0) "-$formatted" else formatted
    } ?: "—"

internal fun earningsLegacyNote(legacyTrips: Int?): String? =
    legacyTrips?.takeIf { it > 0 }?.let {
        "$it chuyến dùng bảng giá cũ. Các chuyến này chưa tách hoa hồng và VAT."
    }

@Composable
internal fun EarningsProjectionRows(
    currency: String,
    grossFareMinor: Long,
    commissionMinor: Long?,
    taxMinor: Long?,
    driverNetMinor: Long?,
    tipsMinor: Long,
    netTotalMinor: Long?,
    legacyTrips: Int?
) {
    InfoRow(label = "Cước gộp", value = formatGrossAmount(grossFareMinor, currency))
    InfoRow(
        label = EarningsCommissionLabel,
        value = formatEarningsDeduction(commissionMinor, currency)
    )
    InfoRow(
        label = EarningsVatLabel,
        value = formatEarningsDeduction(taxMinor, currency)
    )
    InfoRow(label = "Thu nhập cước (ước tính)", value = driverNetMinor?.let { formatGrossAmount(it, currency) } ?: "—")
    InfoRow(label = "Tip đã ghi nhận", value = formatGrossAmount(tipsMinor, currency))
    InfoRow(
        label = "Thu nhập ước tính gồm tip đã ghi nhận",
        value = netTotalMinor?.let { formatGrossAmount(it, currency) } ?: "—"
    )
    earningsLegacyNote(legacyTrips)?.let { note ->
        Text(
            text = note,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
