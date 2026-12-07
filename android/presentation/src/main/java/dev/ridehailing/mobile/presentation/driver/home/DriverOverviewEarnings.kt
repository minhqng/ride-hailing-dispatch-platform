package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.presentation.driver.income.EarningsCommissionLabel
import dev.ridehailing.mobile.presentation.driver.income.EarningsVatLabel
import dev.ridehailing.mobile.presentation.driver.income.formatEarningsDeduction
import dev.ridehailing.mobile.presentation.driver.income.incomeNetHeadline
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount

internal data class DriverOverviewEarningsRow(val label: String, val value: String)

internal object DriverOverviewEarnings {
    const val MISSING = "—"

    fun netHeadline(summary: DriverEarningsSummary): String? = incomeNetHeadline(summary)

    fun rows(summary: DriverEarningsSummary): List<DriverOverviewEarningsRow> = listOf(
        DriverOverviewEarningsRow(
            label = "Cước gộp",
            value = formatGrossAmount(summary.grossFareMinor, summary.currency)
        ),
        DriverOverviewEarningsRow(
            label = EarningsCommissionLabel,
            value = formatEarningsDeduction(summary.commissionMinor, summary.currency)
        ),
        DriverOverviewEarningsRow(
            label = EarningsVatLabel,
            value = formatEarningsDeduction(summary.taxMinor, summary.currency)
        ),
        DriverOverviewEarningsRow(
            label = "Tip đã ghi nhận",
            value = formatGrossAmount(summary.tipsMinor, summary.currency)
        )
    )

    fun caption(periodDays: Int, summary: DriverEarningsSummary): String {
        val hasCompleteBreakdown =
            summary.legacyTrips == 0 && summary.taxMinor != null && summary.commissionMinor != null
        val deductions = if (hasCompleteBreakdown) "đã trừ VAT và hoa hồng · " else ""
        return "$periodDays ngày gần nhất · ${deductions}chưa gồm tip."
    }
}
