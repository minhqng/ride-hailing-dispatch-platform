package dev.ridehailing.mobile.presentation.rider.activetrip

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
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Rider active-trip screen, first pass for the W05 lifecycle
 * (A-W05-M02, docs/05A §9.2 A-W05-M02).
 *
 * Rules:
 * - Collects [RiderActiveTripUiState] lifecycle-aware; recomposition never
 *   triggers network requests (refresh is an explicit user event).
 * - Pure state rendering: every visual distinction comes from server-derived
 *   status, never from local inference.
 * - Only information genuinely present in the TripSnapshot is shown. Driver
 *   name/photo/location/ETA/plate are never fabricated: the driver reference
 *   line appears only when [ActiveTripInfo.assignedDriverId] is present.
 * - READY_TO_START shows the canonical ready state without inventing a PIN or
 *   local authorization; IN_PROGRESS shows no map/tracking (W06+ scope).
 * - Statuses are conveyed with text/chips, not color alone (docs/00 §6.5).
 */
@Composable
fun RiderActiveTripScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderActiveTripViewModel.Factory? = null,
    viewModel: RiderActiveTripViewModel =
        if (viewModelFactory != null) viewModel(factory = viewModelFactory) else viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(3000)
                viewModel.onAction(RiderActiveTripUiAction.Poll)
            }
        }
    }

    RiderActiveTripScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier
    )
}

