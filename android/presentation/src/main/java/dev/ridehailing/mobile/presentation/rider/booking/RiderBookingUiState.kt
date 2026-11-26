package dev.ridehailing.mobile.presentation.rider.booking

/**
 * Rider booking form input holder (A-W04-M02).
 * Raw strings: parsing and range validation happen on submit; the server remains authoritative.
 */
data class RiderBookingInput(
    val pickupLatitude: String = "",
    val pickupLongitude: String = "",
    val dropoffLatitude: String = "",
    val dropoffLongitude: String = "",
    /** Commercial parity selection; defaults reproduce the legacy contract. */
    val serviceTier: String = MOTORBIKE,
    val paymentMethod: String = CASH
) {
    val isComplete: Boolean =
        pickupLatitude.isNotBlank() && pickupLongitude.isNotBlank() &&
            dropoffLatitude.isNotBlank() && dropoffLongitude.isNotBlank()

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
 */
sealed interface RiderBookingUiState {

    data class Editing(
        val input: RiderBookingInput = RiderBookingInput(),
        val canSubmit: Boolean = false
    ) : RiderBookingUiState

    data class Submitting(
        val statusMessage: String = "Submitting ride request…"
    ) : RiderBookingUiState

    data class CheckingExistingTrip(
        val statusMessage: String = "Checking existing trip with server…"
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
