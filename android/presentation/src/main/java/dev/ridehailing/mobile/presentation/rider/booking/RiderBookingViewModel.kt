package dev.ridehailing.mobile.presentation.rider.booking

import androidx.lifecycle.ViewModel
import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * State holder and ViewModel for Rider Booking form (docs/04 §W4).
 *
 * Rules:
 * - Validates coordinate input locally using domain [GeoPoint].
 * - Exposes [FarePreviewState] contract without fabricating server pricing endpoints.
 * - Hands off validated intent to Member A's CreateRide binding.
 */
class RiderBookingViewModel(
    var onBookRide: ((pickup: GeoPoint, dropoff: GeoPoint) -> Unit)? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(RiderBookingUiState())
    val uiState: StateFlow<RiderBookingUiState> = _uiState.asStateFlow()

    init {
        validateInputs()
    }

    fun onAction(action: RiderBookingUiAction) {
        when (action) {
            is RiderBookingUiAction.UpdatePickupLat -> {
                _uiState.update { it.copy(pickupLatText = action.value) }
                validateInputs()
            }
            is RiderBookingUiAction.UpdatePickupLon -> {
                _uiState.update { it.copy(pickupLonText = action.value) }
                validateInputs()
            }
            is RiderBookingUiAction.UpdateDropoffLat -> {
                _uiState.update { it.copy(dropoffLatText = action.value) }
                validateInputs()
            }
            is RiderBookingUiAction.UpdateDropoffLon -> {
                _uiState.update { it.copy(dropoffLonText = action.value) }
                validateInputs()
            }
            is RiderBookingUiAction.RequestFarePreview -> {
                validateInputs()
                if (_uiState.value.validationError == null) {
                    _uiState.update {
                        it.copy(
                            farePreviewState = FarePreviewState.Unavailable(
                                "Authoritative fare estimate is calculated by server upon ride creation."
                            )
                        )
                    }
                }
            }
            is RiderBookingUiAction.SubmitBooking -> {
                validateInputs()
                val current = _uiState.value
                if (current.validationError == null && current.validatedPickup != null && current.validatedDropoff != null) {
                    onBookRide?.invoke(current.validatedPickup, current.validatedDropoff)
                }
            }
            is RiderBookingUiAction.ClearError -> {
                _uiState.update { it.copy(bookingError = null) }
            }
        }
    }

    private fun validateInputs() {
        val state = _uiState.value
        val pLat = state.pickupLatText.toDoubleOrNull()
        val pLon = state.pickupLonText.toDoubleOrNull()
        val dLat = state.dropoffLatText.toDoubleOrNull()
        val dLon = state.dropoffLonText.toDoubleOrNull()

        if (pLat == null || pLon == null) {
            _uiState.update {
                it.copy(
                    validationError = "Invalid pickup coordinates.",
                    validatedPickup = null
                )
            }
            return
        }

        if (dLat == null || dLon == null) {
            _uiState.update {
                it.copy(
                    validationError = "Invalid dropoff coordinates.",
                    validatedDropoff = null
                )
            }
            return
        }

        val pickup = try {
            GeoPoint(pLat, pLon)
        } catch (_: IllegalArgumentException) {
            _uiState.update {
                it.copy(
                    validationError = "Pickup coordinates out of geographic range.",
                    validatedPickup = null
                )
            }
            return
        }

        val dropoff = try {
            GeoPoint(dLat, dLon)
        } catch (_: IllegalArgumentException) {
            _uiState.update {
                it.copy(
                    validationError = "Dropoff coordinates out of geographic range.",
                    validatedDropoff = null
                )
            }
            return
        }

        if (pickup.latitude == dropoff.latitude && pickup.longitude == dropoff.longitude) {
            _uiState.update {
                it.copy(
                    validationError = "Pickup and dropoff locations cannot be identical.",
                    validatedPickup = pickup,
                    validatedDropoff = dropoff
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                validationError = null,
                validatedPickup = pickup,
                validatedDropoff = dropoff
            )
        }
    }
}
