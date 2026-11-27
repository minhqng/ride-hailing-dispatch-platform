package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupChallenge
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripSnapshot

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
        val completedAt: String? = null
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
                completedAt = trip.completedAt
            )
        }
    }

    data object Loading : DriverTripUiState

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
        /** Real road-routed geometry; empty until the routing read succeeds. */
        val routePoints: List<GeoPoint> = emptyList(),
        val routeState: DriverTripRouteState = DriverTripRouteState.Idle
    ) : DriverTripUiState

    data class ReadyToStart(
        val trip: ActiveDriverTripInfo,
        val pickupVerificationState: PickupVerificationState = PickupVerificationState.Unverified,
        /** Transient, in-memory-only PIN entry state; never persisted or logged. */
        val pickupPin: PickupPinUiState = PickupPinUiState(),
        val isRefreshing: Boolean = false,
        val showUnableConfirmation: Boolean = false,
        /** Real road-routed geometry; empty until the routing read succeeds. */
        val routePoints: List<GeoPoint> = emptyList(),
        val routeState: DriverTripRouteState = DriverTripRouteState.Idle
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
        val routeState: DriverTripRouteState = DriverTripRouteState.Idle
    ) : DriverTripUiState

    data class Completing(
        val trip: ActiveDriverTripInfo
    ) : DriverTripUiState

    data class ReportingUnableToPickup(
        val trip: ActiveDriverTripInfo
    ) : DriverTripUiState

    data class Superseded(
        val trip: ActiveDriverTripInfo,
        val reason: String = "Ride entered recovery. You are no longer assigned to this trip.",
        val recovering: Boolean = false
    ) : DriverTripUiState

    data class Completed(
        val trip: ActiveDriverTripInfo,
        val paymentState: PaymentReceiptState = PaymentReceiptState.PendingCapture,
        val rideCompletionText: String = "Trip complete",
        val paymentStatusText: String = when (paymentState) {
            is PaymentReceiptState.Captured -> "Payment captured"
            is PaymentReceiptState.PendingCapture -> "Payment pending"
            is PaymentReceiptState.PendingReview -> "Payment pending/review"
            is PaymentReceiptState.Failed -> "Payment failed"
            else -> "Payment unavailable"
        }
    ) : DriverTripUiState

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

