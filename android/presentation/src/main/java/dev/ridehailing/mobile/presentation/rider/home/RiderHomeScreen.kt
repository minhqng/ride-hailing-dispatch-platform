package dev.ridehailing.mobile.presentation.rider.home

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
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Rider Home screen architectural shell (D-W03-M01, docs/02 §2.4).
 *
 * Rules:
 * - Collects [RiderHomeUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Displays active trip recovery state truthfully when refetched from server.
 * - Free of internal milestone text or temporary schedule placeholders.
 */
@Composable
fun RiderHomeScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderHomeViewModel.Factory? = null,
    viewModel: RiderHomeViewModel = if (viewModelFactory != null) {
        viewModel(factory = viewModelFactory)
    } else {
        viewModel()
    },
    onNavigateToBooking: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToHistory: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    RiderHomeScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToBooking = onNavigateToBooking,
        onNavigateToTrip = onNavigateToTrip,
        onNavigateToHistory = onNavigateToHistory,
        modifier = modifier
    )
}

@Composable
fun RiderHomeScreenContent(
    uiState: RiderHomeUiState,
    onAction: (RiderHomeUiAction) -> Unit,
    onNavigateToBooking: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is RiderHomeUiState.Loading -> {
                LoadingState(
                    message = "Loading rider home…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderHomeUiState.Error -> {
                ErrorState(
                    title = "Error Loading Rider Home",
                    message = uiState.message,
                    retryText = "Retry",
                    onRetryClick = { onAction(RiderHomeUiAction.Refresh) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderHomeUiState.Content -> {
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
                        text = "Rider Home",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .semantics { heading() }
                            .padding(bottom = Spacing.medium)
                    )

                    StatusChip(
                        label = "Rider Shell",
                        style = StatusStyle.NEUTRAL,
                        modifier = Modifier.padding(bottom = Spacing.large)
                    )

                    if (uiState.isCheckingActiveTrip) {
                        CheckingStatusIndicator(
                            statusText = uiState.statusMessage ?: "Checking active trip status with server…",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = Spacing.medium)
                        )
                    }

                    if (uiState.activeTripId != null) {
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
                                    text = "Active Trip",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Trip ID: ${uiState.activeTripId}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(top = Spacing.small)
                                )
                                if (uiState.activeTripState != null) {
                                    Text(
                                        text = "Status: ${uiState.activeTripState}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(top = Spacing.extraSmall)
                                    )
                                }
                                // Explicit entry into the single canonical RiderTrip
                                // destination; only when the Trip is server-confirmed
                                // (never while the status is still being checked).
                                if (!uiState.isCheckingActiveTrip) {
                                    PrimaryButton(
                                        text = "View active trip",
                                        onClick = { onNavigateToTrip(uiState.activeTripId) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = Spacing.medium)
                                    )
                                }
                            }
                        }
                    } else {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = Spacing.large),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(Spacing.medium),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "No Active Ride",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Ready to request your next journey.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = Spacing.small)
                                )
                                PrimaryButton(
                                    text = "Book a Ride",
                                    onClick = onNavigateToBooking,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.medium)
                                )
                            }
                        }
                    }

                    PrimaryButton(
                        text = "Refresh Status",
                        onClick = { onAction(RiderHomeUiAction.Refresh) },
                        modifier = Modifier.fillMaxWidth()
                    )

                    SecondaryButton(
                        text = "Trip activity",
                        onClick = onNavigateToHistory,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.medium)
                    )
                }
            }
        }
    }
}
