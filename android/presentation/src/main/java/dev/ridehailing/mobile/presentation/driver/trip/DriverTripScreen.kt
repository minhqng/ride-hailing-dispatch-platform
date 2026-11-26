package dev.ridehailing.mobile.presentation.driver.trip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ConflictStateView
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Driver Trip execution screen (docs/05D §14, D-W10-01 through D-W10-10).
 *
 * Rules:
 * - Collects [DriverTripUiState] with lifecycle awareness.
 * - StartRide is disabled until READY_TO_START, payment authorized, and pickup verified (RHI-022).
 * - Authoritative local tracking state is rendered during IN_PROGRESS.
 * - COMPLETED displays truthful payment receipt status without synthetic operation keys (RHI-023).
 * - Pickup challenge verification in production fails closed until W12 server integration.
 */
@Composable
fun DriverTripScreen(
    viewModel: DriverTripViewModel,
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val canStart = viewModel.canStartTrip
    val canComplete = viewModel.canCompleteTrip
    val canReportUnable = viewModel.canReportUnableToPickup

    BackHandler(enabled = uiState is DriverTripUiState.Superseded) {
        viewModel.onAction(DriverTripUiAction.AcknowledgeSuperseded(onNavigateBack))
    }

    DriverTripScreenContent(
        uiState = uiState,
        canStart = canStart,
        canComplete = canComplete,
        onAction = viewModel::onAction,
        onNavigateBack = onNavigateBack,
        modifier = modifier,
        canReportUnable = canReportUnable
    )
}

