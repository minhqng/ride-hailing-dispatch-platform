package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.presentation.geocode.displayText
import dev.ridehailing.mobile.presentation.toi.ToiTripFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale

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

    /** Real-clock threshold for the neutral "widening search" hint. */
    const val EXPAND_HINT_SECONDS: Long = 20L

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
                subtitle = "Chúng tôi đang tìm tài xế gần bạn.",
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

    /**
     * Real elapsed mm:ss label for the matching panel. The clock is fed by the
     * screen's once-per-second tick; this formatter never invents progress.
     */
    fun matchingElapsedLabel(elapsedSeconds: Long): String {
        val safe = elapsedSeconds.coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", safe / 60L, safe % 60L)
    }

    /**
     * Parses the canonical Trip creation instant. A missing or malformed value
     * returns null so the screen can fall back to its own state-entry clock.
     */
    fun matchingCreatedAtMillis(createdAt: String): Long? {
        val raw = createdAt.trim()
        if (raw.isEmpty()) return null
        val instant = runCatching { Instant.parse(raw) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
        return instant?.toEpochMilli()
    }

    /**
     * Server matching stage as a zero-based expansion index. S1/S2 are explicit
     * expansion stages; a rescue matching round (> 0) also means the search was
     * widened. S0 or an absent stage is the initial radius.
     */
    fun matchingStageIndex(matchingStage: String?, matchingRound: Int): Int =
        when (matchingStage?.trim()?.uppercase(Locale.US)) {
            "S1" -> 1
            "S2" -> 2
            "S0" -> 0
            else -> if (matchingRound > 0) 1 else 0
        }

    /**
     * Honest stage hint derived only from server fields plus real elapsed time.
     * Server EXHAUSTED/UNKNOWN outcomes stay visible; the local clock only adds
     * the neutral "widening search" hint after [EXPAND_HINT_SECONDS]. It never
     * produces a terminal MATCH_FAILED result.
     */
    fun matchingStageHint(
        matchingStage: String?,
        matchingStatus: String?,
        matchingRound: Int,
        elapsedSeconds: Long,
    ): String? {
        val status = matchingStatus?.trim()?.uppercase(Locale.US)
        return when {
            status == "UNKNOWN" -> "Đang khôi phục trạng thái tìm kiếm…"
            status == "EXHAUSTED" -> "Đang kiểm tra kết quả tìm kiếm…"
            matchingStageIndex(matchingStage, matchingRound) > 0 ->
                "Đang mở rộng khu vực tìm kiếm"
            elapsedSeconds >= EXPAND_HINT_SECONDS ->
                "Đang mở rộng bán kính tìm kiếm"
            else -> null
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
        when {
            isOnlinePaid(info) -> SANDBOX_METHOD_LABEL
            info.isPaymentAuthorized ->
                "Đã xác thực · ${ToiTripFormat.paymentMethodLabel(info.paymentMethod)}"
            else -> ToiTripFormat.paymentMethodLabel(info.paymentMethod)
        }

    /**
     * Effective paid truth for the Rider surface. The canonical boolean is the
     * primary signal; an explicit ONLINE_PAID status is equally server-owned
     * truth. Absent/false never reads as paid.
     */
    fun isOnlinePaid(info: RiderActiveTripUiState.ActiveTripInfo): Boolean =
        info.onlinePaid || info.paymentStatus == "ONLINE_PAID"

    /**
     * The sandbox checkout is offered only for an unpaid, started/completed
     * Trip. Cash-held and online-paid trips must never be charged twice.
     */
    fun canStartSandboxPayment(state: RiderActiveTripUiState.Canonical): Boolean =
        (state is RiderActiveTripUiState.InProgress || state is RiderActiveTripUiState.Completed) &&
            !isOnlinePaid(state.trip) &&
            !state.trip.cashCollected

    /**
     * Button visibility also follows the sandbox observation state: while a
     * session is starting/pending/paid there is nothing safe to start again.
     */
    fun sandboxActionVisible(
        state: RiderActiveTripUiState.Canonical,
        sandbox: SandboxPaymentUiState
    ): Boolean = canStartSandboxPayment(state) &&
        sandbox !is SandboxPaymentUiState.Starting &&
        sandbox !is SandboxPaymentUiState.AwaitingPayment &&
        sandbox !is SandboxPaymentUiState.Paid

    /** Honest internal-sandbox caption rendered under the secondary action. */
    const val SANDBOX_CAPTION: String =
        "Cổng thanh toán giả lập nội bộ — không phải giao dịch thật"
    const val SANDBOX_METHOD_LABEL: String = "Trực tuyến (Sandbox)"
    const val ONLINE_PAID_LABEL: String = "Đã thanh toán online"

    /** Factual post-attempt notice; null while idle/starting/awaiting. */
    fun sandboxNotice(state: SandboxPaymentUiState): SandboxNotice? = when (state) {
        SandboxPaymentUiState.Idle,
        SandboxPaymentUiState.Starting -> null
        is SandboxPaymentUiState.AwaitingPayment -> null
        SandboxPaymentUiState.Paid -> SandboxNotice(ONLINE_PAID_LABEL)
        SandboxPaymentUiState.Cancelled -> SandboxNotice(
            "Phiên thanh toán đã bị huỷ. Bạn có thể thử thanh toán lại."
        )
        SandboxPaymentUiState.Expired -> SandboxNotice(
            "Phiên thanh toán đã hết hạn. Bạn có thể thử thanh toán lại."
        )
        SandboxPaymentUiState.TimedOut -> SandboxNotice(
            "Đã hết thời gian chờ thanh toán. Bạn có thể thử lại."
        )
        is SandboxPaymentUiState.Failed -> SandboxNotice(state.message, isError = true)
    }

    /** One factual line for the sandbox result area. */
    data class SandboxNotice(val text: String, val isError: Boolean = false)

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
