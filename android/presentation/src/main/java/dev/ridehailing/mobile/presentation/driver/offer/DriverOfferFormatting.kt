package dev.ridehailing.mobile.presentation.driver.offer

import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Pure formatting for values the offer surface may receive from the server.
 * Nothing here calculates, rounds or substitutes business data: callers only
 * pass a real server value and the result is presentation text.
 */
internal fun formatOfferCountdown(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val minutes = safe / 60
    val seconds = safe % 60
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
}

/** App convention: server amounts are whole units per currency (VND is whole đồng). */
internal fun formatOfferFare(amountMinor: Long, currency: String): String {
    val formatted = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"))
        .format(amountMinor.coerceAtLeast(0L))
    return if (currency.isBlank() || currency.equals("VND", ignoreCase = true)) {
        "${formatted}đ"
    } else {
        "$formatted ${currency.trim()}"
    }
}

internal fun formatOfferDistance(meters: Double): String {
    if (!meters.isFinite() || meters < 0.0) return "—"
    if (meters < 1_000.0) return "${meters.roundToInt()} m"
    val roundedKm = (meters / 100.0).roundToInt() / 10.0
    return if (roundedKm % 1.0 == 0.0) {
        "${roundedKm.toInt()} km"
    } else {
        "${roundedKm.toString().replace('.', ',')} km"
    }
}

internal fun formatOfferEta(seconds: Long): String {
    val minutes = ceil(seconds.coerceAtLeast(0L).toDouble() / 60.0).toInt().coerceAtLeast(1)
    return "$minutes phút"
}

/** Server deadlines are UTC; label the zone instead of pretending it is local. */
internal fun formatOfferServerDeadline(expiresAt: Instant): String =
    SERVER_DEADLINE_FORMAT.format(expiresAt)

/** Short display reference; the full trip id stays available in the offer state. */
internal fun shortTripReference(tripId: String): String {
    val trimmed = tripId.trim()
    return if (trimmed.isEmpty()) "—" else trimmed.take(8)
}

private val SERVER_DEADLINE_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'", Locale.US).withZone(ZoneOffset.UTC)