@Composable
fun DriverTripScreenContent(
    uiState: DriverTripUiState,
    canStart: Boolean,
    onAction: (DriverTripUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = {},
    canReportUnable: Boolean = false,
    canComplete: Boolean = true
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is DriverTripUiState.Loading -> {
                LoadingState(message = "Loading trip details…")
            }
            is DriverTripUiState.Starting -> {
                LoadingState(message = "Starting ride…")
            }
            is DriverTripUiState.Completing -> {
                LoadingState(message = "Completing ride…")
            }
            is DriverTripUiState.ReportingUnableToPickup -> {
                LoadingState(message = "Reporting unable to pick up…")
            }
            is DriverTripUiState.Accepted -> {
                DriverTripDetailContent(
                    trip = uiState.trip,
                    headerChip = "Driver Accepted" to StatusStyle.NEUTRAL,
                    noticeText = "Waiting for payment authorization",
                    pickupVerification = uiState.pickupVerificationState,
                    primaryButtonText = "Start Ride (Waiting for Auth)",
                    isPrimaryEnabled = false,
                    onPrimaryClick = {},
                    canReportUnable = canReportUnable,
                    onUnableClick = { onAction(DriverTripUiAction.RequestUnableToPickup) },
                    modifier = Modifier.padding(contentPadding)
                )
                if (uiState.showUnableConfirmation) {
                    UnableToPickupConfirmationDialog(
                        onConfirm = { onAction(DriverTripUiAction.ConfirmUnableToPickup) },
                        onDismiss = { onAction(DriverTripUiAction.DismissUnableToPickupConfirmation) }
                    )
                }
            }
            is DriverTripUiState.ReadyToStart -> {
                DriverTripDetailContent(
                    trip = uiState.trip,
                    headerChip = "Ready to Start" to StatusStyle.SUCCESS,
                    noticeText = if (uiState.pickupVerificationState.isVerified)
                        "Payment authorized & pickup verified. Ready to drive."
                    else
                        "Payment authorized. Verification required before departure.",
                    pickupVerification = uiState.pickupVerificationState,
                    primaryButtonText = "Start Ride",
                    isPrimaryEnabled = canStart,
                    onPrimaryClick = { onAction(DriverTripUiAction.StartRide) },
                    canReportUnable = canReportUnable,
                    onUnableClick = { onAction(DriverTripUiAction.RequestUnableToPickup) },
                    modifier = Modifier.padding(contentPadding)
                )
                if (uiState.showUnableConfirmation) {
                    UnableToPickupConfirmationDialog(
                        onConfirm = { onAction(DriverTripUiAction.ConfirmUnableToPickup) },
                        onDismiss = { onAction(DriverTripUiAction.DismissUnableToPickupConfirmation) }
                    )
                }
            }
            is DriverTripUiState.InProgress -> {
                val (trackingLabel, trackingStyle, trackingNotice) = when (val tracking = uiState.trackingState) {
                    is TrackingState.Running -> Triple(
                        "Tracking: Active",
                        StatusStyle.SUCCESS,
                        "Foreground location tracking is actively capturing."
                    )
                    is TrackingState.Starting -> Triple(
                        "Tracking: Starting",
                        StatusStyle.WARNING,
                        "Starting foreground location tracking…"
                    )
                    is TrackingState.Stopping -> Triple(
                        "Tracking: Stopping",
                        StatusStyle.WARNING,
                        "Stopping foreground location tracking…"
                    )
                    is TrackingState.RecoveryRequired -> Triple(
                        "Tracking: Recovery Required",
                        StatusStyle.ERROR,
                        "Tracking recovery required: ${tracking.reason}"
                    )
                    is TrackingState.Error -> Triple(
                        "Tracking: Error",
                        StatusStyle.ERROR,
                        "Tracking error: ${tracking.message}"
                    )
                    is TrackingState.Stopped -> Triple(
                        "Tracking: Stopped",
                        StatusStyle.WARNING,
                        "Location tracking is not running. Driver location is not being uploaded."
                    )
                }

                DriverTripDetailContent(
                    trip = uiState.trip,
                    headerChip = "Ride In Progress" to StatusStyle.SUCCESS,
                    trackingChip = trackingLabel to trackingStyle,
                    noticeText = trackingNotice,
                    pickupVerification = null,
                    primaryButtonText = "Complete Ride",
                    isPrimaryEnabled = canComplete,
                    onPrimaryClick = { onAction(DriverTripUiAction.CompleteRide) },
                    modifier = Modifier.padding(contentPadding)
                )
            }
            is DriverTripUiState.Completed -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(Spacing.large)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    StatusChip(
                        label = "Completed",
                        style = StatusStyle.SUCCESS,
                        modifier = Modifier.testTag("driver_trip_completed_chip")
                    )
                    Spacer(modifier = Modifier.height(Spacing.medium))
                    Text(
                        text = uiState.rideCompletionText,
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Spacer(modifier = Modifier.height(Spacing.small))

                    val (payLabel, payStyle) = when (uiState.paymentState) {
                        is PaymentReceiptState.Captured -> "Payment: Captured" to StatusStyle.SUCCESS
                        is PaymentReceiptState.PendingCapture -> "Payment: Pending Settlement" to StatusStyle.NEUTRAL
                        is PaymentReceiptState.PendingReview -> "Payment: Pending Review" to StatusStyle.WARNING
                        is PaymentReceiptState.Failed -> "Payment: Failed" to StatusStyle.ERROR
                        else -> "Payment: Unavailable" to StatusStyle.NEUTRAL
                    }
                    StatusChip(label = payLabel, style = payStyle)

                    Spacer(modifier = Modifier.height(Spacing.large))
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(Spacing.medium)) {
                            Text(text = "Trip: ${uiState.trip.tripId}", style = MaterialTheme.typography.bodyMedium)
                            Text(text = "Fare: ${uiState.trip.fareAmountMinor} ${uiState.trip.fareCurrency}", style = MaterialTheme.typography.bodyLarge)
                        }
                    }

                    Spacer(modifier = Modifier.height(Spacing.large))
                    PrimaryButton(
                        text = "Go Offline & Finish",
                        onClick = {
                            onAction(DriverTripUiAction.DriverGoOffline(onNavigateBack))
                        },
                        modifier = Modifier.fillMaxWidth(0.8f)
                    )
                }
            }
            is DriverTripUiState.Superseded -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(Spacing.large)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    StatusChip(
                        label = "Assignment Released",
                        style = StatusStyle.WARNING,
                        modifier = Modifier.testTag("driver_trip_superseded_chip")
                    )
                    Spacer(modifier = Modifier.height(Spacing.medium))
                    Text(
                        text = if (uiState.recovering) "Ride in Recovery" else "Assignment Ended",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Spacer(modifier = Modifier.height(Spacing.small))
                    Text(
                        text = uiState.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(Spacing.large))
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(Spacing.medium)) {
                            Text(text = "Trip: ${uiState.trip.tripId}", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (uiState.recovering) "Status: RECOVERING"
                                else "Status: ${uiState.trip.state.replace('_', ' ')}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(Spacing.large))
                    PrimaryButton(
                        text = "Return to Dashboard",
                        onClick = {
                            onAction(DriverTripUiAction.AcknowledgeSuperseded(onNavigateBack))
                        },
                        modifier = Modifier
                            .fillMaxWidth(0.8f)
                            .testTag("driver_trip_superseded_return_button")
                    )
                }
            }
            is DriverTripUiState.Conflict -> {
                ConflictStateView(
                    title = "Trip State Conflict",
                    message = uiState.message,
                    onRefresh = { onAction(DriverTripUiAction.Refresh) },
                    modifier = Modifier.padding(contentPadding)
                )
            }
            is DriverTripUiState.UnknownOutcome -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(Spacing.large)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    StatusChip(label = "Unknown Outcome", style = StatusStyle.WARNING)
                    Spacer(modifier = Modifier.height(Spacing.medium))
                    Text(
                        text = uiState.message,
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Spacer(modifier = Modifier.height(Spacing.large))
                    PrimaryButton(
                        text = "Reconcile Status",
                        onClick = { onAction(DriverTripUiAction.ReconcileUnknown) }
                    )
                }
            }
            is DriverTripUiState.Error -> {
                ErrorState(
                    message = uiState.lastKnownTrip?.let { "${uiState.message}\nLast confirmed Trip: ${it.tripId} (version ${it.statusVersion})." } ?: uiState.message,
                    onRetryClick = { onAction(DriverTripUiAction.Refresh) }
                )
            }
        }
    }
}

