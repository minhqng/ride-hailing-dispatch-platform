package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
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
        info.matchingStatus == "UNKNOWN" -> "Đang khôi phục trạng thái tìm kiếm…"
        info.matchingStatus == "EXHAUSTED" -> "Đang kiểm tra kết quả tìm kiếm…"
        info.matchingStatus == "RESERVED" -> "Đang giữ chỗ tài xế…"
        info.matchingStage == "S0" -> "Đang tìm tài xế gần bạn…"
        info.matchingStage == "S1" -> "Đang mở rộng phạm vi tìm kiếm…"
        info.matchingStage == "S2" -> "Đang mở rộng tìm kiếm lần cuối…"
        else -> "Đang tìm tài xế phù hợp…"
    }

    fun map(snapshot: TripSnapshot): RiderActiveTripUiState {
        if (snapshot.state == "MATCHING" || snapshot.state == "RECOVERING") {
            if ((snapshot.matchingStage == null) != (snapshot.matchingStatus == null) ||
                (snapshot.matchingStage != null && snapshot.matchingStage !in setOf("S0", "S1", "S2")) ||
                (snapshot.matchingStatus != null && snapshot.matchingStatus !in setOf("OPEN", "EXHAUSTED", "UNKNOWN", "RESERVED"))) {
                return RiderActiveTripUiState.Inconsistent("Chưa xác định được tiến trình tìm kiếm; hãy làm mới chuyến.")
            }
        }
        val hasDriver = snapshot.assignedDriverId != null
        val hasReservation = snapshot.reservationId != null
        if (hasDriver != hasReservation ||
            (hasDriver && !hasAssignment(snapshot)) ||
            (snapshot.state == "MATCHING" && hasDriver)
        ) {
            return RiderActiveTripUiState.Inconsistent(
                message = "Thông tin tài xế chưa nhất quán; hãy làm mới trạng thái."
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
            matchingStatus = snapshot.matchingStatus,
            serviceTier = snapshot.serviceTier,
            paymentMethod = snapshot.paymentMethod,
            arrivedAt = snapshot.arrivedAt,
            paymentStatus = snapshot.paymentReceiptState.canonicalName,
            cashCollected = snapshot.cashCollected,
            cashCollectedAt = snapshot.cashCollectedAt,
            onlinePaid = snapshot.onlinePaid ||
                snapshot.paymentReceiptState is PaymentReceiptState.OnlinePaid,
            onlinePaidAt = snapshot.onlinePaidAt,
            pickup = snapshot.pickup,
            dropoff = snapshot.dropoff,
            stops = snapshot.stops,
            state = snapshot.state
        )
        return when (snapshot.state) {
            "MATCHING" -> RiderActiveTripUiState.Matching(info)
            "DRIVER_RESERVED" ->
                if (hasAssignment(snapshot)) RiderActiveTripUiState.Assigned(info)
                else inconsistent(snapshot, "DRIVER_RESERVED")
            "DRIVER_ACCEPTED" ->
                if (hasAssignment(snapshot)) RiderActiveTripUiState.Accepted(info)
                else inconsistent(snapshot, "DRIVER_ACCEPTED")
            "DRIVER_ARRIVED" ->
                if (hasAssignment(snapshot)) RiderActiveTripUiState.Accepted(info)
                else inconsistent(snapshot, "DRIVER_ARRIVED")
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
                message = "Trạng thái chuyến \"${snapshot.state}\" không được nhận diện; " +
                    "hãy làm mới trạng thái thay vì tự suy đoán tiến trình."
            )
        }
    }

    private fun hasAssignment(snapshot: TripSnapshot): Boolean =
        !snapshot.assignedDriverId.isNullOrBlank() && !snapshot.reservationId.isNullOrBlank()

    private fun inconsistent(snapshot: TripSnapshot, state: String): RiderActiveTripUiState.Inconsistent =
        RiderActiveTripUiState.Inconsistent(
            message = "Chuyến $state thiếu thông tin tài xế hiện tại; hãy làm mới trạng thái " +
                "thay vì tự suy đoán."
        )
}
