package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.geocode.displayText
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure presentation helpers for the Rider history surface.
 *
 * Every helper formats a server-supplied value. None of them derives a state,
 * a fare, a payment outcome or a place name; an unparseable server value is
 * shown verbatim instead of being replaced with invented copy.
 */

internal fun historyStatusLabel(state: String): String = when (state.uppercase()) {
    "COMPLETED" -> "Đã hoàn thành"
    "IN_PROGRESS" -> "Đang di chuyển"
    "CANCELLED" -> "Đã huỷ"
    "MATCHING" -> "Đang tìm tài xế"
    "DRIVER_RESERVED" -> "Đã giữ chỗ"
    "DRIVER_ACCEPTED" -> "Tài xế đã nhận chuyến"
    "DRIVER_ARRIVED" -> "Tài xế đã đến"
    "READY_TO_START" -> "Sẵn sàng khởi hành"
    "RECOVERING" -> "Đang khôi phục"
    "MATCH_FAILED" -> "Không tìm thấy tài xế"
    else -> state
}

internal fun historyServiceLabel(serviceTier: String?): String = when (serviceTier?.uppercase()) {
    "MOTORBIKE" -> "Xe máy"
    "CAR" -> "Ô tô"
    "LARGE_CAR" -> "Xe lớn"
    null, "" -> "Chuyến TỚI"
    else -> serviceTier
}

internal fun historyWhenLabel(
    isoValue: String,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    val instant = runCatching { Instant.parse(isoValue) }
        .recoverCatching { OffsetDateTime.parse(isoValue).toInstant() }
        .getOrNull()
        ?: return isoValue
    return historyDateFormatter.format(instant.atZone(zoneId))
}

/**
 * Stop value for one history endpoint. A resolved real label wins; a request
 * in flight reads "Đang xác định địa chỉ"; a missing point or failed read falls
 * back to the neutral stop name. Raw coordinates are never rendered.
 */
internal fun historyRouteValue(
    point: GeoPoint?,
    label: PlaceLabelUiState?,
    fallback: String
): String = if (point == null) "Đang cập nhật" else label.displayText(fallback)

/**
 * A rating can be offered only for a server-confirmed COMPLETED trip that has
 * no rating yet. Cancelled and failed trips are terminal but not rateable.
 */
internal fun canRateHistoryReceipt(receipt: RideReceipt): Boolean =
    historyReceiptAvailable(receipt.state) && receipt.rating == null

/**
 * A receipt action is truthful only for a completed, paid Trip. CANCELLED and
 * MATCH_FAILED rows are terminal but never produced a charge, so they must not
 * offer "Xem hoá đơn".
 */
internal fun historyReceiptAvailable(state: String): Boolean =
    state.equals("COMPLETED", ignoreCase = true)

/**
 * Neutral copy for a terminal Trip that never produced a charge. Null means
 * the normal payment/receipt presentation applies.
 */
internal fun historyNoReceiptCopy(state: String): String? = when (state.uppercase()) {
    "CANCELLED" -> "Chuyến đã huỷ — không phát sinh cước."
    "MATCH_FAILED" -> "Không tìm thấy tài xế — không phát sinh cước."
    else -> null
}

/**
 * "No rating yet" is a settled fact, distinct from a rating that has not
 * loaded. Null means the receipt is not a completed, unrated Trip and the
 * caller must not render the empty-state line.
 */
internal fun historyRatingEmptyLabel(receipt: RideReceipt): String? =
    if (canRateHistoryReceipt(receipt)) HistoryNoRatingLabel else null

internal const val HistoryNoRatingLabel: String = "Chưa có đánh giá"

internal fun historyRatingCaption(stars: Int): String = when (stars.coerceIn(1, 5)) {
    5 -> "Tuyệt vời! Cảm ơn bạn."
    4 -> "Rất tốt"
    3 -> "Ổn"
    2 -> "Cần cải thiện"
    else -> "Rất tiếc vì trải nghiệm này"
}

internal fun historyTripWhenLabel(item: TripHistoryItem): String =
    historyWhenLabel(item.completedAt ?: item.createdAt)

private val historyDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm", Locale.forLanguageTag("vi-VN"))
