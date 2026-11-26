package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripSnapshot

/**
 * Maps remote [TripSnapshotDto] to pure domain [TripSnapshot].
 * Ensures no framework or network metadata leaks into the domain layer (ARCH-RH-001).
 *
 * A-W05 passes the canonical assignment reference and payment flag through
 * verbatim: null assignment stays null (never fabricated), and the fare stays
 * server-provided (never recalculated).
 */
object TripSnapshotMapper {
    fun toDomain(dto: TripSnapshotDto): TripSnapshot {
        // F-09: fare is server-authoritative and required. A missing fare is a
        // contract violation, never a free ride: fail honestly instead of
        // fabricating 0 VND. Callers map the throw to typed failure.
        val fare = dto.resolvedFare
            ?: throw IllegalStateException("Trip ${dto.tripId} is missing required fare.")
        return TripSnapshot(
            tripId = dto.tripId,
            state = dto.state,
            statusVersion = dto.statusVersion,
            pickup = GeoPoint(
                latitude = dto.pickup.latitude,
                longitude = dto.pickup.longitude
            ),
            dropoff = GeoPoint(
                latitude = dto.dropoff.latitude,
                longitude = dto.dropoff.longitude
            ),
            fareAmountMinor = fare.amountMinor,
            fareCurrency = fare.currency,
            matchingRound = dto.matchingRound,
            assignedDriverId = dto.assignedDriverId,
            reservationId = dto.reservationId,
            isPaymentAuthorized = dto.isPaymentAuthorized,
            createdAt = dto.createdAt,
            lastUpdatedAt = dto.lastUpdatedAt,
            matchingStage = dto.matchingStage,
            matchingStatus = dto.matchingStatus,
            pickupChallengeId = dto.pickupChallengeId,
            pickupVerificationState = dto.pickupVerificationState,
            pickupPinExpiresAt = dto.pickupPinExpiresAt,
            paymentReceiptState = when (dto.paymentStatus) {
                "PENDING" -> dev.ridehailing.mobile.domain.trip.PaymentReceiptState.AuthorizationPending
                "AUTHORIZED" -> dev.ridehailing.mobile.domain.trip.PaymentReceiptState.Authorized
                "CAPTURE_PENDING" -> dev.ridehailing.mobile.domain.trip.PaymentReceiptState.PendingCapture
                "CAPTURED" -> dev.ridehailing.mobile.domain.trip.PaymentReceiptState.Captured()
                "REQUIRES_REVIEW" -> dev.ridehailing.mobile.domain.trip.PaymentReceiptState.PendingReview()
                else -> dev.ridehailing.mobile.domain.trip.PaymentReceiptState.Unavailable
            },
            serviceTier = dto.serviceTier,
            paymentMethod = dto.paymentMethod,
            arrivedAt = dto.arrivedAt,
            completedAt = dto.completedAt
        )
    }
}
