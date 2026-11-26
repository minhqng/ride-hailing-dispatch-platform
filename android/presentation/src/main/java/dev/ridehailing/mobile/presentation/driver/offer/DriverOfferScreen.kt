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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

/**
 * Production Driver Offer screen (D-W06-03 query slice; explicit W07 actions).
 *
 * Rules:
 * - Collects [DriverOfferUiState], [DriverAcceptUiState], and
 *   [DriverOfferActionUiState] lifecycle-aware.
 * - NEVER fabricates an offer or an action outcome; failures surface honestly.
 * - Reject/Expire call the server through the ViewModel. The countdown only
 *   requests Expire after the displayed server deadline; it never expires an
 *   offer locally, and [DriverOfferActionUiState.NotExpired] remains possible.
 */
@Composable
fun DriverOfferScreen(
    viewModel: DriverOfferViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val acceptState by viewModel.acceptState.collectAsStateWithLifecycle()
    val actionState by viewModel.actionState.collectAsStateWithLifecycle()

    DriverOfferScreenContent(uiState, viewModel::refresh, viewModel::retry, modifier,
        acceptState, viewModel::accept, viewModel::reconcileAccept, viewModel::retryPendingAccept,
        actionState, viewModel::reject, viewModel::expire)

    // The displayed deadline is server metadata. Passing it only *requests*
    // expiry; the authority decides whether the offer actually expires.
    val deadline = (actionState as? DriverOfferActionUiState.Available)?.offer?.expiresAt
    LaunchedEffect(deadline) {
        if (deadline == null) return@LaunchedEffect
        val remaining = Duration.between(Instant.now(), deadline).toMillis()
        if (remaining > 0) delay(remaining)
        viewModel.expire()
    }
}

@Composable
internal fun DriverOfferScreenContent(
    uiState: DriverOfferUiState,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    acceptState: DriverAcceptUiState = DriverAcceptUiState.Unavailable,
    onAccept: () -> Unit = {},
    onReconcile: () -> Unit = {},
    onRetryPending: () -> Unit = {},
    actionState: DriverOfferActionUiState = DriverOfferActionUiState.Unavailable,
    onReject: () -> Unit = {},
    onExpire: () -> Unit = {},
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
                    DriverAcceptStatus(acceptState, onAccept, onReconcile, onRetryPending)
                    DriverOfferActionStatus(actionState, onReject, onExpire)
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

@Composable
private fun DriverAcceptStatus(state: DriverAcceptUiState, onAccept: () -> Unit, onReconcile: () -> Unit,
    onRetryPending: () -> Unit) {
    when (state) {
        DriverAcceptUiState.Unavailable -> Text("Accept is unavailable until the current offer and session are confirmed.")
        is DriverAcceptUiState.Ready -> PrimaryButton(text = "Accept offer", onClick = onAccept)
        DriverAcceptUiState.Submitting -> Text("Sending Accept…")
        DriverAcceptUiState.Checking -> Text("Checking canonical assignment…")
        is DriverAcceptUiState.Outcome -> {
            Text(when (state.result) {
                is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Acknowledged -> "Accept acknowledged. Waiting for the trip to confirm the assignment."
                is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Confirmed -> "Assignment confirmed. Return to Driver Home to view the current trip."
                is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Unknown -> "Accept outcome is uncertain. Check status before taking another action."
                dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.SessionChanged -> "Session changed. Sign in again and refresh the current offer."
                dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Conflict -> "The offer or assignment changed. Refresh to check the current state."
                dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Rejected -> "Accept was rejected. Refresh to check access and the current offer."
                else -> "No confirmed Accept is available. Refresh the current offer."
            })
            if (state.result is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Unknown ||
                state.result is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Acknowledged) {
                PrimaryButton(text = "Check Accept status", onClick = onReconcile)
            }
            if (state.result is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Unknown &&
                state.retryAvailable) {
                PrimaryButton(text = "Retry the same Accept", onClick = onRetryPending)
            }
        }
    }
}

/**
 * Explicit server-owned Reject/Expire controls. Buttons stay disabled unless
 * the authority confirmed a current offer; every message is an explicit
 * server reply, never a locally inferred expiry.
 */
@Composable
private fun DriverOfferActionStatus(
    state: DriverOfferActionUiState,
    onReject: () -> Unit,
    onExpire: () -> Unit
) {
    val enabled = state is DriverOfferActionUiState.Available
    Text(
        text = when (state) {
            is DriverOfferActionUiState.Available ->
                "Offer expires at ${state.offer.expiresAt} (server time)."
            DriverOfferActionUiState.Unavailable ->
                "Reject and expiry are unavailable until the server confirms the current offer."
            DriverOfferActionUiState.Rejecting -> "Sending reject…"
            DriverOfferActionUiState.Expiring -> "Requesting expiry…"
            DriverOfferActionUiState.Rejected -> "Offer rejected. Refresh to confirm no current offer."
            DriverOfferActionUiState.Expired -> "The server expired this offer."
            DriverOfferActionUiState.AlreadyResolved -> "This offer was already resolved."
            DriverOfferActionUiState.Stale -> "The offer is stale or no longer current. Refresh to check."
            DriverOfferActionUiState.NotExpired -> "The server still holds this offer before its deadline."
            DriverOfferActionUiState.SessionChanged -> "Session changed. Sign in again and refresh."
            DriverOfferActionUiState.ServerUnavailable ->
                "The server could not confirm Reject or expiry. Refresh and retry."
        },
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(top = Spacing.large)
    )
    SecondaryButton(
        text = "Reject offer",
        onClick = onReject,
        enabled = enabled,
        modifier = Modifier.padding(top = Spacing.small)
    )
    SecondaryButton(
        text = "Expire now",
        onClick = onExpire,
        enabled = enabled,
        modifier = Modifier.padding(top = Spacing.small)
    )
}
