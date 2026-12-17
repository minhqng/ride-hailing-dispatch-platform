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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.driver.offer.formatOfferCountdown
import dev.ridehailing.mobile.presentation.driver.offer.rememberRemainingSeconds
import dev.ridehailing.mobile.presentation.driver.offer.shortTripReference
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import dev.ridehailing.mobile.presentation.navigation.production.DriverHomeMode
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiMapControls
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.ToiSheetState
import dev.ridehailing.mobile.presentation.toi.dialToiHotline
import dev.ridehailing.mobile.presentation.toi.rememberToiSheetState
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Driver Home screen platform layer (D-W04-08, docs/02 §2.4).
 *
 * Rules:
 * - Collects [DriverHomeUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Requests bounded Driver-state reconciliation on genuine RESUME via [LifecycleResumeEffect]
 *   (D-W07-05 Home scope): read-only refetch through the shared single-flight query owner.
 *   Recomposition alone never issues a refresh; the ViewModel ignores duplicates while a
 *   current query is active or an authority mutation is in flight.
 * - Displays the backend status, permission state, location service state and tracking state.
 * - Free of internal milestone text or temporary schedule placeholders.
 * - Prevents starting tracking when backend dispatch service is unavailable.
 *
 * Visual layer: TỚI v2 driver home. Full-bleed real-location map, floating
 * identity/status header, today's earnings card, quick actions and a white
 * bottom sheet that owns the dispatch control. Only presentation changed; the
 * ViewModel and actions are untouched, and the existing income-tab callback is
 * surfaced on the earnings card.
 */

/** Stable [AutoRefreshEffect] key: exactly one Home discovery loop at a time. */
private const val OFFER_DISCOVERY_KEY = "driver-home-offer-discovery"

@Composable
fun DriverHomeScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    locationServicesChecker: LocationServicesChecker? = null,
    onSessionEnded: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToOffer: () -> Unit = {},
    findRiderRequest: Int = 0,
    onFindRiderRequestHandled: () -> Unit = {},
    presentation: DriverHomeMode = DriverHomeMode.OVERVIEW,
    onOpenFindRider: () -> Unit = {},
    onOpenOverview: () -> Unit = {},
    onNavigateToIncome: (() -> Unit)? = null,
    driverDisplayName: String? = null,
    driverVehiclePlate: String? = null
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

    // A Driver who is already reserved or on a trip belongs in that trip, not
    // on the dispatch sheet. This also covers accepting an offer whose reply is
    // lost or fenced (late acknowledgement, session rotation): the canonical
    // server state still resumes the trip instead of stranding the Driver on
    // Home with a held reservation and no obvious way in.
    var autoOpenedTripId by rememberSaveable { mutableStateOf<String?>(null) }
    val activeTripId = (uiState as? DriverHomeUiState.Content)?.activeTripId
    LaunchedEffect(activeTripId) {
        if (activeTripId == null) {
            autoOpenedTripId = null
        } else if (activeTripId != autoOpenedTripId) {
            autoOpenedTripId = activeTripId
            onNavigateToTrip(activeTripId)
        }
    }

    fun currentRationale(): Boolean {
        val activity = context as? Activity ?: return false
        return activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
            activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    // Reads the real OS grant/rationale and dispatches the observation. Used
    // both for the initial composition and every later ON_RESUME. Without the
    // initial call, entering Home while the Activity is already RESUMED
    // (login/navigation) never delivers ON_RESUME to the new observer, so the
    // ViewModel stays at NotDetermined/Disabled and canGoOnline is false even
    // though the OS has granted location.
    fun syncPermissionState() {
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
    }

    suspend fun syncLocationServiceState() {
        val enabled = locationServicesChecker?.isLocationEnabled() ?: false
        onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = enabled))
    }

    // Initial observation: composition may happen after ON_RESUME already
    // fired (the common post-login path), so an observer-only approach leaves
    // the GoOnline gate permanently closed.
    LaunchedEffect(lifecycleOwner) {
        syncPermissionState()
        syncLocationServiceState()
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
                syncPermissionState()
                scope.launch { syncLocationServiceState() }
            }
            if (event == Lifecycle.Event.ON_STOP) {
                // Backgrounding withdraws the offer indication; a later resume
                // therefore never shows a pre-background offer as current.
                viewModel.onForegroundStopped()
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

    // Foreground offer discovery. Reuses the shared polling loop the rest of the
    // app already uses: it runs only at lifecycle STARTED (cancelled when the
    // screen is backgrounded), only while [DriverHomeUiState.Content.canDiscoverOffers]
    // is true, never overlaps runs, and backs off 2s -> 30s on failure. The query
    // itself goes through the existing Driver Offer repository/authority; this is
    // an automatic trigger for it, not a second offer source.
    val offerEligible = (uiState as? DriverHomeUiState.Content)?.canDiscoverOffers == true
    AutoRefreshEffect(
        interval = DriverHomeViewModel.OFFER_DISCOVERY_INTERVAL,
        enabled = offerEligible,
        key = OFFER_DISCOVERY_KEY
    ) {
        viewModel.refreshOfferPresence()
    }

    // Exactly one navigation per authoritative offer identity. The ViewModel emits
    // the request only for a new (trip, reservation, round) and marks the identity
    // consumed, so a second poll, a recomposition or a foreground return cannot open
    // the offer destination again.
    val offerNavigation by viewModel.offerNavigation.collectAsStateWithLifecycle()
    LaunchedEffect(offerNavigation) {
        val pending = offerNavigation ?: return@LaunchedEffect
        viewModel.onOfferNavigationHandled(pending)
        val current = (viewModel.uiState.value as? DriverHomeUiState.Content)?.offer
        if (current is DriverHomeOfferUiState.Incoming && current.identityKey == pending.identityKey) {
            onNavigateToOffer()
        }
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
        onNavigateToOffer = onNavigateToOffer,
        findRiderRequest = findRiderRequest,
        onFindRiderRequestHandled = onFindRiderRequestHandled,
        presentation = presentation,
        onOpenFindRider = onOpenFindRider,
        onOpenOverview = onOpenOverview,
        onNavigateToIncome = onNavigateToIncome,
        driverDisplayName = driverDisplayName,
        driverVehiclePlate = driverVehiclePlate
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
    onNavigateToOffer: () -> Unit = {},
    findRiderRequest: Int = 0,
    onFindRiderRequestHandled: () -> Unit = {},
    presentation: DriverHomeMode = DriverHomeMode.OVERVIEW,
    onOpenFindRider: () -> Unit = {},
    onOpenOverview: () -> Unit = {},
    onNavigateToIncome: (() -> Unit)? = null,
    driverDisplayName: String? = null,
    driverVehiclePlate: String? = null
) {
    MaterialTheme(colorScheme = ToiDriverColorScheme) {
        AppScaffold(modifier = modifier, containerColor = ToiBrand.Sand) { contentPadding ->
            when (uiState) {
                is DriverHomeUiState.Loading -> {
                    LoadingState(
                        message = "Đang tải bảng điều khiển…",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverHomeUiState.Error -> {
                    ErrorState(
                        title = "Không thể tải bảng điều khiển",
                        message = uiState.message,
                        retryText = "Thử lại",
                        onRetryClick = { onAction(DriverHomeUiAction.Refresh) },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverHomeUiState.Content -> {
                    DriverHomeDashboard(
                        uiState = uiState,
                        onAction = onAction,
                        contentPadding = contentPadding,
                        onGrantLocationAccess = onGrantLocationAccess,
                        onOpenAppSettings = onOpenAppSettings,
                        onOpenLocationSettings = onOpenLocationSettings,
                        onNavigateToTrip = onNavigateToTrip,
                        onNavigateToOffer = onNavigateToOffer,
                        findRiderRequest = findRiderRequest,
                        onFindRiderRequestHandled = onFindRiderRequestHandled,
                        presentation = presentation,
                        onOpenFindRider = onOpenFindRider,
                        onOpenOverview = onOpenOverview,
                        onNavigateToIncome = onNavigateToIncome,
                        driverDisplayName = driverDisplayName,
                        driverVehiclePlate = driverVehiclePlate
                    )
                }
            }
        }
    }
}

@Composable
private fun DriverHomeDashboard(
    uiState: DriverHomeUiState.Content,
    onAction: (DriverHomeUiAction) -> Unit,
    contentPadding: PaddingValues,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onNavigateToTrip: (String) -> Unit,
    onNavigateToOffer: () -> Unit,
    findRiderRequest: Int,
    onFindRiderRequestHandled: () -> Unit,
    presentation: DriverHomeMode,
    onOpenFindRider: () -> Unit,
    onOpenOverview: () -> Unit,
    onNavigateToIncome: (() -> Unit)?,
    driverDisplayName: String?,
    driverVehiclePlate: String?
) {
    val status = driverHomeStatusCopy(uiState)
    val screenHeight = LocalConfiguration.current.screenHeightDp
    val sheetMaxHeight = (screenHeight * 0.62f).dp.coerceAtLeast(300.dp)
    // Map-first by default: the Overview workspace opens on the peek so the
    // live map and today's earnings are the focus. The Find Rider workspace
    // opens expanded because it is the detailed dispatch pane. The shell's
    // "Tìm khách" focus request expands the sheet explicitly as well.
    val sheetState = rememberToiSheetState(
        initiallyExpanded = presentation == DriverHomeMode.FIND_RIDER
    )
    val context = LocalContext.current
    var recenterSignal by remember { mutableIntStateOf(0) }
    val todayEarnings = remember(uiState.earnings) { driverTodayEarnings(uiState.earnings) }
    // Attribution padding follows the live sheet edge, quantized so dragging
    // relayouts the overlay a few times instead of recomposing the map.
    val sheetHeight by remember(sheetState, sheetMaxHeight) {
        derivedStateOf {
            val raw = SHEET_PEEK_HEIGHT.value +
                (sheetMaxHeight.value - SHEET_PEEK_HEIGHT.value) * sheetState.fraction
            (raw / 24f).roundToInt().coerceAtLeast(12) * 24
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        DriverHomeMapHero(
            uiState = uiState,
            recenterSignal = recenterSignal,
            // Keep the required attribution above the sheet plus the floating
            // quick actions, which now also occupy map space.
            attributionBottomPadding = sheetHeight.dp + 120.dp,
            onGrantLocationAccess = onGrantLocationAccess,
            onOpenAppSettings = onOpenAppSettings,
            onOpenLocationSettings = onOpenLocationSettings,
            onAction = onAction,
            modifier = Modifier.fillMaxSize()
        )
        // Soft top scrim: the map stays visible, but the floating identity and
        // earnings keep their contrast. Sand-tinted rather than white so the
        // screen never reads as a white page sitting on a map.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(236.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            ToiBrand.Sand.copy(alpha = 0.96f),
                            ToiBrand.Sand.copy(alpha = 0.62f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
        ) {
            DriverFloatingTopBar(
                uiState = uiState,
                status = status,
                displayName = uiState.displayName ?: driverDisplayName,
                vehiclePlate = uiState.vehiclePlate ?: driverVehiclePlate,
                onAction = onAction,
                onGrantLocationAccess = onGrantLocationAccess,
                onOpenAppSettings = onOpenAppSettings,
                onOpenLocationSettings = onOpenLocationSettings,
                onOpenTrip = onNavigateToTrip,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 10.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))

            DriverEarningsCard(
                earnings = uiState.earnings,
                today = todayEarnings,
                onOpenIncome = onNavigateToIncome,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )

            Spacer(modifier = Modifier.weight(1f))

            // Existing map control, only meaningful with a real device fix.
            // Its "Về vị trí hiện tại" label is preserved by ToiMapControls.
            if (uiState.lastSample != null) {
                ToiMapControls(
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(end = 16.dp, bottom = 8.dp),
                    onRecenter = { recenterSignal++ }
                )
            }

            DriverQuickActions(
                onRefresh = { onAction(DriverHomeUiAction.Refresh) },
                onSupport = { dialToiHotline(context) }
            )

            ToiSheet(
                state = sheetState,
                peekHeight = SHEET_PEEK_HEIGHT,
                maxHeight = sheetMaxHeight,
                containerColor = Color.White,
                contentColor = ToiBrand.Navy,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                contentSpacing = 12.dp,
                scrollableBody = true,
                resetKey = presentation,
            ) {
                DriverDashboardContent(
                    uiState = uiState,
                    status = status,
                    todayEarnings = todayEarnings,
                    onAction = onAction,
                    onGrantLocationAccess = onGrantLocationAccess,
                    onOpenAppSettings = onOpenAppSettings,
                    onOpenLocationSettings = onOpenLocationSettings,
                    onNavigateToTrip = onNavigateToTrip,
                    onNavigateToOffer = onNavigateToOffer,
                    findRiderRequest = findRiderRequest,
                    onFindRiderRequestHandled = onFindRiderRequestHandled,
                    presentation = presentation,
                    onOpenFindRider = onOpenFindRider,
                    onOpenOverview = onOpenOverview,
                    sheetState = sheetState
                )
            }
        }
    }
}

/**
 * Floating "today" earnings summary. Amount and trip count are server-owned
 * ([DriverEarningsUiState.Loaded] only); an absent projection renders a dash,
 * never a zero-shaped invention.
 */
@Composable
private fun DriverEarningsCard(
    earnings: DriverEarningsUiState,
    today: DriverTodayEarnings?,
    onOpenIncome: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val content: @Composable () -> Unit = {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Thu nhập hôm nay",
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Muted,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.weight(1f))
                if (onOpenIncome != null) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = ToiBrand.Muted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                text = when {
                    today != null -> formatGrossAmount(today.amountMinor, today.currency)
                    earnings is DriverEarningsUiState.Loading -> "Đang tải…"
                    else -> "—"
                },
                style = MaterialTheme.typography.headlineLarge,
                color = if (today != null) ToiBrand.Teal else ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp)
            )
            if (today != null) {
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DriverEarningsStat(label = "${today.trips} chuyến")
                    Text(
                        text = "Đã trừ VAT và hoa hồng",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = when (earnings) {
                        is DriverEarningsUiState.Loading -> "Đang tải thu nhập hôm nay…"
                        is DriverEarningsUiState.Error ->
                            "Chưa tải được thu nhập. Mở Thu nhập để thử lại."
                        else -> "Chưa có dữ liệu thu nhập cho tài khoản này."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
    val cardModifier = modifier.fillMaxWidth()
    if (onOpenIncome != null) {
        Surface(
            onClick = onOpenIncome,
            modifier = cardModifier,
            shape = RoundedCornerShape(22.dp),
            color = Color.White,
            contentColor = ToiBrand.Navy,
            shadowElevation = 10.dp,
            content = content
        )
    } else {
        Surface(
            modifier = cardModifier,
            shape = RoundedCornerShape(22.dp),
            color = Color.White,
            contentColor = ToiBrand.Navy,
            shadowElevation = 10.dp,
            content = content
        )
    }
}

@Composable
private fun DriverEarningsStat(label: String) {
    Surface(shape = CircleShape, color = ToiBrand.Sand) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

/** Quick map-level actions. Every chip has a real existing handler. */
@Composable
private fun DriverQuickActions(
    onRefresh: () -> Unit,
    onSupport: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DriverQuickActionChip(
            icon = Icons.Rounded.Refresh,
            label = "Làm mới",
            onClick = onRefresh
        )
        DriverQuickActionChip(
            icon = Icons.Rounded.Phone,
            label = "Hỗ trợ",
            onClick = onSupport
        )
    }
}

@Composable
private fun DriverQuickActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick),
        shape = CircleShape,
        color = Color.White.copy(alpha = 0.97f),
        shadowElevation = 5.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ToiBrand.Navy,
                modifier = Modifier.size(17.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }
}

/** Server-owned "today" slice; no value is derived from a local counter. */
private data class DriverTodayEarnings(
    val amountMinor: Long,
    val trips: Int,
    val currency: String
)

private fun driverTodayEarnings(earnings: DriverEarningsUiState): DriverTodayEarnings? {
    val loaded = earnings as? DriverEarningsUiState.Loaded ?: return null
    val todayUtc = LocalDate.now(ZoneOffset.UTC).toString()
    val day = loaded.daily.days.firstOrNull { it.date == todayUtc }
    return DriverTodayEarnings(
        amountMinor = day?.netTotalMinor ?: day?.totalMinor ?: 0L,
        trips = day?.trips ?: 0,
        currency = loaded.daily.currency.ifBlank { loaded.summary.currency }
    )
}

/**
 * Full-bleed Driver map. It draws only the latest real tracking sample; when
 * no sample exists (offline/not granted yet) the surface renders a soft,
 * actionable placeholder. No demo coordination dot or invented coordinate is
 * ever drawn.
 */
@Composable
private fun DriverHomeMapHero(
    uiState: DriverHomeUiState.Content,
    recenterSignal: Int,
    attributionBottomPadding: Dp,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val sample = uiState.lastSample
    val point = sample?.let { GeoPoint(latitude = it.latitude, longitude = it.longitude) }
    val placeholder = driverHomeMapPlaceholder(uiState)
    // Renderer-owned style readiness. A failed style is a real unavailable
    // map, so the caller owns the text fallback and a retry that remounts the
    // renderer instead of leaving a blank/grid surface.
    var mapUnavailable by remember(point) { mutableStateOf(false) }
    var mapRetrySignal by remember { mutableIntStateOf(0) }
    Box(
        modifier = modifier
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ToiBrand.Sand,
                        ToiBrand.Mint.copy(alpha = 0.55f),
                        ToiBrand.Sand
                    )
                )
            )
    ) {
        if (point != null && !mapUnavailable) {
            key(mapRetrySignal) {
                RideMap(
                    pickup = null,
                    dropoff = null,
                    onMapTap = {},
                    currentLocation = point,
                    contentDescription = "Bản đồ quanh vị trí hiện tại của tài xế.",
                    onReadinessChange = { readiness ->
                        mapUnavailable = readiness == RideMapReadiness.UNAVAILABLE
                    },
                    initialCenter = point,
                    initialZoom = 15.2,
                    recenterTarget = point,
                    recenterSignal = recenterSignal,
                    recenterZoom = 15.2,
                    attributionBottomPadding = attributionBottomPadding,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (point == null || mapUnavailable) {
            val styleFallback = point != null
            val cardPlaceholder = placeholder ?: DriverHomeMapPlaceholder(
                title = "Chưa có bản đồ",
                message = "Không tải được bản đồ. Thử lại để xem khu vực quanh bạn.",
                actionLabel = "Thử lại bản đồ",
                action = DriverHomeMapPlaceholderAction.RETRY_LOCATION
            )
            val retryMapAction: (() -> Unit)? = if (styleFallback) {
                {
                    mapUnavailable = false
                    mapRetrySignal += 1
                }
            } else {
                null
            }
            DriverHomeMapPlaceholderCard(
                placeholder = cardPlaceholder,
                headline = if (styleFallback) "Đang tải bản đồ…" else "Đang xác định vị trí…",
                onGrantLocationAccess = onGrantLocationAccess,
                onOpenAppSettings = onOpenAppSettings,
                onOpenLocationSettings = onOpenLocationSettings,
                onAction = onAction,
                onRetryMap = retryMapAction,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
                    .fillMaxWidth()
            )
        }
    }
}

/**
 * Soft no-fix state: a location mark, a "locating" line and the same recovery
 * action the model already selected. No grid, no fabricated coordinate.
 */
@Composable
private fun DriverHomeMapPlaceholderCard(
    placeholder: DriverHomeMapPlaceholder,
    headline: String,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onAction: (DriverHomeUiAction) -> Unit,
    onRetryMap: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .background(Color.White.copy(alpha = 0.86f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Place,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(30.dp)
            )
        }
        Text(
            text = headline,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = ToiBrand.Navy,
            textAlign = TextAlign.Center
        )
        Text(
            text = placeholder.message,
            style = MaterialTheme.typography.bodyLarge,
            color = ToiBrand.Muted,
            textAlign = TextAlign.Center
        )
        Text(
            text = if (onRetryMap != null) {
                "Chạm nút bên dưới để tải lại bản đồ."
            } else {
                "Chạm nút bên dưới để cấp quyền hoặc thử lại."
            },
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            textAlign = TextAlign.Center
        )
        PrimaryButton(
            text = placeholder.actionLabel,
            onClick = {
                when (placeholder.action) {
                    DriverHomeMapPlaceholderAction.GRANT_PERMISSION ->
                        onGrantLocationAccess()
                    DriverHomeMapPlaceholderAction.OPEN_APP_SETTINGS ->
                        onOpenAppSettings()
                    DriverHomeMapPlaceholderAction.OPEN_LOCATION_SETTINGS ->
                        onOpenLocationSettings()
                    DriverHomeMapPlaceholderAction.RETRY_LOCATION ->
                        if (onRetryMap != null) {
                            onRetryMap()
                        } else {
                            onAction(DriverHomeUiAction.RefreshLocation)
                        }
                }
            },
            modifier = Modifier
                .widthIn(max = 280.dp)
                .padding(top = 4.dp)
        )
    }
}

@Composable
private fun DriverFloatingTopBar(
    uiState: DriverHomeUiState.Content,
    status: DriverHomeStatusCopy,
    displayName: String?,
    vehiclePlate: String?,
    onAction: (DriverHomeUiAction) -> Unit,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenTrip: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val trimmedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
    val name = trimmedName ?: "Tài xế"
    val subtitle = when {
        trimmedName == null -> null
        vehiclePlate.isNullOrBlank() -> "Tài xế"
        else -> "Tài xế • ${vehiclePlate.trim()}"
    }
    val driverStatus = uiState.driverState?.status
    val fenced = uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ||
        uiState.isDriverStateStale || uiState.isSessionActionRequired ||
        uiState.isAccountPermissionRequired
    val label = when {
        fenced -> status.chipLabel
        status.isOnline -> "Trực tuyến"
        driverStatus == DriverStatus.OFFLINE -> "Ngoại tuyến"
        else -> status.chipLabel
    }
    val tint = when {
        fenced -> status.tint
        status.isOnline -> ToiBrand.Online
        driverStatus == DriverStatus.OFFLINE -> ToiBrand.Muted
        else -> status.tint
    }
    // Same authority as the sheet's primary action: never a second mutation
    // path, never a local toggle.
    val activeTripId = uiState.activeTripId
    val onToggleStatus: () -> Unit = {
        when {
            uiState.isMutatingState || uiState.isReconciling ||
                uiState.isMutationOutcomeUnconfirmed || uiState.isSessionActionRequired ||
                uiState.isAccountPermissionRequired -> Unit
            activeTripId != null -> onOpenTrip(activeTripId)
            driverStatus == DriverStatus.AVAILABLE ->
                if (uiState.canGoOffline) onAction(DriverHomeUiAction.GoOffline) else Unit
            uiState.canGoOnline -> onAction(DriverHomeUiAction.GoOnline)
            driverStatus == DriverStatus.OFFLINE -> driverHomeFixAction(
                uiState = uiState,
                onAction = onAction,
                onGrantLocationAccess = onGrantLocationAccess,
                onOpenAppSettings = onOpenAppSettings,
                onOpenLocationSettings = onOpenLocationSettings
            ).invoke()
            driverStatus == null && uiState.isBackendAvailable ->
                onAction(DriverHomeUiAction.Refresh)
            else -> Unit
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = CircleShape,
            color = ToiBrand.Navy,
            shadowElevation = 4.dp
        ) {
            Box(
                modifier = Modifier.size(44.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = driverInitials(name),
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp)
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        DriverStatusPill(
            label = label,
            tint = tint,
            onClick = onToggleStatus,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

@Composable
private fun DriverStatusPill(
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = "Thay đổi trạng thái nhận chuyến",
                onClick = onClick
            ),
        shape = CircleShape,
        color = Color.White.copy(alpha = 0.96f),
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .background(tint, CircleShape)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = tint,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 7.dp)
            )
        }
    }
}

/** Routes a blocked GoOnline to the concrete fix, exactly as before. */
private fun driverHomeFixAction(
    uiState: DriverHomeUiState.Content,
    onAction: (DriverHomeUiAction) -> Unit,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit
): () -> Unit = when (uiState.goOnlineBlocker) {
    GoOnlineBlocker.PERMISSION_MISSING ->
        if (uiState.permissionState is PermissionState.PermanentlyDenied) {
            onOpenAppSettings
        } else {
            onGrantLocationAccess
        }
    GoOnlineBlocker.LOCATION_SERVICES_DISABLED -> onOpenLocationSettings
    GoOnlineBlocker.BACKEND_UNAVAILABLE,
    GoOnlineBlocker.UNKNOWN_STATE,
    GoOnlineBlocker.STALE_STATE,
    GoOnlineBlocker.CHECKING -> ({ onAction(DriverHomeUiAction.Refresh) })
    else -> ({ onAction(DriverHomeUiAction.GoOnline) })
}

private fun driverInitials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "TX"
        parts.size == 1 -> parts.first().take(2).uppercase()
        else -> (parts.first().take(1) + parts.last().take(1)).uppercase()
    }
}

@Composable
private fun DriverDashboardContent(
    uiState: DriverHomeUiState.Content,
    status: DriverHomeStatusCopy,
    todayEarnings: DriverTodayEarnings?,
    onAction: (DriverHomeUiAction) -> Unit,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onNavigateToTrip: (String) -> Unit,
    onNavigateToOffer: () -> Unit,
    findRiderRequest: Int,
    onFindRiderRequestHandled: () -> Unit,
    presentation: DriverHomeMode,
    onOpenFindRider: () -> Unit,
    onOpenOverview: () -> Unit,
    sheetState: ToiSheetState
) {
    // "Tìm khách" is a navigation-only focus request from the shell. The
    // dispatch control is the sheet's first block, so opening the sheet is
    // enough to focus it; no dispatch state or tracking is touched.
    LaunchedEffect(findRiderRequest, sheetState) {
        if (findRiderRequest > 0) {
            sheetState.expand()
            onFindRiderRequestHandled()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DriverGoOnlineCard(
            uiState = uiState,
            status = status,
            onAction = onAction,
            onGrantLocationAccess = onGrantLocationAccess,
            onOpenAppSettings = onOpenAppSettings,
            onOpenLocationSettings = onOpenLocationSettings,
            onOpenTrip = onNavigateToTrip
        )

        if (uiState.showsTrackingResumeNotice) {
            DriverTrackingResumeNotice(
                uiState = uiState,
                onAction = onAction
            )
        }

        if (todayEarnings != null) {
            DriverTodayMetrics(today = todayEarnings)
        }

        uiState.errorMessage?.let { message ->
            DriverNoticeCard(message = message)
        }

        uiState.activeTripId?.let { tripId ->
            DriverCurrentTripCard(
                tripId = tripId,
                onOpenTrip = { onNavigateToTrip(tripId) }
            )
        }

        (uiState.offer as? DriverHomeOfferUiState.Incoming)?.let { offer ->
            DriverOfferCard(offer = offer, onNavigateToOffer = onNavigateToOffer)
        }

        DriverLocationTrackingCard(
            uiState = uiState,
            onGrantLocationAccess = onGrantLocationAccess,
            onOpenAppSettings = onOpenAppSettings,
            onOpenLocationSettings = onOpenLocationSettings
        )

        // Both home workspaces stay reachable. The tags and callbacks are the
        // existing ones, only the surrounding chrome changed.
        when (presentation) {
            DriverHomeMode.OVERVIEW -> TextButton(
                onClick = onOpenFindRider,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("driver-open-find-rider")
            ) {
                Text(text = "Mở chế độ tìm khách")
            }
            DriverHomeMode.FIND_RIDER -> TextButton(
                onClick = onOpenOverview,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("driver-open-overview")
            ) {
                Text(text = "Tổng quan")
            }
        }

        SecondaryButton(
            text = "Khôi phục phiên tài xế",
            onClick = { onAction(DriverHomeUiAction.RecoverSession) },
            enabled = uiState.canRecoverSession
        )

        SecondaryButton(
            text = "Đăng xuất",
            onClick = { onAction(DriverHomeUiAction.EndSession) },
            enabled = true
        )
    }
}

/**
 * Honest tracking continuity notice.
 *
 * Shown only when the authoritative Driver status says location should be
 * flowing (AVAILABLE/RESERVED/ON_TRIP) while local capture is Stopped/Error.
 * The screen never presents tracking as running here; both recovery controls
 * reuse the existing session actions and their guards.
 */
@Composable
private fun DriverTrackingResumeNotice(
    uiState: DriverHomeUiState.Content,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("driver_tracking_resume_notice"),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Amber.copy(alpha = 0.12f)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Chưa chia sẻ vị trí",
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Bạn đang nhận chuyến nhưng ứng dụng chưa gửi vị trí. " +
                    "Khôi phục phiên hoặc đăng nhập lại để tiếp tục chia sẻ.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    text = "Khôi phục phiên",
                    onClick = { onAction(DriverHomeUiAction.RecoverSession) },
                    enabled = uiState.canRecoverSession,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("driver_tracking_resume_recover")
                )
                SecondaryButton(
                    text = "Đăng nhập lại",
                    onClick = { onAction(DriverHomeUiAction.EndSession) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("driver_tracking_resume_relogin")
                )
            }
        }
    }
}

