package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
import java.util.Locale

/**
 * Pure formatting for the production active-trip surfaces.
 *
 * Every helper is deterministic and never invents identity: missing server
 * fields render as "Đang cập nhật", and an absent rating is not a zero score.
 */
internal object ToiTripFormat {

    /**
     * Active-trip fare for the Driver and Rider trip surfaces.
     *
     * Delegates to the shared canonical [formatFareAmount] instead of carrying
     * its own grouping pass. The trip sheet, the receipt and the earnings
     * surfaces all format the same server-supplied whole-đồng minor units, so a
     * second grouping implementation is a second way for one amount to render
     * two ways — and it sat outside the canonical money-format contract while
     * being the formatter the acceptance surface uses.
     */
    fun fare(amountMinor: Long, currency: String): String =
        formatFareAmount(amountMinor, currency)

    fun paymentMethodLabel(raw: String?): String = when (raw?.trim()?.uppercase(Locale.US)) {
        "CASH" -> "Tiền mặt"
        "CARD" -> "Thẻ"
        "WALLET" -> "Ví"
        null, "" -> "Đang cập nhật"
        else -> raw.trim()
    }

    fun coordinateLabel(point: GeoPoint?): String = point?.let {
        String.format(Locale.US, "%.5f, %.5f", it.latitude, it.longitude)
    } ?: "Đang cập nhật"

    /** Initials only from a real display name; null means "show a placeholder icon". */
    fun driverInitials(displayName: String?): String? {
        val words = displayName?.trim()?.split(Regex("\\s+"))
            ?.filter { it.isNotBlank() }
            .orEmpty()
        if (words.isEmpty()) return null
        return words.take(2).mapNotNull { it.firstOrNull()?.uppercaseChar() }
            .joinToString("")
            .takeIf { it.isNotBlank() }
    }

    fun vehicleLabel(profile: DriverProfileSnapshot): String {
        val parts = listOfNotNull(
            profile.vehicleModel?.trim()?.takeIf { it.isNotEmpty() },
            profile.vehicleColor?.trim()?.takeIf { it.isNotEmpty() },
        )
        return parts.joinToString(" · ").ifEmpty { "Đang cập nhật" }
    }

    fun plateLabel(profile: DriverProfileSnapshot): String =
        profile.vehiclePlate?.trim()?.takeIf { it.isNotEmpty() } ?: "Đang cập nhật"

    fun nameLabel(profile: DriverProfileSnapshot): String =
        profile.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: "Đang cập nhật"

    fun ratingLabel(profile: DriverProfileSnapshot): String {
        val average = profile.ratingAverage ?: return "Đang cập nhật"
        val score = String.format(Locale.US, "%.1f", average).replace('.', ',')
        return if (profile.ratingCount > 0) "$score · ${profile.ratingCount} đánh giá" else score
    }
}
