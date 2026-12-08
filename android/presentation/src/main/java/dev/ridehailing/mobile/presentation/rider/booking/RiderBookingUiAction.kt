package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.map.MapPointTarget
import dev.ridehailing.mobile.presentation.rider.booking.search.RiderPlaceSuggestion

/**
 * Screen UiActions for Rider booking (A-W04-M02, D-W02-04 conventions).
 * All UI events are discrete typed actions; duplicate/in-flight submits are gated by the
 * ViewModel, never by the composable.
 */
sealed interface RiderBookingUiAction {
    data class PickupLatitudeChanged(val value: String) : RiderBookingUiAction
    data class PickupLongitudeChanged(val value: String) : RiderBookingUiAction
    data class DropoffLatitudeChanged(val value: String) : RiderBookingUiAction
    data class DropoffLongitudeChanged(val value: String) : RiderBookingUiAction

    /** Commercial parity selection; the server remains pricing authority. */
    data class ServiceTierChanged(val value: String) : RiderBookingUiAction
    data class PaymentMethodChanged(val value: String) : RiderBookingUiAction

    /** Types into the promo field; the code is only used after [ApplyPromo]. */
    data class PromoCodeChanged(val value: String) : RiderBookingUiAction

    /** Applies the trimmed, upper-cased promo code and asks for a new quote. */
    data class ApplyPromo(val code: String) : RiderBookingUiAction

    /** Removes the applied promo and asks the server for an un-discounted quote. */
    data object ClearPromo : RiderBookingUiAction

    /** Explicit "Cập nhật giá" / retry for the current inputs. */
    data object RefreshQuote : RiderBookingUiAction

    /** Sent by the screen when the displayed quote passes its server expiry. */
    data object QuoteExpired : RiderBookingUiAction

    /**
     * W14 map slice: one point was selected (or re-selected) on the map.
     * Carries an already-validated [GeoPoint]; the ViewModel formats it into
     * the canonical coordinate strings, so the map remains an input device and
     * never becomes a second business authority.
     */
    data class MapPointSelected(
        val target: MapPointTarget,
        val point: GeoPoint,
    ) : RiderBookingUiAction

    /**
     * Automatic first attempt on screen entry. Unlike [RefreshPickupLocation]
     * it never overwrites an already resolved real pickup point.
     */
    data object StartPickupLocation : RiderBookingUiAction

    /** Explicit "Bật GPS"/"Cập nhật vị trí" request (always reads a fresh real fix). */
    data object RefreshPickupLocation : RiderBookingUiAction

    /** The runtime permission dialog was denied or dismissed. */
    data object PickupLocationPermissionDenied : RiderBookingUiAction

    /** Typed destination query; the ViewModel debounces real OSM search. */
    data class DestinationQueryChanged(val value: String) : RiderBookingUiAction

    /** A real OSM result was chosen; it becomes the canonical dropoff point. */
    data class DestinationSelected(val place: RiderPlaceSuggestion) : RiderBookingUiAction

    /** Re-runs the current query immediately after an error/empty result. */
    data object RetryDestinationSearch : RiderBookingUiAction

    /** Typed stop query; uses the same real OSM search as the destination. */
    data class StopQueryChanged(val value: String) : RiderBookingUiAction

    /** A real OSM result was chosen as the single intermediate stop. */
    data class StopSelected(val place: RiderPlaceSuggestion) : RiderBookingUiAction

    /** Removes the optional stop and asks for a fresh two-point quote. */
    data object RemoveStop : RiderBookingUiAction

    /** Re-runs the current stop query after an error/empty result. */
    data object RetryStopSearch : RiderBookingUiAction

    /** Selects immediate booking or one of the supported future windows. */
    data class ScheduledTimingChanged(val timing: RiderScheduledTiming) : RiderBookingUiAction

    /** Closes the "Đã lên lịch" confirmation dialog without cancelling. */
    data object DismissScheduledConfirmation : RiderBookingUiAction

    /** Cancels the scheduled ride shown in the confirmation dialog. */
    data class CancelScheduledRide(val scheduledRideId: String) : RiderBookingUiAction

    /**
     * Consumes the one-shot "Đặt lại" journey offered by a failed Trip
     * (pickup/dropoff/stops + real labels), restores it and re-quotes. The
     * handoff is cleared after this action, so a stale draft can never leak
     * into a later unrelated booking.
     */
    data object ConsumeRebookHandoff : RiderBookingUiAction

    /** Starts a new logical submit (new idempotency key) from an input-bearing state. */
    data object SubmitRide : RiderBookingUiAction

    /** Resumes the retained pending submit with THE SAME key (NetworkUnavailable only). */
    data object RetryPending : RiderBookingUiAction

    /** Returns a terminal error state to Editing with inputs retained. */
    data object DismissError : RiderBookingUiAction

    /**
     * Re-reads the canonical Trip snapshot for the created Trip so the
     * confirmation screen converges on server truth (for example a Trip the
     * backend has already moved to `MATCH_FAILED` while this screen still said
     * `MATCHING`). It never invents a state: the value rendered is whatever
     * `GET /rides/{tripId}` returns.
     */
    data object RefreshCreatedTrip : RiderBookingUiAction

    /**
     * Leaves a terminal created Trip behind so a new, legitimate booking can be
     * started. The retained pickup/dropoff/quote stay as the draft; the
     * idempotency key for the next submit is minted by the canonical
     * CreateRide use case, never here.
     */
    data object StartNewBooking : RiderBookingUiAction
}