/**
 * Compact data tiles. "Giờ online" is deliberately absent: no online-duration
 * value exists in the current state, so no number is invented.
 */
@Composable
private fun DriverTodayMetrics(today: DriverTodayEarnings) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DriverMetricChip(
            value = "${today.trips}",
            label = "Chuyến",
            modifier = Modifier.weight(1f)
        )
        DriverMetricChip(
            value = formatGrossAmount(today.amountMinor, today.currency),
            label = "Thu nhập",
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DriverMetricChip(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = ToiBrand.Sand
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted
            )
        }
    }
}

@Composable
internal fun DriverSheetHeader(status: DriverHomeStatusCopy) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Bảng điều khiển",
                style = MaterialTheme.typography.headlineSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "Quản lý trạng thái nhận chuyến.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
        Surface(
            shape = CircleShape,
            color = status.tint.copy(alpha = 0.13f)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .padding(11.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocalTaxi,
                    contentDescription = null,
                    tint = status.tint
                )
            }
        }
    }
}

@Composable
private fun DriverGoOnlineCard(
    uiState: DriverHomeUiState.Content,
    status: DriverHomeStatusCopy,
    onAction: (DriverHomeUiAction) -> Unit,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenTrip: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val driverStatus = uiState.driverState?.status
    val online = driverStatus == DriverStatus.AVAILABLE
    val offline = driverStatus == DriverStatus.OFFLINE
    val blocker = uiState.goOnlineBlocker
    val activeTripId = uiState.activeTripId
    val openingTrip = uiState.isOpeningTrip
    val fenced = uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ||
        uiState.isDriverStateStale || uiState.isSessionActionRequired ||
        uiState.isAccountPermissionRequired
    val capturedAt = uiState.lastSample?.capturedAt
    val expiresAt = capturedAt?.plus(60_000L)
    var stale by remember(expiresAt) { mutableStateOf(expiresAt == null || expiresAt <= System.currentTimeMillis()) }
    LaunchedEffect(expiresAt, online) {
        if (online && expiresAt != null) {
            kotlinx.coroutines.delay((expiresAt - System.currentTimeMillis()).coerceAtLeast(0L))
            stale = true
        }
    }
    val waitingForFix = online && !fenced &&
        (stale || uiState.uploadState is dev.ridehailing.mobile.domain.location.LocationUploadState.Failed)
    val statusLabel = when {
        fenced -> status.headline
        waitingForFix -> "Đang cập nhật vị trí"
        online -> "Đang nhận chuyến"
        offline -> "Đang tắt nhận chuyến"
        openingTrip -> "Đang mở chuyến…"
        else -> status.headline
    }
    val statusTint = when {
        fenced -> status.tint
        waitingForFix -> ToiBrand.Amber
        online -> ToiBrand.Online
        offline -> ToiBrand.Muted
        else -> status.tint
    }
    val reason: String? = when {
        openingTrip -> null
        online && !uiState.canGoOffline && !uiState.isMutatingState ->
            "Không thể tắt nhận chuyến: ${goOfflineReason(uiState)}"
        !online && activeTripId == null &&
            blocker != GoOnlineBlocker.NONE && blocker != GoOnlineBlocker.PROCESSING ->
            "Không thể bật nhận chuyến: ${goOnlineReason(uiState)}"
        else -> null
    }
    val secondaryText = when {
        openingTrip -> "Đang xác định chuyến hiện tại từ máy chủ."
        activeTripId != null && !online -> "Chuyến đã được giữ. Mở chuyến để tiếp tục."
        waitingForFix && reason == null -> "Cần vị trí mới để nhận chuyến. Hãy kiểm tra GPS và kết nối mạng."
        else -> reason ?: status.headline
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .background(statusTint, CircleShape)
            )
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        Text(
            text = secondaryText,
            style = MaterialTheme.typography.bodySmall,
            color = if (reason != null) ToiBrand.Amber else ToiBrand.Muted,
            fontWeight = if (reason != null) FontWeight.Bold else FontWeight.Normal
        )

        if (online) {
            PrimaryButton(
                text = if (uiState.isMutatingState) {
                    "Đang tắt nhận chuyến…"
                } else {
                    "Tạm dừng nhận chuyến"
                },
                onClick = { onAction(DriverHomeUiAction.GoOffline) },
                enabled = uiState.canGoOffline,
                isLoading = uiState.isMutatingState
            )
        } else if (activeTripId != null) {
            // A held trip is not a dead dispatch toggle: let the Driver reopen
            // the assignment even after the automatic navigation has run once.
            PrimaryButton(
                text = "Mở chuyến",
                onClick = { onOpenTrip(activeTripId) }
            )
        } else if (openingTrip) {
            // The server assigned a trip but has not projected its Trip id yet.
            // Keep a working action instead of a locked "Bật nhận chuyến".
            PrimaryButton(
                text = "Làm mới trạng thái",
                onClick = { onAction(DriverHomeUiAction.Refresh) }
            )
        } else {
            // Never render a dead primary action. Dispatch remains the
            // authority gate, but a missing prerequisite routes the tap to
            // the concrete fix (permission prompt, settings, refresh).
            val enabled = when (blocker) {
                GoOnlineBlocker.PROCESSING,
                GoOnlineBlocker.CHECKING,
                GoOnlineBlocker.SESSION_ACTION,
                GoOnlineBlocker.ACCOUNT_PERMISSION,
                GoOnlineBlocker.NOT_OFFLINE -> false
                else -> true
            }
            PrimaryButton(
                text = if (blocker == GoOnlineBlocker.NONE) {
                    "Bắt đầu nhận chuyến"
                } else {
                    goOnlineButtonLabel(uiState, blocker)
                },
                onClick = {
                    when (blocker) {
                        GoOnlineBlocker.PERMISSION_MISSING ->
                            if (uiState.permissionState is PermissionState.PermanentlyDenied) {
                                onOpenAppSettings()
                            } else {
                                onGrantLocationAccess()
                            }
                        GoOnlineBlocker.LOCATION_SERVICES_DISABLED -> onOpenLocationSettings()
                        GoOnlineBlocker.BACKEND_UNAVAILABLE,
                        GoOnlineBlocker.UNKNOWN_STATE,
                        GoOnlineBlocker.STALE_STATE,
                        GoOnlineBlocker.CHECKING -> onAction(DriverHomeUiAction.Refresh)
                        else -> onAction(DriverHomeUiAction.GoOnline)
                    }
                },
                enabled = enabled,
                isLoading = blocker == GoOnlineBlocker.PROCESSING
            )
            if (blocker == GoOnlineBlocker.PROCESSING) {
                Text(
                    text = "Đang lấy vị trí hiện tại và bật nhận chuyến…",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }
    }
}

private fun goOnlineButtonLabel(
    uiState: DriverHomeUiState.Content,
    blocker: GoOnlineBlocker
): String = when (blocker) {
    GoOnlineBlocker.PROCESSING -> "Đang bật nhận chuyến…"
    GoOnlineBlocker.CHECKING -> "Đang xác nhận trạng thái…"
    GoOnlineBlocker.PERMISSION_MISSING ->
        if (uiState.permissionState is PermissionState.PermanentlyDenied) {
            "Mở cài đặt ứng dụng"
        } else {
            "Cấp quyền vị trí để nhận chuyến"
        }
    GoOnlineBlocker.LOCATION_SERVICES_DISABLED -> "Bật vị trí trong Cài đặt"
    GoOnlineBlocker.BACKEND_UNAVAILABLE -> "Thử lại kết nối"
    GoOnlineBlocker.UNKNOWN_STATE,
    GoOnlineBlocker.STALE_STATE -> "Làm mới trạng thái"
    else -> "Bật nhận chuyến"
}

@Composable
private fun DriverNoticeCard(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFFFFF1EF),
        border = BorderStroke(1.dp, DriverDanger.copy(alpha = 0.25f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "Thông báo",
                style = MaterialTheme.typography.titleSmall,
                color = DriverDanger,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = DriverDanger,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
internal fun DriverCurrentTripCard(
    tripId: String,
    onOpenTrip: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Navy,
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(ToiBrand.OnlineBright, CircleShape)
                )
                Text(
                    text = "Chuyến đi hiện tại",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(start = 7.dp)
                )
            }
            Text(
                text = "Mã chuyến",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.65f),
                modifier = Modifier.padding(top = 4.dp)
            )
            Text(
                text = driverTripShortReference(tripId) ?: tripId,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            PrimaryButton(
                text = "Xem chuyến đi",
                onClick = onOpenTrip,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
}

/**
 * Incoming-offer card. Renders only while [DriverHomeOfferUiState.Incoming] is
 * the latest successful server answer, so it never asserts an offer that the
 * authority did not confirm.
 *
 * Every value shown is server-owned: the trip reference, the server deadline
 * countdown and the presence itself. Reservation/round identity is carried in
 * the state but is not shown; distance, ETA, fare and earnings are absent here
 * (the offer destination owns those) and are never substituted with invented
 * values.
 */
@Composable
private fun DriverOfferCard(
    offer: DriverHomeOfferUiState.Incoming,
    onNavigateToOffer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val remainingSeconds = rememberRemainingSeconds(offer.expiresAt)
    val deadlineLabel = when {
        offer.expiresAt == null -> "Hạn phản hồi do máy chủ quyết định"
        remainingSeconds > 0L -> "Còn ${formatOfferCountdown(remainingSeconds)} để phản hồi"
        else -> "Đã tới hạn — đang chờ máy chủ xác nhận"
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Mint.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(ToiBrand.Navy, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalOffer,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 11.dp)
                ) {
                    Text(
                        text = "Chuyến mời mới",
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = deadlineLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                    Text(
                        text = "Mã chuyến ${shortTripReference(offer.tripId)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(20.dp)
                )
            }
            PrimaryButton(
                text = "Xem chuyến mời",
                onClick = onNavigateToOffer
            )
        }
    }
}

@Composable
private fun DriverLocationTrackingCard(
    uiState: DriverHomeUiState.Content,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (permissionLabel, permissionDescription) = permissionCopy(uiState.permissionState)
    val locationEnabled = uiState.locationServiceState is LocationServiceState.Enabled

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Sand
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(ToiBrand.Mint, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = null,
                        tint = ToiBrand.Navy,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 11.dp)
                ) {
                    Text(
                        text = "GPS & theo dõi",
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Vị trí chỉ được gửi khi bạn nhận chuyến.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }

            DriverInfoLine(
                label = "Quyền vị trí",
                value = permissionLabel,
                emphasized = uiState.permissionState is PermissionState.Granted
            )
            Text(
                text = permissionDescription,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
            DriverInfoLine(
                label = "Vị trí thiết bị",
                value = if (locationEnabled) {
                    "Đã bật vị trí hệ thống"
                } else {
                    "Đã tắt vị trí hệ thống"
                },
                emphasized = locationEnabled
            )
            DriverInfoLine(
                label = "Theo dõi",
                value = trackingCopy(uiState.trackingState),
                emphasized = uiState.trackingState is TrackingState.Running
            )
            if (uiState.isMutatingState || uiState.isReconciling) {
                Text(
                    text = if (uiState.isReconciling) {
                        "Đang xác nhận trạng thái điều phối…"
                    } else {
                        "Đang cập nhật trạng thái điều phối…"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold
                )
            }

            when (uiState.permissionState) {
                is PermissionState.NotDetermined,
                is PermissionState.Denied -> {
                    SecondaryButton(
                        text = "Cấp quyền vị trí",
                        onClick = onGrantLocationAccess
                    )
                }
                is PermissionState.PermanentlyDenied -> {
                    SecondaryButton(
                        text = "Mở cài đặt ứng dụng",
                        onClick = onOpenAppSettings
                    )
                }
                is PermissionState.Granted -> Unit
            }
            if (!locationEnabled) {
                Text(
                    text = "Công tắc vị trí trên thiết bị đang tắt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
                SecondaryButton(
                    text = "Bật vị trí trong Cài đặt",
                    onClick = onOpenLocationSettings
                )
            }
        }
    }
}

@Composable
private fun DriverInfoLine(
    label: String,
    value: String,
    emphasized: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = if (emphasized) ToiBrand.Teal else ToiBrand.Navy,
            fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier
                .weight(1.4f)
                .padding(start = 12.dp)
        )
    }
}

