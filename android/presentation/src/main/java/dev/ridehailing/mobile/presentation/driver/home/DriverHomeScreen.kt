package dev.ridehailing.mobile.presentation.driver.home

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.location.LocationUploadState
import kotlinx.coroutines.launch
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Driver Home screen platform layer (D-W04-08, docs/02 §2.4).
 *
 * Rules:
 * - Collects [DriverHomeUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Requests bounded Driver-state reconciliation on genuine RESUME via [LifecycleResumeEffect]
 *   (D-W07-05 Home scope): read-only refetch through the shared single-flight query owner.
 *   Recomposition alone never issues a refresh; the ViewModel ignores duplicates while a
 *   current query is active or an authority mutation is in flight.
 * - Displays 4 separate dimensions: backend status, permission state, location service state, tracking state.
 * - Free of internal milestone text or temporary schedule placeholders.
 * - Prevents starting tracking when backend dispatch service is unavailable.
 */
@Composable
fun DriverHomeScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    locationServicesChecker: LocationServicesChecker? = null,
    onSessionEnded: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToOffer: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val onAction = viewModel::onAction
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()
    LaunchedEffect(sessionEnded) {
        if (sessionEnded) onSessionEnded()
    }

    fun currentRationale(): Boolean {
        val activity = context as? Activity ?: return false
        return activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
            activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    // P1: real OS permission request. Launched from the user's Grant tap only
    // (see onGrantLocationAccess below) — never on recomposition, never on
    // screen visibility. The OS result updates the ViewModel; denial stays
    // denied under existing UI policy (no infinite request loop here).
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = results[Manifest.permission.ACCESS_COARSE_LOCATION] == true,
                fineGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true,
                shouldShowRationale = currentRationale()
            )
        )
    }

    // §6: POST_NOTIFICATIONS (API 33+) is offered once tracking actually
    // starts so the FGS notification is visible. The result is recorded only;
    // denial never blocks GoOnline or FGS eligibility.
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* recorded only; never a gate */ }

    // P1: re-observe the real OS state on every resume — first composition,
    // Activity recreation, and return from system settings. State always
    // reflects the last OS inspection, never invented in-memory success.
    // checkPermission semantics (via SyncPermissionState) preserve
    // NotDetermined when the user was never prompted.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val fineGranted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                val coarseGranted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                onAction(
                    DriverHomeUiAction.SyncPermissionState(
                        coarseGranted = coarseGranted,
                        fineGranted = fineGranted,
                        shouldShowRationale = currentRationale()
                    )
                )
                scope.launch {
                    val enabled = locationServicesChecker?.isLocationEnabled() ?: false
                    onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = enabled))
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val trackingRunning = (uiState as? DriverHomeUiState.Content)?.trackingState is TrackingState.Running
    LaunchedEffect(trackingRunning) {
        if (trackingRunning && !askedNotifications &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.onForegroundResumed()
        onPauseOrDispose { }
    }

    DriverHomeScreenContent(
        uiState = uiState,
        onAction = onAction,
        modifier = modifier,
        onGrantLocationAccess = {
            onAction(DriverHomeUiAction.RequestPermission)
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        },
        onOpenAppSettings = {
            onAction(DriverHomeUiAction.OpenSettings)
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        },
        onOpenLocationSettings = {
            onAction(DriverHomeUiAction.EnableLocationServices)
            context.startActivity(
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        },
        onNavigateToTrip = onNavigateToTrip,
        onNavigateToOffer = onNavigateToOffer
    )
}

@Composable
fun DriverHomeScreenContent(
    uiState: DriverHomeUiState,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onGrantLocationAccess: () -> Unit = { onAction(DriverHomeUiAction.RequestPermission) },
    onOpenAppSettings: () -> Unit = { onAction(DriverHomeUiAction.OpenSettings) },
    onOpenLocationSettings: () -> Unit = { onAction(DriverHomeUiAction.EnableLocationServices) },
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToOffer: () -> Unit = {}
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

                    val (chipLabel, chipStyle) = when {
                        uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
                            "Checking Status" to StatusStyle.WARNING
                        uiState.isSessionActionRequired ->
                            "Sign-in Required" to StatusStyle.ERROR
                        uiState.isAccountPermissionRequired ->
                            "Account Access Required" to StatusStyle.ERROR
                        uiState.isDriverStateStale -> "Status Stale" to StatusStyle.WARNING
                        uiState.driverState?.status == DriverStatus.AVAILABLE -> "Driver Online" to StatusStyle.SUCCESS
                        uiState.driverState?.status == DriverStatus.OFFLINE -> "Driver Offline" to StatusStyle.WARNING
                        uiState.driverState?.status == DriverStatus.RESERVED -> "Driver Reserved" to StatusStyle.NEUTRAL
                        uiState.driverState?.status == DriverStatus.ON_TRIP -> "Driver On Trip" to StatusStyle.SUCCESS
                        uiState.isBackendAvailable -> "Dispatch Connected" to StatusStyle.NEUTRAL
                        !uiState.hasStatusCheckCompleted -> "Status Not Checked" to StatusStyle.NEUTRAL
                        else -> "Dispatch Unavailable" to StatusStyle.WARNING
                    }

                    StatusChip(
                        label = chipLabel,
                        style = chipStyle,
                        modifier = Modifier.padding(bottom = Spacing.large)
                    )

                    val activeTripId = uiState.driverState?.currentTripId
                    if (activeTripId != null) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = Spacing.medium),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            )
                        ) {
                            Column(modifier = Modifier.padding(Spacing.medium)) {
                                Text(
                                    text = "Active Trip",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = "Trip: $activeTripId",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(vertical = Spacing.extraSmall)
                                )
                                PrimaryButton(
                                    text = "View Trip Details",
                                    onClick = { onNavigateToTrip(activeTripId) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    if (uiState.errorMessage != null) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = Spacing.medium),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            )
                        ) {
                            Column(modifier = Modifier.padding(Spacing.medium)) {
                                Text(
                                    text = "Notice",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = uiState.errorMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(top = Spacing.extraSmall)
                                )
                            }
                        }
                    }

                    // Dimension 1: Backend Driver Status & Authoritative State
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
                                text = "Dispatch & Driver State",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val driverStatusText = when {
                                uiState.isReconciling -> "Checking with dispatch…"
                                uiState.isMutationOutcomeUnconfirmed -> uiState.driverState?.status?.let {
                                    "Last known ${it.name} (unconfirmed)"
                                } ?: "Unconfirmed"
                                uiState.isSessionActionRequired || uiState.isAccountPermissionRequired ->
                                    uiState.driverState?.status?.let {
                                        "Last known ${it.name} (access action required)"
                                    } ?: "Access action required"
                                uiState.isDriverStateStale -> uiState.driverState?.status?.let {
                                    "Last known ${it.name} (stale)"
                                } ?: "Stale"
                                else -> uiState.driverState?.status?.name ?: "UNKNOWN (Not Loaded)"
                            }
                            Text(
                                text = "Driver Authority: $driverStatusText",
                                style = MaterialTheme.typography.bodyLarge,
                                color = when {
                                    uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ||
                                        uiState.isSessionActionRequired || uiState.isAccountPermissionRequired ||
                                        uiState.isDriverStateStale -> MaterialTheme.colorScheme.onSurfaceVariant
                                    uiState.driverState != null -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(top = Spacing.small)
                            )
                            Text(
                                text = uiState.backendStatusText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (uiState.isBackendAvailable &&
                                    !uiState.isReconciling &&
                                    !uiState.isMutationOutcomeUnconfirmed &&
                                    !uiState.isSessionActionRequired &&
                                    !uiState.isAccountPermissionRequired &&
                                    !uiState.isDriverStateStale
                                ) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(top = Spacing.extraSmall)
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
                                color = if (uiState.permissionState is PermissionState.Granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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
                                        onClick = onGrantLocationAccess,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = Spacing.medium)
                                    )
                                }
                                is PermissionState.PermanentlyDenied -> {
                                    PrimaryButton(
                                        text = "Open App Settings",
                                        onClick = onOpenAppSettings,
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
                                color = if (isEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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
                                    onClick = onOpenLocationSettings,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.medium)
                                )
                            }
                        }
                    }

                    // Dimension 4: Telemetry Upload Seam State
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
                                text = "Telemetry Upload Health",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val uploadText = when (val u = uiState.uploadState) {
                                is LocationUploadState.Idle -> "Upload Seam: Idle"
                                is LocationUploadState.Buffering -> "Upload Seam: Buffering (${u.count} samples)"
                                is LocationUploadState.Unavailable -> "Upload Seam: Unavailable (${u.reason})"
                                is LocationUploadState.Failed -> "Upload Seam: Failed (${u.message})"
                            }
                            Text(
                                text = uploadText,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = Spacing.small)
                            )
                        }
                    }

                    // Dimension 5: Active Tracking & Dispatch Actions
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

                            if (uiState.isMutatingState || uiState.isReconciling) {
                                Text(
                                    text = if (uiState.isReconciling) {
                                        "Checking dispatch status…"
                                    } else {
                                        "Updating dispatch state…"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = Spacing.small)
                                )
                            }

                            if (uiState.driverState?.status == DriverStatus.AVAILABLE) {
                                PrimaryButton(
                                    text = "Go Offline",
                                    onClick = { onAction(DriverHomeUiAction.GoOffline) },
                                    enabled = uiState.canGoOffline,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.medium)
                                )
                                if (!uiState.canGoOffline) {
                                    val reason = when {
                                        uiState.isSessionActionRequired ->
                                            "Sign out and sign in again to restore dispatch access."
                                        uiState.isAccountPermissionRequired ->
                                            "This account is not permitted to change dispatch status."
                                        uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
                                            "Dispatch status is being confirmed. Tap Refresh if it does not update."
                                        uiState.isDriverStateStale -> "Dispatch status is stale. Tap Refresh to reload it."
                                        !uiState.isBackendAvailable -> "Dispatch service is unreachable."
                                        uiState.isMutatingState -> "Operation in progress."
                                        else -> "Requirements to go offline not met."
                                    }
                                    Text(
                                        text = "Cannot go offline: $reason",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = Spacing.small)
                                    )
                                }
                            } else {
                                PrimaryButton(
                                    text = "Go Online",
                                    onClick = { onAction(DriverHomeUiAction.GoOnline) },
                                    enabled = uiState.canGoOnline,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.medium)
                                )
                                if (!uiState.canGoOnline) {
                                    val reason = when {
                                        uiState.isSessionActionRequired ->
                                            "Sign out and sign in again to restore dispatch access."
                                        uiState.isAccountPermissionRequired ->
                                            "This account is not permitted to change dispatch status."
                                        uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
                                            "Dispatch status is being confirmed. Tap Refresh if it does not update."
                                        uiState.isDriverStateStale -> "Dispatch status is stale. Tap Refresh to reload it."
                                        !uiState.isBackendAvailable -> "Dispatch service is unreachable."
                                        uiState.driverState == null -> "Driver authority state is not yet loaded. Tap Refresh."
                                        uiState.driverState.status != DriverStatus.OFFLINE -> "Driver is currently ${uiState.driverState.status.name}."
                                        uiState.permissionState !is PermissionState.Granted -> "Location permission must be granted."
                                        uiState.locationServiceState !is LocationServiceState.Enabled -> "Device location switch is turned off."
                                        uiState.isMutatingState -> "Operation in progress."
                                        else -> "Requirements to go online not met."
                                    }
                                    Text(
                                        text = "Cannot go online: $reason",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = Spacing.small)
                                    )
                                }
                            }
                        }
                    }

                    PrimaryButton(
                        text = "Recover Driver Session",
                        onClick = { onAction(DriverHomeUiAction.RecoverSession) },
                        enabled = uiState.canRecoverSession,
                        modifier = Modifier.fillMaxWidth()
                    )

                    PrimaryButton(
                        text = "Current Offer",
                        onClick = onNavigateToOffer,
                        modifier = Modifier.fillMaxWidth()
                    )

                    PrimaryButton(
                        text = "Refresh Status",
                        onClick = { onAction(DriverHomeUiAction.Refresh) },
                        modifier = Modifier.fillMaxWidth()
                    )

                    SecondaryButton(
                        text = "Sign Out",
                        onClick = { onAction(DriverHomeUiAction.EndSession) },
                        enabled = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.large)
                    )
                }
            }
        }
    }
}
