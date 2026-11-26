package dev.ridehailing.mobile.presentation.rider.booking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.CreateRideDecision
import dev.ridehailing.mobile.domain.trip.CreateRideUseCase
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.map.MapCoordinates
import dev.ridehailing.mobile.presentation.map.MapPointTarget
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder and ViewModel for Rider booking (A-W04-M02, docs/05A §8.3, docs/02 §3.1).
 *
 * Rules:
 * - Exposes a single immutable StateFlow of [RiderBookingUiState]; events arrive as [RiderBookingUiAction].
 * - Owns the [CreateRideUseCase] instance, so the pending logical submit and its stable
 *   idempotency key live in ViewModel scope and survive configuration changes. No composable
 *   `remember` value ever owns the key.
 * - Duplicate submits while Submitting/CheckingExistingTrip are dropped by a synchronous
 *   in-flight gate (Main thread) backed by the use-case pending guard (D §3.6, UX only;
 *   backend RHI-006 is final authority).
 * - A key is generated only when a VALID logical submit begins; local validation failures
 *   never mint one.
 * - `activeTripId` is written to [RecoveryPreferencesRepository] ONLY after canonical server
 *   evidence (Created from fresh create, same-key replay, or active-trip reconciliation),
 *   never optimistically. Local storage stays a recovery marker, not Trip authority.
 * - Auth/session failures surface as fail-closed terminal state; no fake credential is ever
 *   introduced (session ownership stays with the platform auth flow).
 * - When no repository is wired (standalone shell, same precedent as RiderHomeViewModel),
 *   the form renders with submit disabled instead of fabricating behavior.
 */
