package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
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
    // Sub-minute windows are read as seconds: "28 giây" instead of the noisy
    // "00:28"; a minute or more keeps the MM:SS form.
    if (safe < 60) {
        return "$safe giây"
    }
    val minutes = safe / 60
    val seconds = safe % 60
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
}

/**
 * App convention: server amounts are whole units per currency (VND is whole
 * đồng). Delegates to [formatFareAmount] so an offer fare and a receipt fare
 * for the same amount never render two different currency forms; an absent
 * currency still means đồng here, and an offer fare is still never negative.
 */
internal fun formatOfferFare(amountMinor: Long, currency: String): String =
    formatFareAmount(amountMinor.coerceAtLeast(0L), currency.ifBlank { "VND" }.trim())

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