@Composable
private fun DriverTripDetailContent(
    trip: DriverTripUiState.ActiveDriverTripInfo,
    headerChip: Pair<String, StatusStyle>,
    noticeText: String,
    pickupVerification: PickupVerificationState?,
    primaryButtonText: String,
    isPrimaryEnabled: Boolean,
    onPrimaryClick: () -> Unit,
    modifier: Modifier = Modifier,
    trackingChip: Pair<String, StatusStyle>? = null,
    canReportUnable: Boolean = false,
    onUnableClick: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(Spacing.large)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
            StatusChip(label = headerChip.first, style = headerChip.second)
            if (trackingChip != null) {
                StatusChip(label = trackingChip.first, style = trackingChip.second)
            }
        }
        Spacer(modifier = Modifier.height(Spacing.small))
        Text(text = noticeText, style = MaterialTheme.typography.bodyMedium)

        Spacer(modifier = Modifier.height(Spacing.large))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors()
        ) {
            Column(modifier = Modifier.padding(Spacing.medium)) {
                Text(
                    text = "Trip: ${trip.tripId}",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(Spacing.small))
                Text(
                    text = "Pickup: Lat ${trip.pickup.latitude}, Lon ${trip.pickup.longitude}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "Dropoff: Lat ${trip.dropoff.latitude}, Lon ${trip.dropoff.longitude}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(Spacing.small))
                Text(
                    text = "Fare: ${trip.fareAmountMinor} ${trip.fareCurrency}",
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    text = "Payment: ${if (trip.isPaymentAuthorized) "Authorized" else "Pending Authorization"}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        if (pickupVerification != null) {
            Spacer(modifier = Modifier.height(Spacing.medium))
            val verification = pickupVerification.toPresentation()
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors()
            ) {
                Column(modifier = Modifier.padding(Spacing.medium)) {
                    Text(
                        text = "Pickup Verification",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(Spacing.extraSmall))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val verStyle = when (verification.status) {
                            PickupVerificationUiStatus.VERIFIED -> StatusStyle.SUCCESS
                            PickupVerificationUiStatus.WRONG,
                            PickupVerificationUiStatus.EXPIRED,
                            PickupVerificationUiStatus.REVOKED -> StatusStyle.ERROR
                            PickupVerificationUiStatus.SUBMITTING,
                            PickupVerificationUiStatus.REFRESHING -> StatusStyle.NEUTRAL
                            PickupVerificationUiStatus.EDITING -> StatusStyle.WARNING
                        }
                        StatusChip(
                            label = verification.chipLabel,
                            style = verStyle,
                            modifier = Modifier.testTag("pickup_verification_status")
                        )
                    }
                    Spacer(modifier = Modifier.height(Spacing.small))
                    Text(
                        text = if (pickupVerification == PickupVerificationState.Unverified)
                            "Pickup verification is currently unavailable. Start Trip stays unavailable until server verification is available."
                        else verification.supportingText,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("pickup_verification_message")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(Spacing.large))
        PrimaryButton(
            text = primaryButtonText,
            onClick = onPrimaryClick,
            enabled = isPrimaryEnabled,
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .testTag("driver_trip_primary_button")
        )

        if (onUnableClick != null) {
            Spacer(modifier = Modifier.height(Spacing.small))
            OutlinedButton(
                onClick = onUnableClick,
                enabled = canReportUnable,
                colors = ButtonDefaults.outlinedButtonColors(
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .testTag("driver_trip_unable_button")
            ) {
                Text("Unable to Pick Up")
            }
        }
    }
}

@Composable
private fun UnableToPickupConfirmationDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Unable to Pick Up?") },
        text = {
            Text("Are you sure you cannot pick up this rider? This will release your assignment and search for a replacement driver for the same ride.")
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("driver_trip_confirm_unable_button")
            ) {
                Text("Confirm", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("driver_trip_dismiss_unable_button")
            ) {
                Text("Cancel")
            }
        }
    )
}
