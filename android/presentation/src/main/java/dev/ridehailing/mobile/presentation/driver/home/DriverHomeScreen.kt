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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.navigation.production.DriverHomeMode
import dev.ridehailing.mobile.presentation.toi.ToiSheetState
import dev.ridehailing.mobile.presentation.toi.rememberToiSheetState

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
 * Visual layer: TỚI v2 driver home. Full-bleed real-location map, floating status
 * pill and a cream dashboard sheet. Only presentation changed; ViewModel,
 * actions and navigation are untouched.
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
    onOpenOverview: () -> Unit = {}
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
        onOpenOverview = onOpenOverview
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
    onOpenOverview: () -> Unit = {}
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
                        onOpenOverview = onOpenOverview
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
    onOpenOverview: () -> Unit
) {
    val status = driverHomeStatusCopy(uiState)
    val screenHeight = LocalConfiguration.current.screenHeightDp
    val sheetMaxHeight = (screenHeight * 0.62f).dp.coerceAtLeast(300.dp)
    val sheetState = rememberToiSheetState()
    var recenterSignal by remember { mutableIntStateOf(0) }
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
            attributionBottomPadding = if (sheetState.isCollapsed) 48.dp else sheetHeight.dp,
            onGrantLocationAccess = onGrantLocationAccess,
            onOpenAppSettings = onOpenAppSettings,
            onOpenLocationSettings = onOpenLocationSettings,
            onAction = onAction,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.92f),
                            Color.White.copy(alpha = 0.45f),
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
                status = status,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 10.dp)
            )

            Spacer(modifier = Modifier.weight(1f))

            if (uiState.lastSample != null) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(end = 16.dp, bottom = 12.dp)
                        .size(46.dp)
                        .clickable { recenterSignal++ },
                    shape = CircleShape,
                    color = Color.White,
                    shadowElevation = 6.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.MyLocation,
                            contentDescription = "Về vị trí hiện tại",
                            tint = ToiBrand.Teal,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }

            ToiSheet(
                state = sheetState,
                peekHeight = SHEET_PEEK_HEIGHT,
                maxHeight = sheetMaxHeight,
                containerColor = ToiBrand.Sand,
                contentColor = ToiBrand.Navy,
                shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp),
                contentSpacing = 12.dp,
                // The Find Rider dashboard owns its scroll state (focus requests
                // scroll to the GoOnline card), so the sheet body must not nest one
                // there. The Overview pane has no scroll owner of its own and its
                // four cards exceed the sheet's height cap once a trip is active, so
                // it must scroll: without this the current-trip card — the only route
                // from Overview to the trip the Driver just accepted — was clipped and
                // unreachable.
                scrollableBody = presentation == DriverHomeMode.OVERVIEW,
                resetKey = presentation,
            ) {
                when (presentation) {
                    DriverHomeMode.OVERVIEW -> DriverOverviewPanel(
                        uiState = uiState,
                        status = status,
                        onOpenFindRider = onOpenFindRider,
                        onOpenTrip = onNavigateToTrip
                    )
                    DriverHomeMode.FIND_RIDER -> DriverDashboardContent(
                        uiState = uiState,
                        status = status,
                        onAction = onAction,
                        onGrantLocationAccess = onGrantLocationAccess,
                        onOpenAppSettings = onOpenAppSettings,
                        onOpenLocationSettings = onOpenLocationSettings,
                        onNavigateToTrip = onNavigateToTrip,
                        onNavigateToOffer = onNavigateToOffer,
                        findRiderRequest = findRiderRequest,
                        onFindRiderRequestHandled = onFindRiderRequestHandled,
                        onOpenOverview = onOpenOverview,
                        sheetState = sheetState
                    )
                }
            }
        }
    }
}

