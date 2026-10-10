package dev.ridehailing.mobile.presentation.driver.home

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
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Driver Home screen platform layer (D-W04-08, docs/02 §2.4).
 *
 * Rules:
 * - Collects [DriverHomeUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Displays 4 separate dimensions: backend status, permission state, location service state, tracking state.
 * - Free of internal milestone text or temporary schedule placeholders.
 * - Prevents starting tracking when backend dispatch service is unavailable.
 */
@Composable
fun DriverHomeScreen(
    modifier: Modifier = Modifier,
    viewModel: DriverHomeViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    DriverHomeScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier
    )
}

@Composable
fun DriverHomeScreenContent(
    uiState: DriverHomeUiState,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is DriverHomeUiState.Loading -> {
                LoadingState(
                    message = "Loading driver dashboard…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is DriverHomeUiState.Error -> {
                ErrorState(
                    title = "Error Loading Driver Dashboard",
                    message = uiState.message,
                    retryText = "Retry",
                    onRetryClick = { onAction(DriverHomeUiAction.Refresh) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is DriverHomeUiState.Content -> {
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
                        text = "Driver Dashboard",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier
                            .semantics { heading() }
                            .padding(bottom = Spacing.medium)
                    )

                    StatusChip(
                        label = if (uiState.isBackendAvailable) "Online Dispatch" else "Dispatch Offline",
                        style = if (uiState.isBackendAvailable) StatusStyle.SUCCESS else StatusStyle.WARNING,
                        modifier = Modifier.padding(bottom = Spacing.large)
                    )

                    // Dimension 1: Backend Driver Status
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
                                text = "Dispatch Service",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = uiState.backendStatusText,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (uiState.isBackendAvailable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = Spacing.small)
                            )
                            if (uiState.backendNotice != null) {
                                Text(
                                    text = uiState.backendNotice,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = Spacing.small)
                                )
                            }
                        }
                    }

                    // Dimension 2: Permission State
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
                                text = "Location Permission",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val (permLabel, permDesc) = when (val p = uiState.permissionState) {
                                is PermissionState.NotDetermined -> "Not Requested" to "Location access is required to receive ride orders."
                                is PermissionState.Denied -> "Permission Denied" to "Location access was denied. Please grant permission to continue."
                                is PermissionState.PermanentlyDenied -> "Permanently Denied" to "Location permission is disabled in system settings."
                                is PermissionState.Granted -> when (p.precision) {
                                    LocationPrecision.PRECISE -> "Precise Location Granted" to "High accuracy GPS is active."
                                    LocationPrecision.APPROXIMATE -> "Approximate Location Only" to "Coarse location active; precise location recommended."
                                }
                            }
                            Text(
                                text = permLabel,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (uiState.permissionState is PermissionState.Granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = Spacing.small)
                            )
                            Text(
                                text = permDesc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.extraSmall)
                            )

                            when (uiState.permissionState) {
                                is PermissionState.NotDetermined,
                                is PermissionState.Denied -> {
                                    PrimaryButton(
                                        text = "Grant Location Access",
                                        onClick = { onAction(DriverHomeUiAction.RequestPermission) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = Spacing.medium)
                                    )
                                }
                                is PermissionState.PermanentlyDenied -> {
                                    PrimaryButton(
                                        text = "Open App Settings",
                                        onClick = { onAction(DriverHomeUiAction.OpenSettings) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = Spacing.medium)
                                    )
                                }
                                is PermissionState.Granted -> Unit
                            }
                        }
                    }

                    // Dimension 3: Device Location Service State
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
                                text = "Device Location Setting",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val isEnabled = uiState.locationServiceState is LocationServiceState.Enabled
                            Text(
                                text = if (isEnabled) "System Location Enabled" else "System Location Disabled",
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = Spacing.small)
                            )
                            if (!isEnabled) {
                                Text(
                                    text = "Device location switch is currently turned off.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = Spacing.extraSmall)
                                )
                                PrimaryButton(
                                    text = "Enable Location in Settings",
                                    onClick = { onAction(DriverHomeUiAction.EnableLocationServices) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.medium)
                                )
                            }
                        }
                    }

                    // Dimension 4: Tracking Lifecycle State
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
                                text = "Active Location Tracking",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val trackText = when (val t = uiState.trackingState) {
                                is TrackingState.Stopped -> "Tracking Inactive"
                                is TrackingState.Starting -> "Starting Tracking…"
                                is TrackingState.Running -> "Tracking Active (Session: ${t.sessionId.take(8)})"
                                is TrackingState.Stopping -> "Stopping Tracking…"
                                is TrackingState.RecoveryRequired -> "Tracking Interrupted: ${t.reason}"
                                is TrackingState.Error -> "Tracking Error: ${t.message}"
                            }
                            Text(
                                text = trackText,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (uiState.trackingState is TrackingState.Running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.small)
                            )

                            if (uiState.trackingState is TrackingState.Running) {
                                PrimaryButton(
                                    text = "Stop Tracking",
                                    onClick = { onAction(DriverHomeUiAction.StopTracking) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.medium)
                                )
                            } else {
                                PrimaryButton(
                                    text = "Start Tracking",
                                    onClick = { onAction(DriverHomeUiAction.StartTracking) },
                                    enabled = uiState.canStartTracking,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.medium)
                                )
                                if (!uiState.canStartTracking) {
                                    Text(
                                        text = "Tracking requires connected dispatch service and granted location settings.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = Spacing.small)
                                    )
                                }
                            }
                        }
                    }

                    PrimaryButton(
                        text = "Refresh Status",
                        onClick = { onAction(DriverHomeUiAction.Refresh) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
