package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupChallenge
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripSnapshot

/**
 * The authority holds no Trip for this Driver yet (a reservation that has not
 * been accepted). The trip screen hands the foreground back to Home, where the
 * pending offer is shown; the text is only visible if that hand-back fails.
 */
internal const val DRIVER_TRIP_NOT_ASSIGNED_MESSAGE =
    "Chưa có chuyến đang hoạt động cho bạn. Hãy quay lại bảng điều khiển để nhận hoặc làm mới chuyến."

/**
 * Screen UiState for Driver Trip lifecycle execution (docs/01 §4.6, §6.11, §6.12, docs/05D §14).
 *
 * Rules:
 * - Driver acts on authoritative server Trip snapshots.
 * - [ReadyToStart] requires confirmed payment authorization; pickup verification is tracked explicitly.
 * - [Completed] is terminal for physical ride; payment capture settlement does not roll back ride completion (RHI-023).
 * - UNKNOWN network outcomes are modeled explicitly as [UnknownOutcome] for canonical reconciliation.
 */
sealed interface DriverTripUiState {

    data class ActiveDriverTripInfo(
        val tripId: String,
        val statusVersion: Long,
        val state: String,
        val matchingRound: Int,
        val assignedDriverId: String?,
        val reservationId: String?,
        val isPaymentAuthorized: Boolean,
        val fareAmountMinor: Long,
        val fareCurrency: String,
        val pickup: GeoPoint,
        val dropoff: GeoPoint,
        /** Human pickup label when a real one is available; never a coordinate. */
        val pickupLabel: String? = null,
        /** Human dropoff label when a real one is available; never a coordinate. */
        val dropoffLabel: String? = null,
        val createdAt: String,
        val lastUpdatedAt: String,
        val serviceTier: String? = null,
        val paymentMethod: String? = null,
        val arrivedAt: String? = null,
        val completedAt: String? = null,
        /** Server truth: the assigned Driver confirmed the cash fare was collected. */
        val cashCollected: Boolean = false,
        /** Immutable first confirmation timestamp; null until [cashCollected]. */
        val cashCollectedAt: String? = null,
        /** Server truth: the Rider paid through the internal mock PSP (sandbox). */
        val onlinePaid: Boolean = false,
        /** Immutable online payment timestamp; null until [onlinePaid]. */
        val onlinePaidAt: String? = null,
        /** Server-reported payment-saga review condition; independent of cash. */
        val paymentReviewRequired: Boolean = false
    ) {
        companion object {
            fun fromDomain(trip: TripSnapshot): ActiveDriverTripInfo = ActiveDriverTripInfo(
                tripId = trip.tripId,
                statusVersion = trip.statusVersion,
                state = trip.state,
                matchingRound = trip.matchingRound,
                assignedDriverId = trip.assignedDriverId,
                reservationId = trip.reservationId,
                isPaymentAuthorized = trip.isPaymentAuthorized,
                fareAmountMinor = trip.fareAmountMinor,
                fareCurrency = trip.fareCurrency,
                pickup = trip.pickup,
                dropoff = trip.dropoff,
                createdAt = trip.createdAt,
                lastUpdatedAt = trip.lastUpdatedAt,
                serviceTier = trip.serviceTier,
                paymentMethod = trip.paymentMethod,
                arrivedAt = trip.arrivedAt,
                completedAt = trip.completedAt,
                cashCollected = trip.cashCollected,
                cashCollectedAt = trip.cashCollectedAt,
                onlinePaid = trip.onlinePaid ||
                    trip.paymentReceiptState is PaymentReceiptState.OnlinePaid,
                onlinePaidAt = trip.onlinePaidAt,
                paymentReviewRequired = trip.paymentReviewRequired
            )
        }
    }

    data object Loading : DriverTripUiState

    /**
     * The canonical Trip is still a pre-accept reservation (DRIVER_RESERVED /
     * MATCHING): the Driver has an offer to answer, not a Trip to execute yet.
     *
     * This state exists so the screen hands the Driver back to offer discovery
     * instead of stranding them on a conflict surface for a normal matching
     * state. It carries the authoritative snapshot only for display identity.
     */
    data class AwaitingAcceptance(
        val trip: ActiveDriverTripInfo,
        val isRefreshing: Boolean = false
    ) : DriverTripUiState

