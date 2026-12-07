package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.presentation.geocode.displayText
import dev.ridehailing.mobile.presentation.toi.ToiTripFormat

/**
 * Server-derived Driver profile for the Rider active trip.
 *
 * `Unknown` = not requested yet, `Unavailable` = server 404 (hide the card),
 * `Failed` = transient read failure (hide the card and retry only on a state
 * change or explicit refresh). No state ever carries a fabricated identity.
 */
sealed interface DriverProfileUiState {
    data object Unknown : DriverProfileUiState
    data object Loading : DriverProfileUiState
    data object Unavailable : DriverProfileUiState
    data object Failed : DriverProfileUiState
    data class Loaded(val profile: DriverProfileSnapshot) : DriverProfileUiState

    /** The profile card is visible only for a real server profile. */
    val isVisible: Boolean
        get() = this is Loaded
}

/** Pure, testable copy and action policy for the Rider active-trip sheet. */
internal object RiderActiveTripPresentation {

    data class Copy(
        val headline: String,
        val subtitle: String,
        val pillStatus: String,
        val pillDetail: String,
        val progressStep: Int,
    )

    fun copy(
        state: RiderActiveTripUiState.Canonical,
        placeLabels: RiderActiveTripPlaceLabels = RiderActiveTripPlaceLabels()
    ): Copy {
        val info = state.trip
        val pickupDetail = "Điểm đón · " + placeLabels.pickup.displayText("Đang cập nhật")
        val dropoffDetail = "Điểm trả · " + placeLabels.dropoff.displayText("Đang cập nhật")
        return when (state) {
            is RiderActiveTripUiState.Matching -> Copy(
                headline = "Đang tìm tài xế",
                subtitle = RiderActiveTripMapper.searchLabel(info),
                pillStatus = "Đang tìm tài xế",
                pillDetail = pickupDetail,
                progressStep = 0,
            )
            is RiderActiveTripUiState.Assigned -> Copy(
                headline = "Đang kết nối tài xế",
                subtitle = "Đã giữ chỗ tài xế. Chờ tài xế xác nhận chuyến.",
                pillStatus = "Đang kết nối tài xế",
                pillDetail = pickupDetail,
                progressStep = 0,
            )
            is RiderActiveTripUiState.Accepted -> if (hasArrived(info)) {
                Copy(
                    headline = "Tài xế đã đến",
                    subtitle = "Tài xế đang chờ bạn tại điểm hẹn.",
                    pillStatus = "Tài xế đã đến",
                    pillDetail = pickupDetail,
                    progressStep = 1,
                )
            } else {
                Copy(
                    headline = "Tài xế đang đến",
                    subtitle = "Tài xế đã nhận chuyến và đang tới điểm hẹn.",
                    pillStatus = "Tài xế đang đến",
                    pillDetail = pickupDetail,
                    progressStep = 0,
                )
            }
            is RiderActiveTripUiState.ReadyToStart -> if (hasArrived(info)) {
                Copy(
                    headline = "Tài xế đã đến",
                    subtitle = "Tài xế đã đến. Chia sẻ mã PIN khi lên xe.",
                    pillStatus = "Tài xế đã đến",
                    pillDetail = pickupDetail,
                    progressStep = 1,
                )
            } else {
                Copy(
                    headline = "Tài xế đang đến",
                    subtitle = "Đã xác nhận thanh toán. Tài xế đang tới điểm hẹn.",
                    pillStatus = "Tài xế đang đến",
                    pillDetail = pickupDetail,
                    progressStep = 0,
                )
            }
            is RiderActiveTripUiState.InProgress -> Copy(
                headline = "Đang di chuyển",
                subtitle = "Bạn đang trên đường tới điểm đến.",
                pillStatus = "Đang di chuyển",
                pillDetail = dropoffDetail,
                progressStep = 2,
            )
            is RiderActiveTripUiState.Recovering -> Copy(
                headline = "Đang tìm tài xế thay thế",
                subtitle = "Cùng chuyến đi, cùng giá cước. Không cần đặt lại.",
                pillStatus = "Đang tìm tài xế thay thế",
                pillDetail = pickupDetail,
                progressStep = 0,
            )
            is RiderActiveTripUiState.Completed -> Copy(
                headline = "Chuyến đã hoàn tất",
                subtitle = "Cảm ơn bạn đã đi cùng TỚI.",
                pillStatus = "Chuyến đã hoàn tất",
                pillDetail = dropoffDetail,
                progressStep = 3,
            )
            is RiderActiveTripUiState.Cancelled -> Copy(
                headline = "Chuyến đã huỷ",
                subtitle = "Chuyến đi đã được huỷ.",
                pillStatus = "Chuyến đã huỷ",
                pillDetail = "Không tiếp tục chuyến",
                progressStep = 0,
            )
            is RiderActiveTripUiState.MatchFailed -> Copy(
                headline = "Không tìm thấy tài xế",
                subtitle = "Không tìm được tài xế phù hợp. Bạn có thể đặt lại chuyến.",
                pillStatus = "Không tìm thấy tài xế",
                pillDetail = "Không có tài xế phù hợp",
                progressStep = 0,
            )
        }
    }

