package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.geocode.displayText
import dev.ridehailing.mobile.presentation.toi.ToiTripFormat

/**
 * Pure copy and action policy for the production Driver trip sheet.
 *
 * The four-step rail is driven only by canonical server state, and arrival is
 * the Trip's own `arrivedAt` fact — never a state name. `DRIVER_ARRIVED` is the
 * `Accepted(hasArrived = true)` render, while `READY_TO_START` can carry either
 * an arrival or none (the payment saga authorizes a DRIVER_ACCEPTED Trip
 * straight to ready-to-start), so [DriverTripUiState.ReadyToStart.hasArrived]
 * decides that copy and [arrivalAction] keeps the arrival affordance reachable
 * while the Trip still has no recorded arrival.
 */
internal object DriverTripPresentation {

    data class Copy(
        val headline: String,
        val subtitle: String,
        val pillStatus: String,
        val pillDetail: String,
        val progressStep: Int,
    )

    enum class PrimaryKind { ARRIVE, START, COMPLETE, WAIT }

    data class PrimaryAction(
        val text: String,
        val kind: PrimaryKind,
        val enabled: Boolean,
    )

    fun copy(state: DriverTripUiState): Copy? {
        val trip = when (state) {
            is DriverTripUiState.Accepted -> state.trip
            is DriverTripUiState.ReadyToStart -> state.trip
            is DriverTripUiState.InProgress -> state.trip
            is DriverTripUiState.Completed -> state.trip
            else -> null
        } ?: return null
        val pickupDetail = stopDetail(PICKUP_FALLBACK, trip.pickupLabel)
        val dropoffDetail = stopDetail(DROPOFF_FALLBACK, trip.dropoffLabel)
        return when (state) {
            is DriverTripUiState.Accepted -> if (state.hasArrived) {
                Copy(
                    headline = "Đã đến điểm đón",
                    subtitle = "Đón khách và xác minh mã PIN trước khi bắt đầu.",
                    pillStatus = "Đã đến điểm đón",
                    pillDetail = pickupDetail,
                    progressStep = 1,
                )
            } else {
                Copy(
                    headline = "Đang đến điểm đón",
                    subtitle = "Di chuyển tới điểm hẹn để đón khách.",
                    pillStatus = "Đang đến điểm đón",
                    pillDetail = pickupDetail,
                    progressStep = 0,
                )
            }
            is DriverTripUiState.ReadyToStart -> Copy(
                // Arrival is the server's `arrivedAt` fact, never the state
                // name. The payment saga authorizes a DRIVER_ACCEPTED Trip
                // straight to READY_TO_START, so this state is routinely
                // reached with no recorded arrival; claiming "đã đến" there is
                // what put a "đã đến điểm đón" sheet on top of an `arrived_at`
                // NULL row.
                headline = if (state.hasArrived) {
                    "Đã đến điểm đón"
                } else {
                    "Đã xác nhận thanh toán"
                },
                subtitle = when {
                    !state.hasArrived ->
                        "Chưa ghi nhận bạn đã tới điểm hẹn. Xác nhận khi đã tới nơi."
                    state.pickupVerificationState.isVerified ->
                        "Đã xác thực mã PIN. Sẵn sàng khởi hành."
                    else -> "Chờ xác thực mã PIN để bắt đầu chuyến."
                },
                pillStatus = if (state.hasArrived) "Đã đến điểm đón" else "Đang đến điểm đón",
                pillDetail = pickupDetail,
                progressStep = if (state.hasArrived) 1 else 0,
            )
            is DriverTripUiState.InProgress -> Copy(
                headline = "Đang di chuyển",
                subtitle = "Đưa khách tới điểm trả an toàn.",
                pillStatus = "Đang di chuyển",
                pillDetail = dropoffDetail,
                progressStep = 2,
            )
            is DriverTripUiState.Completed -> Copy(
                headline = "Chuyến đã hoàn tất",
                subtitle = "Chuyến đã kết thúc và đang chờ quyết toán.",
                pillStatus = "Chuyến đã hoàn tất",
                pillDetail = dropoffDetail,
                progressStep = 3,
            )
            else -> null
        }
    }

    fun primaryAction(
        state: DriverTripUiState,
        canStart: Boolean,
        canComplete: Boolean,
        canMarkArrived: Boolean,
    ): PrimaryAction? = when (state) {
        is DriverTripUiState.Accepted -> if (state.hasArrived) {
            // A late Arrive can land after the payment saga already authorized
            // the trip (DRIVER_ARRIVED with payment authorized). That ordering is
            // legal for start on both the server and docs/07 §3.4, so the action
            // is Start — not a dead "waiting for payment" placeholder.
            if (state.trip.isPaymentAuthorized) {
                PrimaryAction("Bắt đầu chuyến", PrimaryKind.START, canStart)
            } else {
                PrimaryAction("Chờ xác nhận thanh toán", PrimaryKind.WAIT, false)
            }
        } else {
            PrimaryAction(ARRIVE_TEXT, PrimaryKind.ARRIVE, canMarkArrived)
        }
        is DriverTripUiState.ReadyToStart ->
            PrimaryAction("Bắt đầu chuyến", PrimaryKind.START, canStart)
        is DriverTripUiState.InProgress ->
            PrimaryAction("Hoàn thành chuyến", PrimaryKind.COMPLETE, canComplete)
        else -> null
    }

