package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Rider Booking screen for destination input and fare preview contract (docs/04 §W4).
 */
@Composable
fun RiderBookingScreen(
    modifier: Modifier = Modifier,
    viewModel: RiderBookingViewModel = viewModel(),
    onBookRideClick: ((GeoPoint, GeoPoint) -> Unit)? = null
) {
    if (onBookRideClick != null) {
        viewModel.onBookRide = onBookRideClick
    }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    RiderBookingScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier
    )
}

@Composable
fun RiderBookingScreenContent(
    uiState: RiderBookingUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(Spacing.large)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top
        ) {
            Text(
                text = "Book a Ride",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier
                    .semantics { heading() }
                    .padding(bottom = Spacing.medium)
            )

            StatusChip(
                label = "Trip Request Form",
                style = StatusStyle.NEUTRAL,
                modifier = Modifier.padding(bottom = Spacing.large)
            )

            // Pickup Location Section
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.medium),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(Spacing.medium)) {
                    Text(
                        text = "Pickup Location",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.small),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small)
                    ) {
                        OutlinedTextField(
                            value = uiState.pickupLatText,
                            onValueChange = { onAction(RiderBookingUiAction.UpdatePickupLat(it)) },
                            label = { Text("Latitude") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = uiState.pickupLonText,
                            onValueChange = { onAction(RiderBookingUiAction.UpdatePickupLon(it)) },
                            label = { Text("Longitude") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Dropoff Location Section
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.medium),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(Spacing.medium)) {
                    Text(
                        text = "Dropoff Location",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.small),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small)
                    ) {
                        OutlinedTextField(
                            value = uiState.dropoffLatText,
                            onValueChange = { onAction(RiderBookingUiAction.UpdateDropoffLat(it)) },
                            label = { Text("Latitude") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = uiState.dropoffLonText,
                            onValueChange = { onAction(RiderBookingUiAction.UpdateDropoffLon(it)) },
                            label = { Text("Longitude") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Validation Error if any
            if (uiState.validationError != null) {
                Text(
                    text = uiState.validationError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = Spacing.medium)
                )
            }

            // Fare Preview Section
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.large),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(Spacing.medium)) {
                    Text(
                        text = "Fare Estimate",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    when (val fare = uiState.farePreviewState) {
                        is FarePreviewState.NotRequested -> {
                            Text(
                                text = "Fare preview is available upon request.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.extraSmall)
                            )
                        }
                        is FarePreviewState.Loading -> {
                            Text(
                                text = "Estimating trip fare…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.extraSmall)
                            )
                        }
                        is FarePreviewState.Available -> {
                            Text(
                                text = "${fare.amountMinor / 100} ${fare.currency}",
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = Spacing.small)
                            )
                            Text(
                                text = fare.estimateNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.extraSmall)
                            )
                        }
                        is FarePreviewState.Unavailable -> {
                            Text(
                                text = fare.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.extraSmall)
                            )
                        }
                    }

                    PrimaryButton(
                        text = "Calculate Fare Preview",
                        onClick = { onAction(RiderBookingUiAction.RequestFarePreview) },
                        enabled = uiState.validationError == null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.medium)
                    )
                }
            }

            // Submit Booking Button (Member A handoff)
            PrimaryButton(
                text = "Request Ride",
                onClick = { onAction(RiderBookingUiAction.SubmitBooking) },
                enabled = uiState.validationError == null && !uiState.isBookingInProgress,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