@Composable
fun RiderActiveTripScreenContent(
    uiState: RiderActiveTripUiState,
    onAction: (RiderActiveTripUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is RiderActiveTripUiState.CancelConflict -> {
                ActiveTripColumn(title = "Ride already advanced", modifier = Modifier.padding(contentPadding)) {
                    Text("Cancellation was not applied. Review the current ride status.")
                    CanonicalCard(uiState.lastKnown)
                    RefreshButton(onAction = onAction)
                }
            }
            is RiderActiveTripUiState.CancelConfirm -> {
                ActiveTripColumn(title = "Cancel this ride?", modifier = Modifier.padding(contentPadding)) {
                    CanonicalCard(uiState.lastKnown)
                    PrimaryButton(text = "Confirm cancellation", onClick = { onAction(RiderActiveTripUiAction.ConfirmCancel) })
                    PrimaryButton(text = "Keep ride", onClick = { onAction(RiderActiveTripUiAction.DismissCancel) })
                }
            }
            is RiderActiveTripUiState.Cancelling -> {
                ActiveTripColumn(title = "Cancelling ride", modifier = Modifier.padding(contentPadding)) {
                    CanonicalCard(uiState.lastKnown)
                    CheckingStatusIndicator(statusText = "Checking cancellation…")
                }
            }
            is RiderActiveTripUiState.Loading -> {
                LoadingState(
                    message = "Loading current ride…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderActiveTripUiState.Refreshing -> {
                ActiveTripColumn(
                    title = "Current Ride",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    CheckingStatusIndicator(
                        statusText = "Refreshing current ride status…",
                        modifier = Modifier.fillMaxWidth()
                    )
                    CanonicalCard(canonical = uiState.lastKnown)
                    RefreshButton(onAction = onAction)
                }
            }
            is RiderActiveTripUiState.NetworkUnavailable -> {
                ActiveTripColumn(
                    title = "Current Ride",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    OfflineBanner(message = uiState.message)
                    val lastKnown = uiState.lastKnown
                    if (lastKnown != null) {
                        CanonicalCard(canonical = lastKnown)
                    } else {
                        Text(
                            text = "The current ride status is not confirmed yet. " +
                                "No new ride will be created by retrying.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = Spacing.medium)
                        )
                    }
                    RefreshButton(onAction = onAction, text = "Retry status check")
                }
            }
            is RiderActiveTripUiState.UnknownOutcome -> {
                ActiveTripColumn(
                    title = "Current Ride",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    CheckingStatusIndicator(
                        statusText = uiState.message,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val lastKnown = uiState.lastKnown
                    if (lastKnown != null) {
                        CanonicalCard(canonical = lastKnown)
                    }
                    RefreshButton(onAction = onAction, text = "Check again")
                }
            }
            is RiderActiveTripUiState.TripNotFound -> {
                EmptyState(
                    title = "No active ride",
                    message = uiState.message,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderActiveTripUiState.Unauthorized -> {
                ErrorState(
                    title = "Session expired",
                    message = uiState.message,
                    retryText = null,
                    onRetryClick = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderActiveTripUiState.Inconsistent -> {
                ActiveTripColumn(
                    title = "Current Ride",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    ErrorState(
                        title = "Ride status needs review",
                        message = uiState.message,
                        retryText = "Refresh status",
                        onRetryClick = { onAction(RiderActiveTripUiAction.Refresh) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    val lastKnown = uiState.lastKnown
                    if (lastKnown != null) {
                        CanonicalCard(canonical = lastKnown)
                    }
                }
            }
            is RiderActiveTripUiState.Canonical -> {
                ActiveTripColumn(
                    title = "Current Ride",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    if (isRefreshingFlag(uiState)) {
                        CheckingStatusIndicator(
                            statusText = "Refreshing current ride status…",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    CanonicalCard(canonical = uiState)
                    val pickupPin = uiState.pickupPinOrNull()
                    if (pickupPin != null) {
                        PickupPinCard(state = pickupPin)
                    }
                    if (uiState is RiderActiveTripUiState.Matching || uiState is RiderActiveTripUiState.Assigned ||
                        uiState is RiderActiveTripUiState.Accepted || uiState is RiderActiveTripUiState.ReadyToStart) {
                        PrimaryButton(text = "Cancel ride", onClick = { onAction(RiderActiveTripUiAction.RequestCancel) })
                    }
                    RefreshButton(onAction = onAction)
                }
            }
        }
    }
}

private fun isRefreshingFlag(canonical: RiderActiveTripUiState.Canonical): Boolean =
    when (canonical) {
        is RiderActiveTripUiState.Matching -> canonical.isRefreshing
        is RiderActiveTripUiState.Assigned -> canonical.isRefreshing
        is RiderActiveTripUiState.Accepted -> canonical.isRefreshing
        is RiderActiveTripUiState.ReadyToStart -> canonical.isRefreshing
        is RiderActiveTripUiState.InProgress -> canonical.isRefreshing
        is RiderActiveTripUiState.Recovering -> canonical.isRefreshing
        else -> false
    }

@Composable
private fun PickupPinCard(
    state: PickupPinUiState,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = Spacing.medium),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(Spacing.medium)) {
            Text(
                text = "Pickup PIN",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .semantics { heading() }
                    .padding(bottom = Spacing.small)
            )
            when (state) {
                is PickupPinUiState.Loading -> CheckingStatusIndicator(
                    statusText = "Loading pickup PIN…",
                    modifier = Modifier.fillMaxWidth()
                )
                is PickupPinUiState.Unavailable -> {
                    Text(
                        text = "Pickup PIN unavailable",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = "Refresh status to try again. Your ride is still current.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                is PickupPinUiState.Pin -> {
                    Text(
                        text = formatPickupPin(state.pin),
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.semantics {
                            contentDescription = pickupPinContentDescription(state.pin)
                        }
                    )
                    Text(
                        text = "Expires at: ${state.expiresAt}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(top = Spacing.extraSmall)
                    )
                    Text(
                        text = "Share this PIN with your driver when you meet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(top = Spacing.extraSmall)
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveTripColumn(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .padding(Spacing.large)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier
                .semantics { heading() }
                .padding(bottom = Spacing.medium)
        )
        content()
    }
}

@Composable
private fun RefreshButton(
    onAction: (RiderActiveTripUiAction) -> Unit,
    text: String = "Refresh status"
) {
    PrimaryButton(
        text = text,
        onClick = { onAction(RiderActiveTripUiAction.Refresh) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.medium)
    )
}

@Composable
private fun CanonicalCard(canonical: RiderActiveTripUiState.Canonical) {
    val trip = canonical.trip
    val (chipLabel, chipStyle, headline) = when (canonical) {
        is RiderActiveTripUiState.Matching ->
            Triple("Matching", StatusStyle.NEUTRAL, RiderActiveTripMapper.searchLabel(canonical.trip))
        is RiderActiveTripUiState.Assigned ->
            Triple("Driver reserved", StatusStyle.WARNING, "A driver has been reserved")
        is RiderActiveTripUiState.Accepted ->
            Triple("Driver accepted", StatusStyle.SUCCESS, "Your driver accepted the ride")
        is RiderActiveTripUiState.ReadyToStart ->
            Triple("Ready to start", StatusStyle.SUCCESS, "Your ride is ready to start")
        is RiderActiveTripUiState.InProgress ->
            Triple("In progress", StatusStyle.SUCCESS, "Your ride is in progress")
        is RiderActiveTripUiState.Recovering ->
            Triple("Đang tìm tài xế", StatusStyle.WARNING, "Đang tìm tài xế thay thế")
        is RiderActiveTripUiState.Completed ->
            Triple("Completed", StatusStyle.SUCCESS, "Your ride is completed")
        is RiderActiveTripUiState.Cancelled ->
            Triple("Cancelled", StatusStyle.ERROR, "Your ride was cancelled")
        is RiderActiveTripUiState.MatchFailed ->
            Triple("No driver found", StatusStyle.ERROR, "No suitable driver was found")
    }

    StatusChip(
        label = chipLabel,
        style = chipStyle,
        modifier = Modifier.padding(bottom = Spacing.medium)
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(Spacing.medium)) {
            Text(
                text = headline,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Trip ID: ${trip.tripId}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = Spacing.small)
            )
            // Driver identity is shown only when the canonical snapshot
            // actually carries a current assignment (never fabricated).
            if (trip.assignedDriverId != null) {
                Text(
                    text = if (canonical is RiderActiveTripUiState.Recovering)
                        "Tài xế trước: ${trip.assignedDriverId}"
                    else "Driver reference: ${trip.assignedDriverId}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = Spacing.extraSmall)
                )
            }
            Text(
                text = if (trip.isPaymentAuthorized) "Payment: authorized"
                else "Payment: pending",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
            Text(
                text = "Fare: ${trip.fareAmountMinor} ${trip.fareCurrency}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
            if (canonical is RiderActiveTripUiState.Recovering) {
                Text(
                    text = "Cùng chuyến đi, cùng giá cước — không cần đặt lại.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.extraSmall)
                )
            }
            Text(
                text = "Status v${trip.statusVersion} · Round ${trip.matchingRound}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
        }
    }
}