class RiderBookingViewModel(
    tripRepository: TripRepository? = null,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null,
    keyGenerator: () -> String = { UUID.randomUUID().toString() }
) : ViewModel() {

    private val createRideUseCase = tripRepository?.let { CreateRideUseCase(it, keyGenerator) }

    private val _uiState =
        MutableStateFlow<RiderBookingUiState>(
            RiderBookingUiState.Editing(canSubmit = createRideUseCase != null && RiderBookingInput().isComplete)
        )
    val uiState: StateFlow<RiderBookingUiState> =
        _uiState.asStateFlow()

    private var submissionInFlight = false

    /**
     * Production composition factory for the RiderBooking destination (F1 repair).
     *
     * The normal production route MUST be built through this factory with the real
     * repositories supplied downward by the application composition root, never
     * through the nullable standalone-shell constructor defaults. Parameters are
     * non-null by construction; the nullable constructor remains only as an
     * explicit test/preview seam (same precedent as RiderHomeViewModel).
     */
    class Factory(
        private val tripRepository: TripRepository,
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository,
        private val keyGenerator: () -> String = { UUID.randomUUID().toString() }
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderBookingViewModel::class.java)) {
                "RiderBookingViewModel.Factory can only create RiderBookingViewModel."
            }
            return RiderBookingViewModel(
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository,
                keyGenerator = keyGenerator
            ) as T
        }
    }

    fun onAction(action: RiderBookingUiAction) {
        when (action) {
            is RiderBookingUiAction.PickupLatitudeChanged ->
                updateInput { copy(pickupLatitude = action.value) }
            is RiderBookingUiAction.PickupLongitudeChanged ->
                updateInput { copy(pickupLongitude = action.value) }
            is RiderBookingUiAction.DropoffLatitudeChanged ->
                updateInput { copy(dropoffLatitude = action.value) }
            is RiderBookingUiAction.DropoffLongitudeChanged ->
                updateInput { copy(dropoffLongitude = action.value) }
            is RiderBookingUiAction.ServiceTierChanged ->
                updateInput {
                    if (action.value in RiderBookingInput.serviceTiers) {
                        copy(serviceTier = action.value)
                    } else {
                        this
                    }
                }
            is RiderBookingUiAction.PaymentMethodChanged ->
                updateInput {
                    if (action.value in RiderBookingInput.paymentMethods) {
                        copy(paymentMethod = action.value)
                    } else {
                        this
                    }
                }
            is RiderBookingUiAction.MapPointSelected ->
                updateInput { applyMapPoint(action.target, action.point) }
            is RiderBookingUiAction.SubmitRide -> submitRide()
            is RiderBookingUiAction.RetryPending -> retryPending()
            is RiderBookingUiAction.DismissError -> dismissError()
        }
    }

    private fun currentInput(): RiderBookingInput? = when (val state = _uiState.value) {
        is RiderBookingUiState.Editing -> state.input
        is RiderBookingUiState.ValidationError -> state.input
        is RiderBookingUiState.Failed -> state.input
        // NetworkUnavailable retains pending under its original key: field edits must not
        // fork a second logical submit, and in-flight/terminal states carry no form.
        else -> null
    }

    private fun updateInput(transform: RiderBookingInput.() -> RiderBookingInput) {
        val input = currentInput() ?: return
        val updated = input.transform()
        _uiState.value = RiderBookingUiState.Editing(
            input = updated,
            canSubmit = createRideUseCase != null && updated.isComplete
        )
    }

    /**
     * W14 map slice: maps one validated map selection onto the canonical
     * coordinate strings. The formatted strings remain the single source of
     * truth consumed by [parseCoordinates], so map selection and manual entry
     * share one input path and can never diverge. Locale-independent format
     * keeps lat/lon order unambiguous.
     */
    private fun RiderBookingInput.applyMapPoint(
        target: MapPointTarget,
        point: GeoPoint
    ): RiderBookingInput {
        val latitude = MapCoordinates.formatCoordinate(point.latitude)
        val longitude = MapCoordinates.formatCoordinate(point.longitude)
        return when (target) {
            MapPointTarget.PICKUP -> copy(
                pickupLatitude = latitude,
                pickupLongitude = longitude
            )
            MapPointTarget.DROPOFF -> copy(
                dropoffLatitude = latitude,
                dropoffLongitude = longitude
            )
        }
    }

    private fun dismissError() {
        val input = currentInput() ?: return
        _uiState.value = RiderBookingUiState.Editing(
            input = input,
            canSubmit = createRideUseCase != null && input.isComplete
        )
    }

    private fun submitRide() {
        val useCase = createRideUseCase ?: return
        val input = currentInput() ?: return
        if (submissionInFlight || useCase.hasPendingSubmit()) return
        val coordinates = parseCoordinates(input) ?: return

        submissionInFlight = true
        _uiState.value = RiderBookingUiState.Submitting()
        viewModelScope.launch {
            try {
                applyDecision(useCase.submit(coordinates.first, coordinates.second, input.serviceTier, input.paymentMethod), input)
            } finally {
                submissionInFlight = false
            }
        }
    }

    private fun retryPending() {
        val useCase = createRideUseCase ?: return
        if (_uiState.value !is RiderBookingUiState.NetworkUnavailable) return
        if (submissionInFlight || !useCase.hasPendingSubmit()) return

        submissionInFlight = true
        val retainedInput = (_uiState.value as RiderBookingUiState.NetworkUnavailable).input
        _uiState.value = RiderBookingUiState.CheckingExistingTrip()
        viewModelScope.launch {
            try {
                applyDecision(useCase.retryPending(), retainedInput)
            } finally {
                submissionInFlight = false
            }
        }
    }

    /** Structural local validation only; the server remains authoritative. */
    private fun parseCoordinates(input: RiderBookingInput): Pair<GeoPoint, GeoPoint>? {
        val pickupLat = input.pickupLatitude.toDoubleOrNull()
        val pickupLon = input.pickupLongitude.toDoubleOrNull()
        val dropoffLat = input.dropoffLatitude.toDoubleOrNull()
        val dropoffLon = input.dropoffLongitude.toDoubleOrNull()
        if (pickupLat == null || pickupLon == null || dropoffLat == null || dropoffLon == null) {
            _uiState.value = RiderBookingUiState.ValidationError(
                message = "Enter valid decimal coordinates for pickup and dropoff.",
                input = input
            )
            return null
        }
        return try {
            Pair(GeoPoint(pickupLat, pickupLon), GeoPoint(dropoffLat, dropoffLon))
        } catch (_: IllegalArgumentException) {
            _uiState.value = RiderBookingUiState.ValidationError(
                message = "Coordinates are out of range: latitude -90..90, longitude -180..180.",
                input = input
            )
            null
        }
    }

    private suspend fun applyDecision(decision: CreateRideDecision, input: RiderBookingInput) {
        when (decision) {
            is CreateRideDecision.Created -> {
                // Canonical server evidence only: persist the recovery marker, then render.
                // A failing marker write must not hide an authoritative Trip.
                try {
                    recoveryPreferencesRepository?.setActiveTripId(decision.snapshot.tripId)
                } catch (_: Exception) {
                }
                _uiState.value = RiderBookingUiState.Created(
                    tripId = decision.snapshot.tripId,
                    tripState = decision.snapshot.state,
                    statusVersion = decision.snapshot.statusVersion,
                    fareAmountMinor = decision.snapshot.fareAmountMinor,
                    fareCurrency = decision.snapshot.fareCurrency,
                    createdAt = decision.snapshot.createdAt,
                    serviceTier = decision.snapshot.serviceTier ?: input.serviceTier,
                    paymentMethod = decision.snapshot.paymentMethod ?: input.paymentMethod
                )
            }
            // Ambiguous POST with no active Trip after the bounded automatic re-POST:
            // keep the pending submit and let an explicit user retry resume it.
            is CreateRideDecision.AwaitingConfirm ->
                _uiState.value = RiderBookingUiState.NetworkUnavailable(
                    message = "The ride request could not be confirmed with the server. " +
                        "Retry to resume the same request; no duplicate will be created.",
                    input = input
                )
            is CreateRideDecision.ReconciliationUnavailable ->
                _uiState.value = RiderBookingUiState.NetworkUnavailable(
                    message = decision.error.message,
                    input = input
                )
            is CreateRideDecision.Rejected ->
                _uiState.value = when (val error = decision.error) {
                    is AppError.Validation -> RiderBookingUiState.ValidationError(
                        message = error.message,
                        input = input
                    )
                    is AppError.Auth, is AppError.Permission ->
                        RiderBookingUiState.Failed(
                            message = error.message,
                            input = input
                        )
                    else ->
                        RiderBookingUiState.Failed(
                            message = error.message,
                            input = input
                        )
                }
            // Defensive: the synchronous gate above should have dropped these already.
            is CreateRideDecision.AlreadyInProgress,
            is CreateRideDecision.NoPendingOperation -> Unit
        }
    }
}
