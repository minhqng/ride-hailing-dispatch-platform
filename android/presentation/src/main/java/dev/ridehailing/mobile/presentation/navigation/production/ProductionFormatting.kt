package dev.ridehailing.mobile.presentation.navigation.production

import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount

/**
 * Formats a server gross amount without inventing decimals or a payout.
 * VND server amounts are whole đồng; other currencies keep their code.
 *
 * Delegates to [formatFareAmount] so one amount never renders two ways: the
 * earnings surfaces used to print "131.153đ" while receipts printed
 * "131.153 ₫" for the same value. An absent currency has always meant đồng
 * here, so that policy is kept explicitly.
 */
fun formatGrossAmount(amountMinor: Long, currency: String): String =
    formatFareAmount(amountMinor, currency.ifBlank { "VND" })
