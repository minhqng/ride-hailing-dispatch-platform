package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Rider Booking screen for the A-W04 CreateRide vertical (docs/05A §8.3 A-W04-M02).
 *
 * Rules:
 * - Collects [RiderBookingUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Renders canonical CreateRide semantics only: editing, submitting, checking-existing,
 *   created, validation error, network-unavailable and fail-closed failure.
 * - Never shows "create new" after an ambiguous timeout: [RiderBookingUiState.NetworkUnavailable]
 *   offers same-key retry only, never a fresh submit.
 * - Created is the W4 terminal state; no W5 RiderTrip navigation is emitted here.
 * - Coordinates are plain decimal inputs (no geocoding/routing/map validation in W4).
 *
 * A-W05 adds an explicit onward seam: the Created card offers entry into the
 * single canonical RiderTrip destination via [onNavigateToTrip]. Navigation is
 * user-initiated only, so the back stack never duplicates CreateRide and the
 * terminal Created state never re-submits.
 */
@Composable
fun RiderBookingScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderBookingViewModel.Factory? = null,
    onNavigateToTrip: (String) -> Unit = {},
    viewModel: RiderBookingViewModel =
        if (viewModelFactory != null) viewModel(factory = viewModelFactory) else viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    RiderBookingScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToTrip = onNavigateToTrip,
        modifier = modifier
    )
}

@Composable
fun RiderBookingScreenContent(
    uiState: RiderBookingUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    onNavigateToTrip: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is RiderBookingUiState.Editing -> {
                BookingForm(
                    input = uiState.input,
                    canSubmit = uiState.canSubmit,
                    onAction = onAction,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderBookingUiState.Submitting -> {
                LoadingState(
                    message = uiState.statusMessage,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderBookingUiState.CheckingExistingTrip -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(Spacing.large),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    CheckingStatusIndicator(statusText = uiState.statusMessage)
                    Text(
                        text = "The request may already exist on the server. No duplicate will be created.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Spacing.medium)
                    )
                }
            }
            is RiderBookingUiState.Created -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(Spacing.large)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Top
                ) {
                    BookingHeader()
                    StatusChip(
                        label = "Ride Created",
                        style = StatusStyle.SUCCESS,
                        modifier = Modifier.padding(bottom = Spacing.large)
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(modifier = Modifier.padding(Spacing.medium)) {
                            Text(
                                text = "Trip ID: ${uiState.tripId}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Status: ${uiState.tripState}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = Spacing.extraSmall)
                            )
                            Text(
                                text = "Fare: ${uiState.fareAmountMinor} ${uiState.fareCurrency}",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = Spacing.extraSmall)
                            )
                        }
                    }
                    PrimaryButton(
                        text = "View active trip",
                        onClick = { onNavigateToTrip(uiState.tripId) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.medium)
                    )
                }
            }
            is RiderBookingUiState.ValidationError -> {
                ErrorState(
                    title = "Check ride details",
                    message = uiState.message,
                    retryText = "Edit details",
                    onRetryClick = { onAction(RiderBookingUiAction.DismissError) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderBookingUiState.NetworkUnavailable -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    OfflineBanner(message = uiState.message)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.large),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Your retry resumes the same request.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = Spacing.medium)
                        )
                        PrimaryButton(
                            text = "Retry request",
                            onClick = { onAction(RiderBookingUiAction.RetryPending) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            is RiderBookingUiState.Failed -> {
                ErrorState(
                    title = "Ride request failed",
                    message = uiState.message,
                    retryText = "Edit details",
                    onRetryClick = { onAction(RiderBookingUiAction.DismissError) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
        }
    }
}

@Composable
private fun BookingForm(
    input: RiderBookingInput,
    canSubmit: Boolean,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .padding(Spacing.large)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        BookingHeader()

        StatusChip(
            label = "Rider Booking",
            style = StatusStyle.NEUTRAL,
            modifier = Modifier.padding(bottom = Spacing.large)
        )

        OutlinedTextField(
            value = input.pickupLatitude,
            onValueChange = { onAction(RiderBookingUiAction.PickupLatitudeChanged(it)) },
            label = { Text("Pickup Latitude") },
            placeholder = { Text("10.772") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.medium)
        )
        OutlinedTextField(
            value = input.pickupLongitude,
            onValueChange = { onAction(RiderBookingUiAction.PickupLongitudeChanged(it)) },
            label = { Text("Pickup Longitude") },
            placeholder = { Text("106.698") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.medium)
        )
        OutlinedTextField(
            value = input.dropoffLatitude,
            onValueChange = { onAction(RiderBookingUiAction.DropoffLatitudeChanged(it)) },
            label = { Text("Dropoff Latitude") },
            placeholder = { Text("10.818") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.medium)
        )
        OutlinedTextField(
            value = input.dropoffLongitude,
            onValueChange = { onAction(RiderBookingUiAction.DropoffLongitudeChanged(it)) },
            label = { Text("Dropoff Longitude") },
            placeholder = { Text("106.652") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.medium)
        )

        PrimaryButton(
            text = "Request Ride",
            onClick = { onAction(RiderBookingUiAction.SubmitRide) },
            enabled = canSubmit,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.small)
        )
    }
}

@Composable
private fun BookingHeader() {
    Text(
        text = "Rider Booking",
        style = MaterialTheme.typography.headlineMedium,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier
            .semantics { heading() }
            .padding(bottom = Spacing.medium)
    )
}
