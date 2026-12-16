package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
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
                    // Payment is stated from server truth only: an uncollected
                    // cash trip is never described as already paid.
                    subtitle = when {
                        isCashCollected(info) ->
                            "Đã thu tiền mặt. Tài xế đang tới điểm hẹn."
                        isCashAwaitingCollection(info) ->
                            CASH_AWAITING_PAYMENT_LABEL
                        else -> "Đã xác nhận thanh toán. Tài xế đang tới điểm hẹn."
                    },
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

    /**
     * Chat opens once the Driver has accepted, as Grab and Uber do. The server
     * already allows it while a Driver is only reserved, but that reservation
     * can expire or be rejected: the Trip falls back to MATCHING and the chat
     * answers CHAT_CLOSED, which read as "Chuyến đã kết thúc" mid-booking.
     */
    fun canChat(state: RiderActiveTripUiState.Canonical): Boolean = when (state) {
        is RiderActiveTripUiState.Accepted,
        is RiderActiveTripUiState.ReadyToStart,
        is RiderActiveTripUiState.InProgress -> true
        else -> false
    }

    /** A profile read is useful only after the assigned Driver accepted. */
    fun profileEligible(state: RiderActiveTripUiState.Canonical): Boolean = when (state) {
        is RiderActiveTripUiState.Accepted,
        is RiderActiveTripUiState.ReadyToStart,
        is RiderActiveTripUiState.InProgress,
        is RiderActiveTripUiState.Completed -> true
        else -> false
    }

    /**
     * A reserved-but-not-accepted Driver must not expose identity (name, plate,
     * vehicle). MATCHING already renders the neutral search headline, so only
     * the ASSIGNED reservation needs the explicit neutral card.
     */
    fun driverSearchCardVisible(state: RiderActiveTripUiState.Canonical): Boolean =
        state is RiderActiveTripUiState.Assigned

    /** True once the assigned Driver actually accepted the trip. */
    fun driverAccepted(state: RiderActiveTripUiState.Canonical): Boolean = when (state) {
        is RiderActiveTripUiState.Accepted,
        is RiderActiveTripUiState.ReadyToStart,
        is RiderActiveTripUiState.InProgress -> true
        else -> false
    }

    /** Cancel-sheet copy that reflects whether a Driver is actually en route. */
    data class CancelDialogCopy(val title: String, val message: String)

    fun cancelDialogCopy(state: RiderActiveTripUiState.Canonical): CancelDialogCopy =
        if (driverAccepted(state)) {
            CancelDialogCopy(
                title = "Huỷ chuyến này?",
                // READY_TO_START alone does not mean arrival; see [hasArrived].
                message = if (hasArrived(state.trip)) {
                    "Tài xế đã tới điểm hẹn — huỷ chuyến?"
                } else {
                    "Tài xế đã nhận chuyến và đang tới điểm hẹn — huỷ chuyến?"
                },
            )
        } else {
            CancelDialogCopy(
                title = "Huỷ yêu cầu đặt xe?",
                message = "Chưa có tài xế nhận chuyến. Bạn chắc chắn muốn huỷ yêu cầu?",
            )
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
            info.isPaymentAuthorized && info.state != "CANCELLED" ->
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

    /** Cash confirmations come from the boolean flag or the canonical status. */
    fun isCashCollected(info: RiderActiveTripUiState.ActiveTripInfo): Boolean =
        info.cashCollected || info.paymentStatus == "CASH_COLLECTED"

    fun isCashMethod(info: RiderActiveTripUiState.ActiveTripInfo): Boolean =
        info.paymentMethod?.trim()?.uppercase(Locale.US) == "CASH"

    /** A cash trip whose money has not been recorded as collected yet. */
    fun isCashAwaitingCollection(info: RiderActiveTripUiState.ActiveTripInfo): Boolean =
        !isCashCollected(info) &&
            (isCashMethod(info) || info.paymentStatus == "CASH_PENDING_COLLECTION")

    /**
     * One factual payment line for the sheet. Uncollected cash is never
     * described as paid; a collected cash trip is never offered a second
     * payment.
     */
    fun paymentStatusLine(info: RiderActiveTripUiState.ActiveTripInfo): String? = when {
        isCashCollected(info) -> CASH_COLLECTED_LABEL
        isOnlinePaid(info) -> ONLINE_PAID_LABEL
        isCashAwaitingCollection(info) -> CASH_AWAITING_PAYMENT_LABEL
        else -> null
    }

    /**
     * State-aware payment line. A cancelled/failed trip never ran, so it is not
     * "awaiting cash at the end"; only a real payment fact may still show.
     */
    fun paymentStatusLine(state: RiderActiveTripUiState.Canonical): String? = when {
        state is RiderActiveTripUiState.Cancelled ||
            state is RiderActiveTripUiState.MatchFailed ->
            paymentStatusLine(state.trip)?.takeIf {
                it == CASH_COLLECTED_LABEL || it == ONLINE_PAID_LABEL
            }
        else -> paymentStatusLine(state.trip)
    }

    /**
     * True only while the started Trip still owes a payment. A settled trip
     * (online paid or cash collected) and every pre-start/terminal state are
     * not awaiting payment.
     */
    fun isAwaitingPayment(state: RiderActiveTripUiState.Canonical): Boolean =
        state is RiderActiveTripUiState.InProgress || state is RiderActiveTripUiState.Completed

    /**
     * The sandbox checkout is offered only for an unpaid, started/completed
     * Trip. Cash-collected and online-paid trips must never be charged twice.
     */
    fun canStartSandboxPayment(state: RiderActiveTripUiState.Canonical): Boolean =
        isAwaitingPayment(state) &&
            !isOnlinePaid(state.trip) &&
            !isCashCollected(state.trip)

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

    /**
     * The transient start/pending UI is shown only while the Trip still owes a
     * payment; a settled or non-payable trip can never keep a spinner alive.
     */
    fun sandboxObservationVisible(
        state: RiderActiveTripUiState.Canonical,
        sandbox: SandboxPaymentUiState
    ): Boolean = canStartSandboxPayment(state) &&
        (sandbox is SandboxPaymentUiState.Starting ||
            sandbox is SandboxPaymentUiState.AwaitingPayment)

    /** Honest internal-sandbox caption rendered under the secondary action. */
    const val SANDBOX_CAPTION: String =
        "Cổng thanh toán giả lập nội bộ — không phải giao dịch thật"
    const val SANDBOX_METHOD_LABEL: String = "Trực tuyến (Sandbox)"
    const val ONLINE_PAID_LABEL: String = "Đã thanh toán online"
    const val CASH_AWAITING_PAYMENT_LABEL: String = "Thanh toán tiền mặt khi kết thúc chuyến"
    const val CASH_COLLECTED_LABEL: String = "Đã thu tiền mặt"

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
     * Retry ("Đặt lại") must not lose the journey. The draft carries exactly the
     * canonical points the failed Trip already held, plus any real resolved
     * labels; a missing endpoint yields null instead of a guessed destination.
     */
    fun retryDraft(
        state: RiderActiveTripUiState.Canonical,
        placeLabels: RiderActiveTripPlaceLabels = RiderActiveTripPlaceLabels()
    ): RiderRebookDraft? {
        val trip = state.trip
        val pickup = trip.pickup ?: return null
        val dropoff = trip.dropoff ?: return null
        return RiderRebookDraft(
            pickup = pickup,
            dropoff = dropoff,
            stops = trip.stops,
            pickupLabel = resolvedLabel(placeLabels.pickup),
            dropoffLabel = resolvedLabel(placeLabels.dropoff),
            stopLabels = placeLabels.stops.map { resolvedLabel(it) ?: "" },
        )
    }

    private fun resolvedLabel(state: PlaceLabelUiState?): String? =
        (state as? PlaceLabelUiState.Resolved)?.place?.text

    /**
     * One-shot navigation target for the post-trip destination. Only a
     * server-confirmed COMPLETED snapshot qualifies; a local action, an error
     * or a stale last-known value never advances the Rider out of the live
     * trip screen.
     */
    fun completionTarget(state: RiderActiveTripUiState): String? =
        (state as? RiderActiveTripUiState.Completed)
            ?.trip
            ?.tripId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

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