/**
 * Full-bleed Driver map. It draws only the latest real tracking sample; when
 * no sample exists (offline/not granted yet) the surface renders a neutral,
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
    Box(
        modifier = modifier
            .background(Color(0xFFF0F3F0))
            .drawBehind {
                // Neutral map-paper grid: a deliberate placeholder surface,
                // never an empty beige block and never a fabricated location.
                val step = 34.dp.toPx()
                val gridColor = Color(0xFFDDE4DD)
                var x = 0f
                while (x <= size.width) {
                    drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), 1f)
                    x += step
                }
                var y = 0f
                while (y <= size.height) {
                    drawLine(gridColor, Offset(0f, y), Offset(size.width, y), 1f)
                    y += step
                }
            }
    ) {
        if (point != null) {
            RideMap(
                pickup = null,
                dropoff = null,
                onMapTap = {},
                currentLocation = point,
                contentDescription = "Bản đồ quanh vị trí hiện tại của tài xế.",
                initialCenter = point,
                initialZoom = 15.2,
                recenterTarget = point,
                recenterSignal = recenterSignal,
                recenterZoom = 15.2,
                attributionBottomPadding = attributionBottomPadding,
                modifier = Modifier.fillMaxSize()
            )
        } else if (placeholder != null) {
            DriverHomeMapPlaceholderCard(
                placeholder = placeholder,
                onGrantLocationAccess = onGrantLocationAccess,
                onOpenAppSettings = onOpenAppSettings,
                onOpenLocationSettings = onOpenLocationSettings,
                onAction = onAction,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp)
                    .fillMaxWidth()
            )
        }
    }
}

@Composable
private fun DriverHomeMapPlaceholderCard(
    placeholder: DriverHomeMapPlaceholder,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = Color.White.copy(alpha = 0.97f),
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Place,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(28.dp)
                )
            }
            Text(
                text = placeholder.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy
            )
            Text(
                text = placeholder.message,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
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
                            onAction(DriverHomeUiAction.RefreshLocation)
                    }
                }
            )
        }
    }
}

@Composable
private fun DriverFloatingTopBar(
    status: DriverHomeStatusCopy,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color.White.copy(alpha = 0.95f),
            shadowElevation = 5.dp
        ) {
            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                ToiWordmark(markSize = 26.dp)
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Surface(
            shape = CircleShape,
            color = Color.White.copy(alpha = 0.96f),
            shadowElevation = 5.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.RadioButtonChecked,
                    contentDescription = null,
                    tint = status.tint,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = status.chipLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = status.tint,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun DriverDashboardContent(
    uiState: DriverHomeUiState.Content,
    status: DriverHomeStatusCopy,
    onAction: (DriverHomeUiAction) -> Unit,
    onGrantLocationAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onNavigateToTrip: (String) -> Unit,
    onNavigateToOffer: () -> Unit,
    findRiderRequest: Int,
    onFindRiderRequestHandled: () -> Unit,
    onOpenOverview: () -> Unit,
    sheetState: ToiSheetState
) {
    val scrollState = rememberScrollState()

    var statusCardOffsetPx by remember { mutableIntStateOf(0) }

    // "Tìm khách" is a navigation-only focus request from the shell. It opens
    // the sheet and scrolls the existing GoOnline card into view; it never
    // changes dispatch state or starts tracking.
    LaunchedEffect(findRiderRequest, sheetState) {
        if (findRiderRequest > 0) {
            sheetState.expand()
            scrollState.animateScrollTo(statusCardOffsetPx)
            onFindRiderRequestHandled()
        }
    }

    Column(
        modifier = Modifier
            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.62f).dp)
            .verticalScroll(scrollState)
            .padding(top = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
                DriverFindRiderHeader(onOpenOverview = onOpenOverview)

                DriverSheetHeader(status = status)

                DriverGoOnlineCard(
                    uiState = uiState,
                    status = status,
                    onAction = onAction,
                    onGrantLocationAccess = onGrantLocationAccess,
                    onOpenAppSettings = onOpenAppSettings,
                    onOpenLocationSettings = onOpenLocationSettings,
                    modifier = Modifier.onGloballyPositioned { coordinates ->
                        statusCardOffsetPx = coordinates
                            .positionInParent()
                            .y
                            .roundToInt()
                            .coerceAtLeast(0)
                    }
                )

                uiState.errorMessage?.let { message ->
                    DriverNoticeCard(message = message)
                }

                uiState.driverState?.currentTripId?.let { tripId ->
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

                PrimaryButton(
                    text = "Làm mới trạng thái",
                    onClick = { onAction(DriverHomeUiAction.Refresh) }
                )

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
    modifier: Modifier = Modifier
) {
    val online = status.isOnline
    val blocker = uiState.goOnlineBlocker
    val titleColor = if (online) Color.White else ToiBrand.Navy
    val supportColor = if (online) {
        Color.White.copy(alpha = 0.72f)
    } else {
        ToiBrand.Muted
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = 10.dp, shape = RoundedCornerShape(24.dp), clip = false),
        shape = RoundedCornerShape(24.dp),
        color = if (online) ToiBrand.Navy else Color.White,
        border = if (online) null else BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .background(status.tint, CircleShape)
                )
                Text(
                    text = status.chipLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (online) ToiBrand.OnlineBright else status.tint,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 7.dp)
                )
            }
            Text(
                text = status.headline,
                style = MaterialTheme.typography.headlineSmall,
                color = titleColor,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = if (online) {
                    "Bạn đang sẵn sàng nhận chuyến mới."
                } else {
                    "Bật nhận chuyến khi bạn sẵn sàng."
                },
                style = MaterialTheme.typography.bodySmall,
                color = supportColor
            )

            if (uiState.driverState?.status == DriverStatus.AVAILABLE) {
                PrimaryButton(
                    text = if (uiState.isMutatingState) {
                        "Đang tắt nhận chuyến…"
                    } else {
                        "Tắt nhận chuyến"
                    },
                    onClick = { onAction(DriverHomeUiAction.GoOffline) },
                    enabled = uiState.canGoOffline,
                    isLoading = uiState.isMutatingState,
                    modifier = Modifier.padding(top = 6.dp)
                )
                if (!uiState.canGoOffline && !uiState.isMutatingState) {
                    Text(
                        text = "Không thể tắt nhận chuyến: ${goOfflineReason(uiState)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = supportColor
                    )
                }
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
                    text = goOnlineButtonLabel(uiState, blocker),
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
                    isLoading = blocker == GoOnlineBlocker.PROCESSING,
                    modifier = Modifier.padding(top = 6.dp)
                )
                if (blocker == GoOnlineBlocker.PROCESSING) {
                    Text(
                        text = "Đang lấy vị trí hiện tại và bật nhận chuyến…",
                        style = MaterialTheme.typography.bodySmall,
                        color = supportColor
                    )
                } else if (blocker != GoOnlineBlocker.NONE) {
                    Text(
                        text = "Không thể bật nhận chuyến: ${goOnlineReason(uiState)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = supportColor
                    )
                }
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
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = 10.dp, shape = RoundedCornerShape(24.dp), clip = false),
        shape = RoundedCornerShape(24.dp),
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
                text = tripId,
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
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Teal)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(ToiBrand.Teal, CircleShape),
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
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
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
                        tint = ToiBrand.Teal,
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
                    PrimaryButton(
                        text = "Cấp quyền vị trí",
                        onClick = onGrantLocationAccess
                    )
                }
                is PermissionState.PermanentlyDenied -> {
                    PrimaryButton(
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
                PrimaryButton(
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
    is TrackingState.RecoveryRequired -> "Theo dõi bị gián đoạn: ${trackingState.reason}"
    is TrackingState.Error -> "Lỗi theo dõi: ${trackingState.message}"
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

/** Collapsed dashboard height: handle plus the live status header. */
private val SHEET_PEEK_HEIGHT = 148.dp
