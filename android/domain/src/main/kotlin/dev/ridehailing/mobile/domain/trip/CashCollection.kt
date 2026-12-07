package dev.ridehailing.mobile.domain.trip

/**
 * Durable driver attestation that the frozen fare of a completed cash trip was collected.
 *
 * Truthfulness rules:
 * - This is an ATTESTATION ("tài xế xác nhận đã thu"), never a verified
 *   system capture; no surface may render it as "hệ thống đã thu".
 * - The record exists only after the server accepted the confirmation; its
 *   absence means the cash is still pending, never a zero amount
 *   that was "collected".
 * - [collectedAmountMinor] equals the frozen fare when the server enforces
 *   the full-amount policy; it stays nullable so a legacy payload
 *   cannot be turned into an invented amount.
 */
data class CashCollectionRecord(
    val tripId: String,
    val collectedAmountMinor: Long? = null,
    val currency: String = "VND",
    val confirmedAt: String? = null,
    val confirmedByDriverId: String? = null
)
