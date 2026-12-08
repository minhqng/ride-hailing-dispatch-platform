package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Pure domain representation of a Trip snapshot (docs/01 §4, docs/05D §18).
 * Transformed from remote DTOs or fixtures; carries no framework or network serialization annotations.
 *
 * A-W05 carries the canonical assignment reference: [assignedDriverId] and
 * [reservationId] are both null when no assignment is current, or both set for
 * the one active assignment (RHI-003). [isPaymentAuthorized] records the
 * Trip-side payment authorization result; it is server-derived, never invented
 * locally. The internal payment operation key is never carried here.
 */
data class TripSnapshot(
    val tripId: String,
    val state: String,
    val statusVersion: Long,
    val pickup: GeoPoint,
    val dropoff: GeoPoint,
    val fareAmountMinor: Long,
    val fareCurrency: String,
    val matchingRound: Int,
    val assignedDriverId: String? = null,
    val reservationId: String? = null,
    val isPaymentAuthorized: Boolean = false,
    val createdAt: String,
    val lastUpdatedAt: String,
    val matchingStage: String? = null,
    val matchingStatus: String? = null,
    val pickupChallengeId: String? = null,
    val pickupVerificationState: String? = null,
    val pickupPinExpiresAt: String? = null,
    val paymentReceiptState: PaymentReceiptState = PaymentReceiptState.Unavailable,
    /**
     * Payment-saga review condition, independent of [paymentReceiptState].
     * For CASH the attestation state is the money truth and this flag is the
     * only signal that the capture outcome is unresolved.
     */
    val paymentReviewRequired: Boolean = false,
    /** Server-persisted commercial contract; null on pre-parity payloads. */
    val serviceTier: String? = null,
    val paymentMethod: String? = null,
    val arrivedAt: String? = null,
    val completedAt: String? = null,
    /**
     * Server truth for a completed CASH Trip: the assigned Driver attested the
     * frozen fare was collected. False before that confirmation, never a
     * locally invented paid state.
     */
    val cashCollected: Boolean = false,
    /** Immutable first confirmation timestamp; null until [cashCollected]. */
    val cashCollectedAt: String? = null,
    /**
     * Server truth for a Trip paid through the internal mock PSP (sandbox).
     * False/null on every other payment path; never invented locally.
     */
    val onlinePaid: Boolean = false,
    /** Immutable online payment timestamp; null until [onlinePaid]. */
    val onlinePaidAt: String? = null,
    /** Ordered intermediate stops from the server payload; [] when absent. */
    val stops: List<GeoPoint> = emptyList()
)
