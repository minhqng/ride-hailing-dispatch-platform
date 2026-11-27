package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.presentation.toi.ToiTripFormat

/**
 * Pure copy and action policy for the production Driver trip sheet.
 *
 * The four-step rail is driven only by canonical server state; arrival is the
 * server-confirmed DRIVER_ARRIVED render of Accepted (never a local guess).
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
                headline = "Đã đến điểm đón",
                subtitle = if (state.pickupVerificationState.isVerified) {
                    "Đã xác thực mã PIN. Sẵn sàng khởi hành."
                } else {
                    "Chờ xác thực mã PIN để bắt đầu chuyến."
                },
                pillStatus = "Đã đến điểm đón",
                pillDetail = pickupDetail,
                progressStep = 1,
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
            PrimaryAction("Chờ xác nhận thanh toán", PrimaryKind.WAIT, false)
        } else {
            PrimaryAction("Đã đến điểm đón", PrimaryKind.ARRIVE, canMarkArrived)
        }
        is DriverTripUiState.ReadyToStart ->
            PrimaryAction("Bắt đầu chuyến", PrimaryKind.START, canStart)
        is DriverTripUiState.InProgress ->
            PrimaryAction("Hoàn thành chuyến", PrimaryKind.COMPLETE, canComplete)
        else -> null
    }

    fun fareLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        ToiTripFormat.fare(trip.fareAmountMinor, trip.fareCurrency)

    fun paymentLabel(trip: DriverTripUiState.ActiveDriverTripInfo): String =
        when {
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
}
