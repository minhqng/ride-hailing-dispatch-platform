package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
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
            paymentReceiptState = paymentState(dto, fare.amountMinor, fare.currency),
            paymentReviewRequired = dto.reviewRequired,
            serviceTier = dto.serviceTier,
            paymentMethod = dto.paymentMethod,
            arrivedAt = dto.arrivedAt,
            completedAt = dto.completedAt,
            cashCollected = dto.cashCollected,
            cashCollectedAt = dto.cashCollectedAt,
            // ONLINE_PAID is explicit server truth; deriving the boolean from
            // it never invents a paid state, and keeps callers that only read
            // the boolean (Driver cash gate) correct on either wire shape.
            onlinePaid = dto.onlinePaid || dto.paymentStatus == "ONLINE_PAID",
            onlinePaidAt = dto.onlinePaidAt,
            stops = dto.stops.map {
                GeoPoint(latitude = it.latitude, longitude = it.longitude)
            }
        )
    }

    private fun paymentState(dto: TripSnapshotDto, fareAmountMinor: Long, currency: String): PaymentReceiptState {
        // ONLINE_PAID takes precedence over CASH_COLLECTED: a sandbox payment
        // settles the trip even when a stale cash flag/status is present.
        if (dto.onlinePaid || dto.paymentStatus == "ONLINE_PAID") {
            return PaymentReceiptState.OnlinePaid(paidAt = dto.onlinePaidAt)
        }
        if (dto.state == "COMPLETED" && dto.paymentMethod.equals("CASH", ignoreCase = true)) {
            val fact = dto.cashCollection
            // `cashCollected` is the server's canonical confirmation truth. The
            // nested fact remains a legacy fallback for payloads that predate
            // the flag: it may only prove collection when it matches the Trip,
            // assigned Driver and frozen fare.
            val matchingFact = fact?.takeIf {
                it.tripId == dto.tripId && it.collectedAmountMinor == fareAmountMinor &&
                    it.currency == currency && it.confirmedAt.isNotBlank() &&
                    it.confirmedByDriverId == dto.assignedDriverId
            }
            val legacyAttested = dto.paymentStatus == "CASH_COLLECTED" && matchingFact != null
            return when {
                dto.cashCollected || legacyAttested ->
                    PaymentReceiptState.CashCollected(
                        collectedAmountMinor = matchingFact?.collectedAmountMinor,
                        confirmedAt = dto.cashCollectedAt ?: matchingFact?.confirmedAt,
                        confirmedByDriverId = matchingFact?.confirmedByDriverId
                    )
                dto.paymentStatus == "CASH_PENDING_COLLECTION" -> PaymentReceiptState.CashPendingCollection
                else -> PaymentReceiptState.Unavailable
            }
        }
        return when (dto.paymentStatus) {
            "PENDING" -> PaymentReceiptState.AuthorizationPending
            "AUTHORIZED" -> PaymentReceiptState.Authorized
            "CAPTURE_PENDING" -> PaymentReceiptState.PendingCapture
            "CAPTURED" -> PaymentReceiptState.Captured()
            "REQUIRES_REVIEW" -> PaymentReceiptState.PendingReview()
            else -> PaymentReceiptState.Unavailable
        }
    }
}