/** Visual projection of the authoritative dispatch state for the dashboard. */
internal data class DriverHomeStatusCopy(
    val chipLabel: String,
    val style: StatusStyle,
    val headline: String,
    val isOnline: Boolean
) {
    val tint: Color
        get() = when (style) {
            StatusStyle.SUCCESS -> ToiBrand.Online
            StatusStyle.WARNING -> ToiBrand.Amber
            StatusStyle.ERROR -> DriverDanger
            StatusStyle.NEUTRAL -> ToiBrand.Muted
        }
}

internal fun driverHomeStatusCopy(uiState: DriverHomeUiState.Content): DriverHomeStatusCopy {
    val driverStatus = uiState.driverState?.status
    val (chipLabel, style) = when {
        uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
            "Đang kiểm tra" to StatusStyle.WARNING
        uiState.isSessionActionRequired ->
            "Cần đăng nhập" to StatusStyle.ERROR
        uiState.isAccountPermissionRequired ->
            "Cần quyền tài khoản" to StatusStyle.ERROR
        uiState.isDriverStateStale -> "Trạng thái cũ" to StatusStyle.WARNING
        uiState.isOpeningTrip -> "Đang mở chuyến" to StatusStyle.WARNING
        driverStatus == DriverStatus.AVAILABLE -> "Đang trực tuyến" to StatusStyle.SUCCESS
        driverStatus == DriverStatus.OFFLINE -> "Đang ngoại tuyến" to StatusStyle.WARNING
        driverStatus == DriverStatus.RESERVED -> "Đã giữ chuyến" to StatusStyle.NEUTRAL
        driverStatus == DriverStatus.ON_TRIP -> "Đang chở khách" to StatusStyle.SUCCESS
        uiState.isBackendAvailable -> "Đã kết nối điều phối" to StatusStyle.NEUTRAL
        !uiState.hasStatusCheckCompleted -> "Chưa kiểm tra trạng thái" to StatusStyle.NEUTRAL
        else -> "Điều phối không khả dụng" to StatusStyle.WARNING
    }

    val headline = when {
        uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
            "Đang đồng bộ trạng thái"
        uiState.isSessionActionRequired -> "Cần khôi phục phiên"
        uiState.isAccountPermissionRequired -> "Tài khoản chưa đủ quyền"
        uiState.isDriverStateStale -> "Trạng thái cần làm mới"
        uiState.isOpeningTrip -> "Đang mở chuyến…"
        driverStatus == DriverStatus.AVAILABLE -> "Sẵn sàng nhận chuyến"
        driverStatus == DriverStatus.OFFLINE -> "Chưa nhận chuyến"
        driverStatus == DriverStatus.RESERVED -> "Đang giữ chuyến"
        driverStatus == DriverStatus.ON_TRIP -> "Đang phục vụ chuyến"
        !uiState.hasStatusCheckCompleted -> "Chưa có trạng thái"
        uiState.isBackendAvailable -> "Kết nối điều phối ổn định"
        else -> "Điều phối chưa sẵn sàng"
    }

    return DriverHomeStatusCopy(
        chipLabel = chipLabel,
        style = style,
        headline = headline,
        isOnline = driverStatus == DriverStatus.AVAILABLE
    )
}