    data class Accepted(
        val trip: ActiveDriverTripInfo,
        val pickupVerificationState: PickupVerificationState = PickupVerificationState.Unverified,
        /** Transient, in-memory-only PIN entry state; never persisted or logged. */
        val pickupPin: PickupPinUiState = PickupPinUiState(),
        val isRefreshing: Boolean = false,
        val showUnableConfirmation: Boolean = false,
        /** DRIVER_ARRIVED is rendered as Accepted plus this server-confirmed flag. */
        val hasArrived: Boolean = false,
        val isArriving: Boolean = false,
        /**
         * Authority-only arrival eligibility for the affordance binding.
         *
         * Same predicate as [DriverTripViewModel.canMarkArrived] minus the
         * in-flight `isMutating` term: accurate command guarding is re-checked
         * at dispatch, so this value is safe to publish and can never leave the
         * button disabled after a settled command.
         */
        val canMarkArrived: Boolean = false,
        /** Real road-routed geometry; empty until the routing read succeeds. */
        val routePoints: List<GeoPoint> = emptyList(),
        val routeState: DriverTripRouteState = DriverTripRouteState.Idle,
        /** Remaining road distance from the live driver fix; null hides guidance. */
        val remainingDistanceMeters: Double? = null,
        val etaMinutes: Int? = null,
        /** "Sau 180 m, rẽ phải" or "Đi thẳng theo lộ trình"; null hides guidance. */
        val nextInstruction: String? = null,
        /** Stable turn identity so one maneuver is voiced at most once. */
        val maneuverKey: String? = null
    ) : DriverTripUiState

    data class ReadyToStart(
        val trip: ActiveDriverTripInfo,
        val pickupVerificationState: PickupVerificationState = PickupVerificationState.Unverified,
        /** Transient, in-memory-only PIN entry state; never persisted or logged. */
        val pickupPin: PickupPinUiState = PickupPinUiState(),
        val isRefreshing: Boolean = false,
        val showUnableConfirmation: Boolean = false,
        /**
         * Server arrival fact, not a state name.
         *
         * `READY_TO_START` is reachable **without** any arrival: the payment
         * saga authorizes a `DRIVER_ACCEPTED` Trip straight to ready-to-start
         * (`Trip.MarkPaymentAuthorized`, authorize-before-arrival ordering), so
         * the state alone never proves the Driver reached the pickup point. The
         * only authority is the Trip's own `arrivedAt`; a Trip that has not
         * recorded arrival renders as still en route and keeps the arrival
         * affordance.
         */
        val hasArrived: Boolean = false,
        /** Authority-only arrival eligibility; see [Accepted.canMarkArrived]. */
        val canMarkArrived: Boolean = false,
        /** Real road-routed geometry; empty until the routing read succeeds. */
        val routePoints: List<GeoPoint> = emptyList(),
        val routeState: DriverTripRouteState = DriverTripRouteState.Idle,
        /** Remaining road distance from the live driver fix; null hides guidance. */
        val remainingDistanceMeters: Double? = null,
        val etaMinutes: Int? = null,
        /** "Sau 180 m, rẽ phải" or "Đi thẳng theo lộ trình"; null hides guidance. */
        val nextInstruction: String? = null,
        /** Stable turn identity so one maneuver is voiced at most once. */
        val maneuverKey: String? = null
    ) : DriverTripUiState

    data class Starting(
        val trip: ActiveDriverTripInfo,
        val pickupVerificationState: PickupVerificationState
    ) : DriverTripUiState

    data class InProgress(
        val trip: ActiveDriverTripInfo,
        val driverStatus: DriverStatus = DriverStatus.ON_TRIP,
        val trackingState: dev.ridehailing.mobile.domain.driver.TrackingState = dev.ridehailing.mobile.domain.driver.TrackingState.Stopped,
        val isRefreshing: Boolean = false,
        /** Real road-routed geometry; empty until the routing read succeeds. */
        val routePoints: List<GeoPoint> = emptyList(),
        val routeState: DriverTripRouteState = DriverTripRouteState.Idle,
        /** Remaining road distance from the live driver fix; null hides guidance. */
        val remainingDistanceMeters: Double? = null,
        val etaMinutes: Int? = null,
        /** "Sau 180 m, rẽ phải" or "Đi thẳng theo lộ trình"; null hides guidance. */
        val nextInstruction: String? = null,
        /** Stable turn identity so one maneuver is voiced at most once. */
        val maneuverKey: String? = null
    ) : DriverTripUiState

    data class Completing(
        val trip: ActiveDriverTripInfo
    ) : DriverTripUiState

