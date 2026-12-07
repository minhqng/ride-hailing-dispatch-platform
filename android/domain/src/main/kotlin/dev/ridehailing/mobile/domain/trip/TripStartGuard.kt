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
        // docs/07 §3.4 and the Trip domain (StartTrip) accept start from
        // READY_TO_START *or* from a payment-authorized DRIVER_ARRIVED. A late
        // Arrive can land after the payment saga already authorized the trip, so
        // requiring READY_TO_START here would refuse a start the server accepts
        // and strand the driver on the arrived screen.
        val legalState = trip.state == "READY_TO_START" ||
            (trip.state == "DRIVER_ARRIVED" && trip.isPaymentAuthorized)
        if (!legalState) return false
        if (!trip.isPaymentAuthorized) return false
        if (trip.assignedDriverId != driverId) return false
        if (trip.reservationId != reservationId) return false
        if (!pickupVerificationState.isVerified) return false
        return true
    }
}

