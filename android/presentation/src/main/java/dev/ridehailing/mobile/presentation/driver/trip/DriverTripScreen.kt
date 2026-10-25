package dev.ridehailing.mobile.presentation.driver.trip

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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ConflictStateView
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Driver Trip execution screen (docs/05D §14, D-W10-01 through D-W10-10).
 *
 * Rules:
 * - Collects [DriverTripUiState] with lifecycle awareness.
 * - StartRide is disabled until READY_TO_START, payment authorized, and pickup verified (RHI-022).
 * - Live tracking is presented during IN_PROGRESS.
 * - COMPLETED displays truthful payment receipt status (Captured vs PendingReview).
 */
@Composable
fun DriverTripScreen(
    viewModel: DriverTripViewModel,
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val canStart = viewModel.canStartTrip

    DriverTripScreenContent(
        uiState = uiState,
        canStart = canStart,
        onAction = viewModel::onAction,
        onNavigateBack = onNavigateBack,
        modifier = modifier
    )
}

@Composable
fun DriverTripScreenContent(
    uiState: DriverTripUiState,
    canStart: Boolean,
    onAction: (DriverTripUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = {}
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
            is DriverTripUiState.Accepted -> {
                DriverTripDetailContent(
                    trip = uiState.trip,
                    headerChip = "Driver Accepted" to StatusStyle.NEUTRAL,
                    noticeText = "Waiting for payment authorization",
                    pickupVerification = uiState.pickupVerificationState,
                    primaryButtonText = "Start Ride (Waiting for Auth)",
                    isPrimaryEnabled = false,
                    onPrimaryClick = {},
                    onVerifyPickupMock = { challengeId ->
                        onAction(DriverTripUiAction.VerifyPickupMock(challengeId))
                    },
                    modifier = Modifier.padding(contentPadding)
                )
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
                    onVerifyPickupMock = { challengeId ->
                        onAction(DriverTripUiAction.VerifyPickupMock(challengeId))
                    },
                    modifier = Modifier.padding(contentPadding)
                )
            }
            is DriverTripUiState.InProgress -> {
                DriverTripDetailContent(
                    trip = uiState.trip,
                    headerChip = "Ride In Progress" to StatusStyle.SUCCESS,
                    noticeText = "Foreground location tracking is active.",
                    pickupVerification = PickupVerificationState.Verified("verified", ""),
                    primaryButtonText = "Complete Ride",
                    isPrimaryEnabled = true,
                    onPrimaryClick = { onAction(DriverTripUiAction.CompleteRide) },
                    onVerifyPickupMock = {},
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

                    val (payLabel, payStyle) = if (uiState.paymentState is PaymentReceiptState.Captured) {
                        "Payment: Captured" to StatusStyle.SUCCESS
                    } else {
                        "Payment: Pending / Review" to StatusStyle.WARNING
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
                            onAction(DriverTripUiAction.DriverGoOffline)
                            onNavigateBack()
                        },
                        modifier = Modifier.fillMaxWidth(0.8f)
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
                        .padding(Spacing.large),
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
                    message = uiState.message,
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
    pickupVerification: PickupVerificationState,
    primaryButtonText: String,
    isPrimaryEnabled: Boolean,
    onPrimaryClick: () -> Unit,
    onVerifyPickupMock: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(Spacing.large)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StatusChip(label = headerChip.first, style = headerChip.second)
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

        Spacer(modifier = Modifier.height(Spacing.medium))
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
                    val (verChip, verStyle) = if (pickupVerification.isVerified) {
                        "Verified" to StatusStyle.SUCCESS
                    } else {
                        "Unverified" to StatusStyle.WARNING
                    }
                    StatusChip(label = verChip, style = verStyle)
                }

                if (!pickupVerification.isVerified) {
                    Spacer(modifier = Modifier.height(Spacing.small))
                    Text(
                        text = "PIN verification authority is pending W12 live challenge integration.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(Spacing.small))
                    SecondaryButton(
                        text = "Verify Challenge (Test Seam)",
                        onClick = { onVerifyPickupMock("test-challenge-pin") }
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
    }
}

