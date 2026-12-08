package dev.ridehailing.mobile.presentation.driver.trip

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

    fun paymentLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        when {
            trip.onlinePaid ->
                "Đã thanh toán online · Trực tuyến (Sandbox)"
            trip.isPaymentAuthorized ->
                "Đã xác thực · ${ToiTripFormat.paymentMethodLabel(trip.paymentMethod)}"
            else -> ToiTripFormat.paymentMethodLabel(trip.paymentMethod)
        }

    /**
     * Human stop value for the sheet. A real trip label is preferred; otherwise
     * the neutral stop name is shown. Raw coordinates are never emitted.
     */
    fun pickupLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        trip.pickupLabel.usableLabel() ?: PICKUP_FALLBACK

    fun dropoffLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        trip.dropoffLabel.usableLabel() ?: DROPOFF_FALLBACK

    private fun stopDetail(stopName: String, label: String?): String =
        label.usableLabel()?.let { "$stopName · $it" } ?: stopName

    private fun String?.usableLabel(): String? =
        this?.trim()?.takeIf { it.isNotEmpty() }

    const val PICKUP_FALLBACK = "Điểm đón"
    const val DROPOFF_FALLBACK = "Điểm trả"
    /** Single arrival label shared by the primary slot and [arrivalAction]. */
    const val ARRIVE_TEXT = "Đã đến điểm đón"
}
