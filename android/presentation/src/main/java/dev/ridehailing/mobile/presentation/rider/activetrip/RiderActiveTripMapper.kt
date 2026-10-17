package dev.ridehailing.mobile.presentation.rider.activetrip



import dev.ridehailing.mobile.domain.trip.TripSnapshot



/**

 * Pure `TripSnapshot → RiderActiveTripUiState` mapping (A-W05-M01, docs/05A §9.2).

 *

 * Rules:

 * - Every canonical backend state in docs/01 §3.2 maps to its presentation.

 * - Assignment-bearing states (DRIVER_RESERVED, DRIVER_ACCEPTED,

 *   READY_TO_START, IN_PROGRESS) require both [TripSnapshot.assignedDriverId]

 *   and [TripSnapshot.reservationId]; missing data maps to

 *   [RiderActiveTripUiState.Inconsistent], never to a fake assignment.

 * - READY_TO_START never invents a PIN or local authorization; IN_PROGRESS

 *   never builds map/tracking behavior.

 * - Unknown server states map to [RiderActiveTripUiState.Inconsistent]

 *   (fail closed), never silently to MATCHING.

 * - Fare is presented from the canonical FareSnapshot, never recalculated.

 * - Version/round are preserved verbatim for stale-response protection.

 * - Independently unit-testable: no network, Activity or navigation dependency.

 */

object RiderActiveTripMapper {



    fun searchLabel(info: RiderActiveTripUiState.ActiveTripInfo): String = when {

        info.matchingStatus == "UNKNOWN" -> "Recovering search status…"

        info.matchingStatus == "EXHAUSTED" -> "Checking the next search area…"

        info.matchingStage == "S0" -> "Searching nearby…"

        info.matchingStage == "S1" -> "Expanding search…"

        info.matchingStage == "S2" -> "Final search expansion…"

        else -> "Looking for a suitable driver…"

    }



    fun map(snapshot: TripSnapshot): RiderActiveTripUiState {

        if ((snapshot.matchingStage == null) != (snapshot.matchingStatus == null) ||
            (snapshot.matchingStage != null && snapshot.matchingStage !in setOf("S0", "S1", "S2")) ||

            (snapshot.matchingStatus != null && snapshot.matchingStatus !in setOf("OPEN", "EXHAUSTED", "UNKNOWN"))) {

            return RiderActiveTripUiState.Inconsistent("Search progress is unknown; refresh this ride.")

        }

        val hasDriver = snapshot.assignedDriverId != null

        val hasReservation = snapshot.reservationId != null

        if (hasDriver != hasReservation ||

            (hasDriver && !hasAssignment(snapshot)) ||

            (snapshot.state == "MATCHING" && hasDriver)

        ) {

            return RiderActiveTripUiState.Inconsistent(

                message = "Trip assignment is inconsistent; refresh for the current status."

            )

        }

        val info = RiderActiveTripUiState.ActiveTripInfo(

            tripId = snapshot.tripId,

            statusVersion = snapshot.statusVersion,

            matchingRound = snapshot.matchingRound,

            assignedDriverId = snapshot.assignedDriverId,

            reservationId = snapshot.reservationId,

            isPaymentAuthorized = snapshot.isPaymentAuthorized,

            fareAmountMinor = snapshot.fareAmountMinor,

            fareCurrency = snapshot.fareCurrency,

            createdAt = snapshot.createdAt,

            lastUpdatedAt = snapshot.lastUpdatedAt,

            matchingStage = snapshot.matchingStage,

            matchingStatus = snapshot.matchingStatus

        )

        return when (snapshot.state) {

            "MATCHING" -> RiderActiveTripUiState.Matching(info)

            "DRIVER_RESERVED" ->

                if (hasAssignment(snapshot)) RiderActiveTripUiState.Assigned(info)

                else inconsistent(snapshot, "DRIVER_RESERVED")

            "DRIVER_ACCEPTED" ->

                if (hasAssignment(snapshot)) RiderActiveTripUiState.Accepted(info)

                else inconsistent(snapshot, "DRIVER_ACCEPTED")

            "READY_TO_START" ->

                if (hasAssignment(snapshot)) RiderActiveTripUiState.ReadyToStart(info)

                else inconsistent(snapshot, "READY_TO_START")

            "IN_PROGRESS" ->

                if (hasAssignment(snapshot)) RiderActiveTripUiState.InProgress(info)

                else inconsistent(snapshot, "IN_PROGRESS")

            "RECOVERING" -> RiderActiveTripUiState.Recovering(info)

            "COMPLETED" -> RiderActiveTripUiState.Completed(info)

            "CANCELLED" -> RiderActiveTripUiState.Cancelled(info)

            "MATCH_FAILED" -> RiderActiveTripUiState.MatchFailed(info)

            else -> RiderActiveTripUiState.Inconsistent(

                message = "Unrecognized Trip state \"${snapshot.state}\"; " +

                    "refresh for the current status instead of assuming progress."

            )

        }

    }



    private fun hasAssignment(snapshot: TripSnapshot): Boolean =

        !snapshot.assignedDriverId.isNullOrBlank() && !snapshot.reservationId.isNullOrBlank()



    private fun inconsistent(snapshot: TripSnapshot, state: String): RiderActiveTripUiState.Inconsistent =

        RiderActiveTripUiState.Inconsistent(

            message = "Trip $state is missing its current assignment reference; " +

                "refresh for the current status instead of assuming a Driver."

        )

}

