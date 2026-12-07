package dev.ridehailing.mobile.presentation.designsystem.components

/**
 * Shared fare/money formatter for every TỚI money surface.
 *
 * Canonical rules (financial data dictionary): VND amounts are integer minor
 * units (whole đồng, no subunit) and must render with thousands grouping in
 * the "131.153 ₫" style; other currencies keep their code. The formatter
 * never invents decimals, never rounds, and never fabricates a currency —
 * a missing currency string renders without a suffix.
 */
fun formatFareAmount(amountMinor: Long, currency: String): String {
    val grouped = groupFareDigits(amountMinor)
    return when {
        currency.isBlank() -> grouped
        currency.equals("VND", ignoreCase = true) -> "$grouped ₫"
        else -> "$grouped $currency"
    }
}

private fun groupFareDigits(value: Long): String {
    val digits = value.toString()
    val sign = if (digits.startsWith('-')) "-" else ""
    val body = digits.removePrefix("-")
    return sign + body.reversed().chunked(3).joinToString(".").reversed()
}

internal fun isLegacyFareVersion(version: String?): Boolean = when (version?.lowercase()) {
    "p0-v1", "p0-v1-car", "p0-v1-large-car" -> true
    else -> false
}