    /** The existing cancel flow is allowed only before the ride starts. */
    fun canCancel(state: RiderActiveTripUiState.Canonical): Boolean = when (state) {
        is RiderActiveTripUiState.Matching,
        is RiderActiveTripUiState.Assigned,
        is RiderActiveTripUiState.Accepted,
        is RiderActiveTripUiState.ReadyToStart -> true
        else -> false
    }

    /** Chat is server-open only for an assigned/active Trip. */
    fun canChat(state: RiderActiveTripUiState.Canonical): Boolean = when (state) {
        is RiderActiveTripUiState.Assigned,
        is RiderActiveTripUiState.Accepted,
        is RiderActiveTripUiState.ReadyToStart,
        is RiderActiveTripUiState.InProgress -> true
        else -> false
    }

    /** A profile read is useful only while an assignment is current. */
    fun profileEligible(state: RiderActiveTripUiState.Canonical): Boolean = when (state) {
        is RiderActiveTripUiState.Assigned,
        is RiderActiveTripUiState.Accepted,
        is RiderActiveTripUiState.ReadyToStart,
        is RiderActiveTripUiState.InProgress,
        is RiderActiveTripUiState.Completed -> true
        else -> false
    }

    fun pickupValue(
        info: RiderActiveTripUiState.ActiveTripInfo,
        placeLabels: RiderActiveTripPlaceLabels = RiderActiveTripPlaceLabels()
    ): String = placeLabels.pickup.displayText("Điểm đón")

    fun dropoffValue(
        info: RiderActiveTripUiState.ActiveTripInfo,
        placeLabels: RiderActiveTripPlaceLabels = RiderActiveTripPlaceLabels()
    ): String = placeLabels.dropoff.displayText("Điểm đến")

    fun fareLabel(info: RiderActiveTripUiState.ActiveTripInfo): String =
        ToiTripFormat.fare(info.fareAmountMinor, info.fareCurrency)

    fun paymentLabel(info: RiderActiveTripUiState.ActiveTripInfo): String =
        if (info.isPaymentAuthorized) {
            "Đã xác thực · ${ToiTripFormat.paymentMethodLabel(info.paymentMethod)}"
        } else {
            ToiTripFormat.paymentMethodLabel(info.paymentMethod)
        }

    /**
     * Arrival is the server's `arrivedAt` fact, never a state name.
     *
     * READY_TO_START is reachable straight from DRIVER_ACCEPTED when the
     * payment saga authorizes the trip, with the driver still en route. The
     * `arrivedAt` timestamp is the only value that proves the driver reached
     * the pickup point; DRIVER_ARRIVED also carries it, and is kept for older
     * snapshots that predate the timestamp being projected.
     */
    private fun hasArrived(info: RiderActiveTripUiState.ActiveTripInfo): Boolean =
        !info.arrivedAt.isNullOrBlank() || info.state == "DRIVER_ARRIVED"
}
