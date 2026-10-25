package dev.ridehailing.mobile.presentation.driver.trip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStartGuard
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder and ViewModel for Driver Trip execution lifecycle (D-W10-01 through D-W10-10).
 *
 * Rules:
 * - Server authority is final (docs/01 §1.2).
 * - StartRide is guarded by current assignment, payment authorization, and verified pickup challenge (RHI-022).
 * - Duplicate Start / Complete commands are handled idempotently (RHI-004, RHI-006).
 * - UNKNOWN outcomes trigger canonical state reconciliation, never blind re-execution (docs/01 §6.13).
 * - COMPLETED is terminal for physical ride; payment capture settlement cannot roll back completion (RHI-023).
 * - Tracking stays active throughout RESERVED and ON_TRIP, and cleanly halts on OFFLINE (D-W10-09, D-W10-10).
 */
class DriverTripViewModel(
    val tripId: String,
    val driverId: String,
    val reservationId: String,
    private val tripRepository: TripRepository,
    private val driverRepository: DriverRepository? = null,
    private val trackingCoordinator: DriverTrackingCoordinator? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow<DriverTripUiState>(DriverTripUiState.Loading)
    val uiState: StateFlow<DriverTripUiState> = _uiState.asStateFlow()

    private var currentPickupVerification: PickupVerificationState = PickupVerificationState.Unverified
    private var lastKnownSnapshot: TripSnapshot? = null

    val canStartTrip: Boolean
        get() {
            val snapshot = lastKnownSnapshot ?: return false
            return TripStartGuard.canStart(
                trip = snapshot,
                driverId = driverId,
                reservationId = reservationId,
                pickupVerificationState = currentPickupVerification
            )
        }

    init {
        loadTrip()
    }

    fun onAction(action: DriverTripUiAction) {
        when (action) {
            DriverTripUiAction.StartRide -> startRide()
            DriverTripUiAction.CompleteRide -> completeRide()
            DriverTripUiAction.Refresh -> loadTrip()
            DriverTripUiAction.ReconcileUnknown -> reconcileUnknown()
            DriverTripUiAction.DriverGoOffline -> driverGoOffline()
            is DriverTripUiAction.VerifyPickupMock -> verifyPickup(action.challengeId)
        }
    }

    private fun loadTrip() {
        _uiState.value = DriverTripUiState.Loading
        viewModelScope.launch {
            tripRepository.getTripById(tripId).fold(
                onSuccess = { snapshot ->
                    if (snapshot == null) {
                        _uiState.value = DriverTripUiState.Error("Active trip not found on dispatch authority.")
                    } else {
                        lastKnownSnapshot = snapshot
                        mapSnapshotToUiState(snapshot)
                    }
                },
                onFailure = { error ->
                    _uiState.value = DriverTripUiState.Error(error.message ?: "Failed to load trip state.")
                }
            )
        }
    }

    fun startRide() {
        val snapshot = lastKnownSnapshot ?: return
        if (!canStartTrip) return

        val challengeId = (currentPickupVerification as? PickupVerificationState.Verified)?.challengeId
        _uiState.value = DriverTripUiState.Starting(
            trip = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot),
            pickupVerificationState = currentPickupVerification
        )

        viewModelScope.launch {
            tripRepository.startTrip(
                tripId = tripId,
                expectedVersion = snapshot.statusVersion,
                driverId = driverId,
                reservationId = reservationId,
                pickupChallengeId = challengeId
            ).fold(
                onSuccess = { updated ->
                    lastKnownSnapshot = updated
                    mapSnapshotToUiState(updated)
                },
                onFailure = { error ->
                    handleMutationFailure(error, pendingAction = "START")
                }
            )
        }
    }

    fun completeRide() {
        val snapshot = lastKnownSnapshot ?: return
        if (snapshot.state != "IN_PROGRESS") return

        _uiState.value = DriverTripUiState.Completing(
            trip = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot)
        )

        viewModelScope.launch {
            tripRepository.completeTrip(
                tripId = tripId,
                expectedVersion = snapshot.statusVersion,
                driverId = driverId,
                reservationId = reservationId
            ).fold(
                onSuccess = { updated ->
                    lastKnownSnapshot = updated
                    mapSnapshotToUiState(updated)
                },
                onFailure = { error ->
                    handleMutationFailure(error, pendingAction = "COMPLETE")
                }
            )
        }
    }

    private fun reconcileUnknown() {
        _uiState.value = DriverTripUiState.Loading
        viewModelScope.launch {
            // Reconcile by reading canonical state, NEVER by blindly re-issuing mutations (docs/01 §6.13)
            tripRepository.getTripById(tripId).fold(
                onSuccess = { snapshot ->
                    if (snapshot != null) {
                        lastKnownSnapshot = snapshot
                        mapSnapshotToUiState(snapshot)
                    } else {
                        _uiState.value = DriverTripUiState.Error("Failed to reconcile trip with dispatch authority.")
                    }
                },
                onFailure = { error ->
                    _uiState.value = DriverTripUiState.Error("Reconciliation failed: ${error.message}")
                }
            )
        }
    }

    private fun verifyPickup(challengeId: String) {
        currentPickupVerification = PickupVerificationState.Verified(
            challengeId = challengeId,
            verifiedAt = System.currentTimeMillis().toString()
        )
        val snapshot = lastKnownSnapshot
        if (snapshot != null) {
            mapSnapshotToUiState(snapshot)
        }
    }

    private fun driverGoOffline() {
        viewModelScope.launch {
            driverRepository?.goOffline()
            trackingCoordinator?.stopTracking()
        }
    }

    private fun handleMutationFailure(error: Throwable, pendingAction: String) {
        val lastTrip = lastKnownSnapshot?.let { DriverTripUiState.ActiveDriverTripInfo.fromDomain(it) }
        val appError = (error as? AppErrorException)?.error
        when (appError) {
            is AppError.UnknownOutcome -> {
                _uiState.value = DriverTripUiState.UnknownOutcome(
                    message = appError.message,
                    pendingAction = pendingAction,
                    lastKnownTrip = lastTrip
                )
            }
            is AppError.Conflict -> {
                _uiState.value = DriverTripUiState.Conflict(
                    message = appError.message,
                    lastKnownTrip = lastTrip
                )
            }
            else -> {
                _uiState.value = DriverTripUiState.Error(
                    message = error.message ?: "Operation failed. Please try again."
                )
            }
        }
    }

    private fun mapSnapshotToUiState(snapshot: TripSnapshot) {
        val info = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot)
        when (snapshot.state) {
            "DRIVER_ACCEPTED" -> {
                _uiState.value = DriverTripUiState.Accepted(
                    trip = info,
                    pickupVerificationState = currentPickupVerification
                )
            }
            "READY_TO_START" -> {
                _uiState.value = DriverTripUiState.ReadyToStart(
                    trip = info,
                    pickupVerificationState = currentPickupVerification
                )
            }
            "IN_PROGRESS" -> {
                _uiState.value = DriverTripUiState.InProgress(
                    trip = info,
                    driverStatus = DriverStatus.ON_TRIP
                )
            }
            "COMPLETED" -> {
                // Truthful payment presentation (D-W10-08)
                val paymentState = if (snapshot.isPaymentAuthorized) {
                    PaymentReceiptState.Captured("op-${snapshot.tripId}", snapshot.lastUpdatedAt)
                } else {
                    PaymentReceiptState.PendingReview("op-${snapshot.tripId}", "Capture pending review")
                }
                _uiState.value = DriverTripUiState.Completed(
                    trip = info,
                    paymentState = paymentState,
                    rideCompletionText = "Trip complete",
                    paymentStatusText = if (paymentState is PaymentReceiptState.Captured) "Payment captured" else "Payment pending/review"
                )
            }
            else -> {
                _uiState.value = DriverTripUiState.Conflict(
                    message = "Trip entered state '${snapshot.state}'.",
                    lastKnownTrip = info
                )
            }
        }
    }

    companion object {
        fun provideFactory(
            tripId: String,
            driverId: String,
            reservationId: String,
            tripRepository: TripRepository,
            driverRepository: DriverRepository? = null,
            trackingCoordinator: DriverTrackingCoordinator? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverTripViewModel(
                    tripId = tripId,
                    driverId = driverId,
                    reservationId = reservationId,
                    tripRepository = tripRepository,
                    driverRepository = driverRepository,
                    trackingCoordinator = trackingCoordinator
                ) as T
            }
        }
    }
}