    /**
     * The arrival affordance, available in exactly the states where the server
     * still accepts `POST /driver/rides/{id}/arrived` and no arrival has been
     * recorded yet.
     *
     * READY_TO_START is included on purpose: the payment saga can authorize a
     * DRIVER_ACCEPTED Trip straight to ready-to-start, and the canonical Trip
     * still accepts arrival from that state. Without this, the arrival step is
     * unreachable on that ordering and the Trip completes with `arrived_at`
     * NULL. The primary slot keeps START in that state; bind this where the
     * sheet can offer a second action.
     *
     * Returns null when arrival is already recorded or no longer permitted, so
     * the surface renders nothing rather than a dead control.
     */
    fun arrivalAction(state: DriverTripUiState): PrimaryAction? = when (state) {
        is DriverTripUiState.Accepted ->
            if (state.hasArrived || !state.canMarkArrived) null
            else PrimaryAction(ARRIVE_TEXT, PrimaryKind.ARRIVE, true)
        is DriverTripUiState.ReadyToStart ->
            if (state.hasArrived || !state.canMarkArrived) null
            else PrimaryAction(ARRIVE_TEXT, PrimaryKind.ARRIVE, true)
        else -> null
    }

    fun fareLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        ToiTripFormat.fare(trip.fareAmountMinor, trip.fareCurrency)

    /**
     * Honest payment copy for the trip sheet.
     *
     * "Đã xác thực · Tiền mặt" was ambiguous: authorization is not collection.
     * A cash trip therefore states its collection fact explicitly, before and
     * after the Driver's confirmation, and a prepaid online trip states that
     * the money was already settled through the sandbox gateway.
     */
    fun paymentLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        when {
            trip.onlinePaid ->
                "Đã thanh toán online · Trực tuyến (Sandbox)"
            isCash(trip.paymentMethod) && trip.cashCollected -> "Đã thu tiền mặt"
            isCash(trip.paymentMethod) -> "Tiền mặt · chưa thu"
            trip.isPaymentAuthorized ->
                "Đã xác thực · ${ToiTripFormat.paymentMethodLabel(trip.paymentMethod)}"
            else -> ToiTripFormat.paymentMethodLabel(trip.paymentMethod)
        }

    private fun isCash(paymentMethod: String?): Boolean =
        paymentMethod?.trim()?.equals("CASH", ignoreCase = true) == true

    /**
     * Human stop value for the sheet. A real trip label is preferred; otherwise
     * the neutral stop name is shown. Raw coordinates are never emitted.
     */
    fun pickupLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        trip.pickupLabel.usableLabel() ?: PICKUP_FALLBACK

    fun dropoffLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        trip.dropoffLabel.usableLabel() ?: DROPOFF_FALLBACK

    /**
     * A real stop value for the trip sheet: the snapshot label wins, then the
     * reverse-geocoded address, then an honest "updating" placeholder. The row
     * is never blank and never shows raw coordinates.
     */
    fun stopAddress(label: String?, resolution: PlaceLabelUiState?): String =
        label.usableLabel() ?: resolution.displayText(ADDRESS_FALLBACK)

    fun pickupAddress(
        trip: DriverTripUiState.ActiveDriverTripInfo,
        resolution: PlaceLabelUiState?
    ): String = stopAddress(trip.pickupLabel?.neutralLabelOrNull(PICKUP_FALLBACK), resolution)

    fun dropoffAddress(
        trip: DriverTripUiState.ActiveDriverTripInfo,
        resolution: PlaceLabelUiState?
    ): String = stopAddress(trip.dropoffLabel?.neutralLabelOrNull(DROPOFF_FALLBACK), resolution)

    /** Vietnamese label for every canonical Trip state, never the wire code. */
    fun tripStateLabel(state: String): String = when (state.trim().uppercase()) {
        "MATCHING" -> "Đang tìm tài xế"
        "DRIVER_RESERVED" -> "Đã giữ chỗ cho tài xế"
        "DRIVER_ACCEPTED", "ACCEPTED" -> "Tài xế đã nhận chuyến"
        "DRIVER_ARRIVED" -> "Tài xế đã đến điểm đón"
        "READY_TO_START" -> "Sẵn sàng khởi hành"
        "RECOVERING" -> "Đang xử lý lại"
        "IN_PROGRESS" -> "Đang di chuyển"
        "COMPLETED" -> "Đã hoàn thành"
        "CANCELLED", "CANCELED" -> "Đã huỷ"
        "MATCH_FAILED" -> "Không tìm được tài xế"
        "EXPIRED" -> "Đã hết hạn"
        // An unrecognised future state must never leak a wire code into
        // Vietnamese copy; "Chưa xác định" stays honest without English.
        else -> "Chưa xác định"
    }

    /**
     * Conflict copy for a canonical state this screen does not execute.
     * Always Vietnamese; the raw wire code is never rendered as a sentence.
     */
    fun conflictMessage(state: String): String =
        "Chuyến đang ở trạng thái \"${tripStateLabel(state)}\"."

    private fun stopDetail(stopName: String, label: String?): String =
        label.usableLabel()?.let { "$stopName · $it" } ?: stopName

    private fun String?.usableLabel(): String? =
        this?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * The row label is not an address. A snapshot label equal to the neutral
     * row name would be suppressed by the stop component and leave a blank
     * row, so treat it as absent and let reverse geocoding fill it.
     */
    private fun String.neutralLabelOrNull(neutral: String): String? =
        usableLabel()?.takeUnless { it.equals(neutral, ignoreCase = true) }

    const val PICKUP_FALLBACK = "Điểm đón"
    const val DROPOFF_FALLBACK = "Điểm trả"
    const val ADDRESS_FALLBACK = "Đang cập nhật địa chỉ"
    /** Single arrival label shared by the primary slot and [arrivalAction]. */
    const val ARRIVE_TEXT = "Đã đến điểm đón"
}
