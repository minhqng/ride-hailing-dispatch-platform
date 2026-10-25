package dev.ridehailing.mobile.presentation.rider.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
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
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Read-only Rider trip-activity/history shell (D-W09-06) with honest
 * receipt/payment states (D-W09-07). Routes carry the stable tripId only.
 */
@Composable
fun RiderTripHistoryScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderTripHistoryViewModel.Factory? = null,
    viewModel: RiderTripHistoryViewModel = if (viewModelFactory != null) {
        viewModel(factory = viewModelFactory)
    } else {
        viewModel()
    }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    RiderTripHistoryScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier
    )
}

@Composable
fun RiderTripHistoryScreenContent(
    uiState: RiderTripHistoryUiState,
    onAction: (RiderTripHistoryUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is RiderTripHistoryUiState.Loading -> {
                LoadingState(
                    message = "Loading trip activity…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderTripHistoryUiState.Error -> {
                ErrorState(
                    title = "Trip Activity Unavailable",
                    message = uiState.message,
                    retryText = "Retry",
                    onRetryClick = { onAction(RiderTripHistoryUiAction.Refresh) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderTripHistoryUiState.Empty -> {
                EmptyState(
                    title = "No Rides Yet",
                    message = uiState.message
                        ?: "Rides confirmed by the server will appear here.",
                    actionText = "Refresh",
                    onActionClick = { onAction(RiderTripHistoryUiAction.Refresh) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderTripHistoryUiState.Content -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(Spacing.large),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Trip activity",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .semantics { heading() }
                            .padding(bottom = Spacing.medium)
                    )
                    if (uiState.notice != null) {
                        Text(
                            text = uiState.notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = Spacing.medium)
                        )
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        items(uiState.trips, key = { it.tripId }) { trip ->
                            TripHistoryCard(trip = trip)
                        }
                        item {
                            PrimaryButton(
                                text = "Refresh Activity",
                                onClick = { onAction(RiderTripHistoryUiAction.Refresh) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = Spacing.small)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TripHistoryCard(trip: TripHistoryItem) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(Spacing.medium)) {
            StatusChip(
                label = trip.state,
                style = StatusStyle.NEUTRAL,
                modifier = Modifier.padding(bottom = Spacing.small)
            )
            Text(
                text = "Trip ID: ${trip.tripId}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Fare: ${trip.fareAmountMinor} ${trip.fareCurrency}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
            Text(
                text = "Requested: ${trip.createdAt}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
            Text(
                text = "Last update: ${trip.lastUpdatedAt}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
            // The canonical Trip-side authorization flag is reported as a
            // neutral server fact. It is not a capture result and does not
            // replace the unavailable payment/receipt contract.
            if (trip.isPaymentAuthorized) {
                Text(
                    text = "Payment authorization: recorded by the Trip service.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.small)
                )
            }
            Text(
                text = when (trip.receiptState) {
                    ReceiptPresentation.Pending ->
                        "Payment is pending until the ride completes."
                    ReceiptPresentation.ReceiptUnavailable ->
                        "Receipt will appear here once the payment service is connected."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
        }
    }
}