private val DriverDanger = Color(0xFFB3261E)

/**
 * Light-only TỚI driver scheme. Theme files are owned by the design-system
 * integrator, so the navy/coral/cream remap is scoped to these two screens.
 */
private val ToiDriverColorScheme = LightColorScheme.copy(
    primary = ToiBrand.Teal,
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = ToiBrand.Navy,
    secondary = ToiBrand.Teal,
    onSecondary = Color.White,
    secondaryContainer = ToiBrand.Mint,
    onSecondaryContainer = ToiBrand.Navy,
    background = ToiBrand.Sand,
    onBackground = ToiBrand.Navy,
    surface = Color.White,
    onSurface = ToiBrand.Navy,
    surfaceVariant = Color(0xFFF1ECE4),
    onSurfaceVariant = ToiBrand.Muted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF4EFE8),
    surfaceContainerHigh = Color(0xFFEDE6DD),
    surfaceContainerHighest = Color(0xFFE6DED3),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line
)

private fun permissionCopy(permissionState: PermissionState): Pair<String, String> =
    when (permissionState) {
        is PermissionState.NotDetermined -> "Chưa yêu cầu" to
            "Cần quyền vị trí để nhận chuyến."
        is PermissionState.Denied -> "Quyền bị từ chối" to
            "Quyền vị trí đã bị từ chối. Vui lòng cấp quyền để tiếp tục."
        is PermissionState.PermanentlyDenied -> "Bị từ chối vĩnh viễn" to
            "Quyền vị trí đã bị tắt trong cài đặt hệ thống."
        is PermissionState.Granted -> when (permissionState.precision) {
            LocationPrecision.PRECISE -> "Đã cấp vị trí chính xác" to
                "GPS độ chính xác cao đang hoạt động."
            LocationPrecision.APPROXIMATE -> "Chỉ vị trí gần đúng" to
                "Đang dùng vị trí gần đúng; nên bật vị trí chính xác."
        }
    }

