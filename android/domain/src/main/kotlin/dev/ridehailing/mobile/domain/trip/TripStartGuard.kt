package dev.ridehailing.mobile.domain.trip

/**
 * Pure client-side validation guard enforcing StartTrip preconditions (docs/01 §6.11, RHI-022, docs/05D §14.2 D-W10-03).
 *
 * Rules:
 * - StartTrip must never be permitted without current assignment, payment authorization,
 *   and verified pickup challenge.
 * - Backend guard remains final authority; client guard prevents illegal outgoing requests.
 */
object TripStartGuard {

    fun canStart(
        trip: TripSnapshot,
        driverId: String,
        reservationId: String,
        pickupVerificationState: PickupVerificationState
    ): Boolean {
        if (trip.state != "READY_TO_START") return false
        if (!trip.isPaymentAuthorized) return false
        if (trip.assignedDriverId != driverId) return false
        if (trip.reservationId != reservationId) return false
        if (!pickupVerificationState.isVerified) return false
        return true
    }
}

