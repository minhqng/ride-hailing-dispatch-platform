package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.trip.RideQuote
import dev.ridehailing.mobile.domain.trip.ScheduledRide
import dev.ridehailing.mobile.presentation.rider.booking.search.RiderPlaceSuggestion

/**
 * Rider booking form input holder (A-W04-M02).
 * Raw strings: parsing and range validation happen on submit; the server remains authoritative.
 * Labels are human summaries of a real selected point (GPS reverse geocode or
 * OSM search hit); they never replace the coordinates.
 */
data class RiderBookingInput(
    val pickupLatitude: String = "",
    val pickupLongitude: String = "",
    val dropoffLatitude: String = "",
    val dropoffLongitude: String = "",
    /** Commercial parity selection; defaults reproduce the legacy contract. */
    val serviceTier: String = MOTORBIKE,
    val paymentMethod: String = CASH,
    /** Human label for the real pickup point; null when only coordinates are known. */
    val pickupLabel: String? = null,
    /** Human label for the real OSM destination; null for a map/manual point. */
    val dropoffLabel: String? = null,
    /** Raw promo input; only [appliedPromoCode] is sent to the server. */
    val promoCodeInput: String = "",
    /** Server-validated promo currently applied to the quote, if any. */
    val appliedPromoCode: String? = null,
    /** Optional single intermediate stop; all three fields move together. */
    val stopLatitude: String = "",
    val stopLongitude: String = "",
    val stopLabel: String? = null
) {
    val isComplete: Boolean =
        pickupLatitude.isNotBlank() && pickupLongitude.isNotBlank() &&
            dropoffLatitude.isNotBlank() && dropoffLongitude.isNotBlank()

    val hasStop: Boolean
        get() = stopLatitude.isNotBlank() && stopLongitude.isNotBlank()

    companion object {
        const val MOTORBIKE = "MOTORBIKE"
        const val CAR = "CAR"
        const val LARGE_CAR = "LARGE_CAR"
        const val CASH = "CASH"
        const val CARD = "CARD"
        const val WALLET = "WALLET"

        val serviceTiers: List<String> = listOf(MOTORBIKE, CAR, LARGE_CAR)
        val paymentMethods: List<String> = listOf(CASH, CARD, WALLET)
    }
}

enum class RiderPickupLocationStatus {
    IDLE,
    LOCATING,
    READY,
    PERMISSION_REQUIRED,
    UNAVAILABLE
}

/**
 * Truthful device-location state for the pickup point. Coordinates live only
 * in [RiderBookingInput]; a fake/default point is never created here.
 */
data class RiderPickupLocationUiState(
    val status: RiderPickupLocationStatus = RiderPickupLocationStatus.IDLE,
    val label: String? = null,
    val message: String? = null
)

/**
 * Server quote lifecycle for the current form inputs.
 *
 * Only [Ready] carries a fare, and that fare is verbatim server data. [Failed]
 * keeps the stable wire code (PROMO_INVALID / ROUTE_UNAVAILABLE / …) so the
 * screen can explain a rejected promo or routing outage without parsing text.
 */
sealed interface RiderQuoteUiState {
    data object Idle : RiderQuoteUiState
    data object Loading : RiderQuoteUiState
    data class Ready(
        val quote: RideQuote,
        /** True once the server expiry instant has passed. */
        val stale: Boolean = false
    ) : RiderQuoteUiState

    data class Failed(
        val code: String?,
        val message: String,
        /**
         * Previous redeemable fare, kept when a multi-stop quote request is
         * rejected. It is display-only and never re-enables submission.
         */
        val previousQuote: RideQuote? = null
    ) : RiderQuoteUiState
}

/** Booking time choice. [minutes] is null for the unchanged immediate path. */
enum class RiderScheduledTiming(val label: String, val minutes: Int?) {
    NOW("Bây giờ", null),
    MINUTES_15("15 phút", 15),
    MINUTES_30("30 phút", 30),
    MINUTES_60("60 phút", 60);

    val isScheduled: Boolean get() = minutes != null
}

/** Real OSM destination search state (debounced, five hits, Vietnam only). */
sealed interface RiderDestinationSearchUiState {
    data object Idle : RiderDestinationSearchUiState
    data object Searching : RiderDestinationSearchUiState
    data class Results(val places: List<RiderPlaceSuggestion>) : RiderDestinationSearchUiState
    data object Empty : RiderDestinationSearchUiState
    data class Failed(val message: String) : RiderDestinationSearchUiState
}

/**
 * Screen UiState for Rider booking (A-W04-M02, docs/05A §8.3).
 * Preserves the canonical CreateRide semantics: Submitting, Created, CheckingExistingTrip,
 * ValidationError and NetworkUnavailable, plus an initial Editing state and a fail-closed
 * Failed terminal for rejections that must never auto-retry (key conflict, auth).
 *
 * Rules:
 * - While Submitting or CheckingExistingTrip no second logical operation may start.
 * - Created is the W4 terminal state; onward RiderTrip navigation belongs to W5.
 * - No state ever carries a fabricated Trip; Created only wraps a server snapshot.
 * - Editing carries the real GPS pickup state and the real OSM destination search
 *   state; no curated/demo place list is ever substituted.
 */
sealed interface RiderBookingUiState {

    data class Editing(
        val input: RiderBookingInput = RiderBookingInput(),
        val canSubmit: Boolean = false,
        val pickupLocation: RiderPickupLocationUiState = RiderPickupLocationUiState(),
        val destinationQuery: String = "",
        val destinationSearch: RiderDestinationSearchUiState =
            RiderDestinationSearchUiState.Idle,
        val quote: RiderQuoteUiState = RiderQuoteUiState.Idle,
        val stopQuery: String = "",
        val stopSearch: RiderDestinationSearchUiState =
            RiderDestinationSearchUiState.Idle,
        val scheduledTiming: RiderScheduledTiming = RiderScheduledTiming.NOW,
        /** Server 201 response shown in the confirmation dialog. */
        val scheduledConfirmation: ScheduledRide? = null,
        /** Inline scheduling/cancellation failure from the server. */
        val scheduleError: String? = null,
        val isScheduling: Boolean = false
    ) : RiderBookingUiState

    data class Submitting(
        val statusMessage: String = "Đang gửi yêu cầu đặt xe…"
    ) : RiderBookingUiState

    data class CheckingExistingTrip(
        val statusMessage: String = "Đang kết nối để kiểm tra chuyến đi…"
    ) : RiderBookingUiState

    data class Created(
        val tripId: String,
        val tripState: String,
        val statusVersion: Long,
        val fareAmountMinor: Long,
        val fareCurrency: String,
        val createdAt: String,
        val serviceTier: String? = null,
        val paymentMethod: String? = null
    ) : RiderBookingUiState

    data class ValidationError(
        val message: String,
        val input: RiderBookingInput
    ) : RiderBookingUiState

    data class NetworkUnavailable(
        val message: String,
        val input: RiderBookingInput
    ) : RiderBookingUiState

    data class Failed(
        val message: String,
        val input: RiderBookingInput
    ) : RiderBookingUiState
}