private fun trackingCopy(trackingState: TrackingState): String = when (trackingState) {
    is TrackingState.Stopped -> "Theo dõi đang tắt"
    is TrackingState.Starting -> "Đang bắt đầu theo dõi…"
    is TrackingState.Running -> "Đang theo dõi (Phiên: ${trackingState.sessionId.take(8)})"
    is TrackingState.Stopping -> "Đang dừng theo dõi…"
    is TrackingState.RecoveryRequired -> "Theo dõi bị gián đoạn: " +
        (driverHomeUserFacingError(trackingState.reason) ?: "Cần khôi phục phiên.")
    is TrackingState.Error -> "Lỗi theo dõi: " +
        (driverHomeUserFacingError(trackingState.message) ?: "Không chia sẻ được vị trí.")
}

private fun driverStatusLabel(status: DriverStatus): String = when (status) {
    DriverStatus.AVAILABLE -> "trực tuyến"
    DriverStatus.OFFLINE -> "ngoại tuyến"
    DriverStatus.RESERVED -> "giữ chuyến"
    DriverStatus.ON_TRIP -> "chở khách"
}

private fun goOnlineReason(uiState: DriverHomeUiState.Content): String = when (uiState.goOnlineBlocker) {
    GoOnlineBlocker.PROCESSING -> "Đang xử lý."
    GoOnlineBlocker.CHECKING ->
        "Trạng thái điều phối đang được xác nhận. Nhấn Làm mới nếu chưa cập nhật."
    GoOnlineBlocker.SESSION_ACTION ->
        "Đăng xuất rồi đăng nhập lại để khôi phục quyền điều phối."
    GoOnlineBlocker.ACCOUNT_PERMISSION ->
        "Tài khoản này không được phép thay đổi trạng thái điều phối."
    GoOnlineBlocker.STALE_STATE ->
        "Trạng thái điều phối đã cũ. Nhấn Làm mới để tải lại."
    GoOnlineBlocker.BACKEND_UNAVAILABLE -> "Không thể kết nối dịch vụ điều phối."
    GoOnlineBlocker.UNKNOWN_STATE -> "Chưa tải được quyền tài xế. Nhấn Làm mới."
    GoOnlineBlocker.NOT_OFFLINE ->
        "Tài xế hiện đang ${uiState.driverState?.status?.let(::driverStatusLabel) ?: "không rõ trạng thái"}."
    GoOnlineBlocker.PERMISSION_MISSING -> "Cần cấp quyền vị trí."
    GoOnlineBlocker.LOCATION_SERVICES_DISABLED -> "Công tắc vị trí trên thiết bị đang tắt."
    GoOnlineBlocker.NONE -> "Chưa đủ điều kiện để bật nhận chuyến."
}

private fun goOfflineReason(uiState: DriverHomeUiState.Content): String {
    return when {
        uiState.isSessionActionRequired ->
            "Đăng xuất rồi đăng nhập lại để khôi phục quyền điều phối."
        uiState.isAccountPermissionRequired ->
            "Tài khoản này không được phép thay đổi trạng thái điều phối."
        uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
            "Trạng thái điều phối đang được xác nhận. Nhấn Làm mới nếu chưa cập nhật."
        uiState.isDriverStateStale ->
            "Trạng thái điều phối đã cũ. Nhấn Làm mới để tải lại."
        !uiState.isBackendAvailable -> "Không thể kết nối dịch vụ điều phối."
        uiState.isMutatingState -> "Đang xử lý."
        else -> "Chưa đủ điều kiện để tắt nhận chuyến."
    }
}

/**
 * Collapsed sheet height: handle, the live dispatch status line (including a
 * wrapped amber blocker reason) and the primary action. Sized so the button is
 * never clipped when collapsed.
 */
private val SHEET_PEEK_HEIGHT = 224.dp
