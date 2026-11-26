package dev.ridehailing.mobile.presentation.navigation.production

import java.text.NumberFormat
import java.util.Locale

/**
 * Formats a server gross amount without inventing decimals or a payout.
 * VND server amounts are whole đồng; other currencies keep their code.
 */
fun formatGrossAmount(amountMinor: Long, currency: String): String {
    val formatted = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"))
        .format(amountMinor)
    return if (currency.isBlank() || currency.equals("VND", ignoreCase = true)) {
        "${formatted}đ"
    } else {
        "$formatted $currency"
    }
}
