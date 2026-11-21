package dev.ridehailing.mobile.presentation.driver.offer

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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Production Driver Offer screen (D-W06-03 query slice).
 *
 * Rules:
 * - Collects [DriverOfferUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Query-only: shows current offer reference, empty, or honest error/refresh states.
 * - NEVER fabricates an offer; backend unmapped wire surfaces as Error with Retry.
 * - Zero Accept/Reject/lease authority (W07+ owns lifecycle actions).
 */
@Composable
fun DriverOfferScreen(
    viewModel: DriverOfferViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    DriverOfferScreenContent(uiState, viewModel::refresh, viewModel::retry, modifier)
}

@Composable
internal fun DriverOfferScreenContent(
    uiState: DriverOfferUiState,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (val state = uiState) {
            is DriverOfferUiState.Loading -> {
                LoadingState(message = "Loading current offer")
            }
            is DriverOfferUiState.OfferReady -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(Spacing.large)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors()
                    ) {
                        Column(modifier = Modifier.padding(Spacing.large)) {
                            Text(
                                text = "Current offer",
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = "Trip: ${state.offer.tripId}",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = Spacing.small)
                            )
                        }
                    }
                    PrimaryButton(
                        text = "Refresh",
                        onClick = onRefresh,
                        modifier = Modifier
                            .fillMaxWidth(0.6f)
                            .padding(top = Spacing.large)
                    )
                }
            }
            is DriverOfferUiState.NoCurrentOffer -> {
                EmptyState(
                    title = "No current offer",
                    message = "Dispatch has no active offer for this driver.",
                    actionText = "Refresh",
                    onActionClick = onRefresh
                )
            }
            is DriverOfferUiState.Refreshing -> {
                LoadingState(message = "Refreshing current offer")
            }
            is DriverOfferUiState.Error -> {
                ErrorState(
                    message = state.message,
                    onRetryClick = onRetry
                )
            }
            is DriverOfferUiState.Accepting,
            is DriverOfferUiState.Rejecting,
            is DriverOfferUiState.ExpiredConflict -> {
                // Query slice never emits lifecycle states; fail closed if observed.
                ErrorState(
                    message = "Offer state unavailable. Refresh to reload.",
                    onRetryClick = onRefresh
                )
            }
        }
    }
}