    data class ReportingUnableToPickup(
        val trip: ActiveDriverTripInfo
    ) : DriverTripUiState

    data class Superseded(
        val trip: ActiveDriverTripInfo,
        val reason: String = "Chuyến đã được điều phối lại cho tài xế khác. Bạn không còn phụ trách chuyến này.",
        val recovering: Boolean = false
    ) : DriverTripUiState

    data class Completed(
        val trip: ActiveDriverTripInfo,
        val paymentState: PaymentReceiptState = PaymentReceiptState.PendingCapture,
        val rideCompletionText: String = "Chuyến đi đã hoàn tất.",
        val paymentStatusText: String = when (paymentState) {
            is PaymentReceiptState.Captured -> "Đã thanh toán"
            is PaymentReceiptState.PendingCapture -> "Chờ quyết toán"
            is PaymentReceiptState.PendingReview -> "Đang chờ duyệt thanh toán"
            is PaymentReceiptState.Failed -> "Thanh toán thất bại"
            is PaymentReceiptState.OnlinePaid -> "Đã thanh toán online"
            is PaymentReceiptState.CashPendingCollection -> "Chờ thu tiền mặt"
            is PaymentReceiptState.CashCollected -> "Đã thu tiền mặt"
            else -> "Không có thông tin thanh toán"
        },
        /**
         * Confirmation state for a completed cash trip.
         */
        val cashCollection: CashCollectionUiState? = null
    ) : DriverTripUiState

    /**
     * Driver cash-collection confirmation state machine.
     *
     * Truthfulness rules:
     * - [Submitting] guards against duplicate clicks; only one confirmation
     *   POST is in flight and the endpoint is idempotent per Trip, so a retry
     *   can never mint a second confirmation.
     * - [Confirmed] is an ATTESTATION ("tài xế xác nhận đã thu"), never a
     *   verified system capture.
     * - [Failed] keeps the last authoritative snapshot on screen and offers
     *   a retry; nothing is rolled back or invented.
     */
    sealed interface CashCollectionUiState {
        /** No confirmation requested yet. */
        data object Idle : CashCollectionUiState
        /** The deliberate confirmation dialog is open (fixes "deliberate action"). */
        data object AwaitingConfirmation : CashCollectionUiState
        /** The confirmation POST is in flight (duplicate-click protection). */
        data object Submitting : CashCollectionUiState
        /** The durable attestation exists; amounts may be null on legacy payloads. */
        data class Confirmed(
            val collectedAmountMinor: Long? = null,
            val confirmedAt: String? = null
        ) : CashCollectionUiState
        /** The confirmation failed; the driver can retry with the same operationId. */
        data class Failed(val message: String, val canRetry: Boolean = true) : CashCollectionUiState
    }

    data class Conflict(
        val message: String,
        val lastKnownTrip: ActiveDriverTripInfo? = null
    ) : DriverTripUiState

    data class UnknownOutcome(
        val message: String,
        val pendingAction: String,
        val lastKnownTrip: ActiveDriverTripInfo? = null
    ) : DriverTripUiState

    data class Error(
        val message: String,
        val canRetry: Boolean = true,
        val lastKnownTrip: ActiveDriverTripInfo? = null
    ) : DriverTripUiState

    /** In-memory PIN entry projection for the Driver trip sheet. */
    data class PickupPinUiState(
        val digits: String = "",
        val isSubmitting: Boolean = false,
        val error: PickupPinError? = null,
        val attemptsRemaining: Int? = null
    ) {
        val canSubmit: Boolean
            get() = digits.length == PIN_DIGITS && !isSubmitting

        companion object {
            const val PIN_DIGITS = PickupChallenge.PIN_DIGITS
        }
    }

    /**
     * Route overlay status for the Driver map. [Idle]/[Loading]/[Unavailable]
     * always carry empty or previous real geometry; a straight pickup→dropoff
     * fallback is never fabricated.
     */
    enum class DriverTripRouteState {
        Idle,
        Loading,
        Loaded,
        Unavailable,
    }

    /** Typed UI-facing verification failures; mirrors the W12 wire outcomes. */
    sealed interface PickupPinError {
        data class Invalid(val attemptsRemaining: Int? = null) : PickupPinError
        data object Expired : PickupPinError
        data object Revoked : PickupPinError
        data class Locked(val retryAfterSeconds: Int? = null) : PickupPinError
        data class StaleAssignment(val message: String) : PickupPinError
        data class Failed(val message: String) : PickupPinError
    }
}
