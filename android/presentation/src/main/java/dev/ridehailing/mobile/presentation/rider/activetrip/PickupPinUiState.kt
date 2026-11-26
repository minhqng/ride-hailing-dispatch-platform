package dev.ridehailing.mobile.presentation.rider.activetrip

/**
 * Render state for the Rider-visible Pickup PIN (A-W12-M07, RHI-029).
 *
 * The clear PIN lives only in this in-memory state while the current
 * assignment is rendered. It is never persisted to DataStore, logged,
 * signalled, or exposed on terminal/recovering screens.
 */
sealed interface PickupPinUiState {

    /** The authenticated challenge read is in flight. */
    data object Loading : PickupPinUiState

    /**
     * Server-issued [pin] with its server-owned [expiresAt] timestamp.
     * [pin] must be exactly six ASCII digits; invalid wire data becomes
     * [Unavailable] before it reaches this state.
     */
    data class Pin(
        val pin: String,
        val expiresAt: String
    ) : PickupPinUiState

    /** No displayable current-assignment challenge; never invent a PIN. */
    data object Unavailable : PickupPinUiState
}

/** Groups the six-digit PIN as `123 456` for visual scanning. */
internal fun formatPickupPin(pin: String): String = pin.chunked(3).joinToString(" ")

/**
 * Screen-reader label that speaks each digit separately, so "0" and "O"
 * cannot be confused, plus an explicit grouped visual value.
 */
internal fun pickupPinContentDescription(pin: String): String =
    "Mã PIN đón khách ${pin.toList().joinToString(" ")}"

/**
 * Returns the PIN state only for the two assignment states that may display it.
 * Recovering and terminal states structurally return null, so an old PIN can
 * never revive after a rescue, cancellation or completion.
 */
internal fun RiderActiveTripUiState.Canonical.pickupPinOrNull(): PickupPinUiState? =
    when (this) {
        is RiderActiveTripUiState.Accepted -> pickupPin
        is RiderActiveTripUiState.ReadyToStart -> pickupPin
        else -> null
    }
