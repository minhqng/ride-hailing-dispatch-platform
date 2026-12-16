package dev.ridehailing.mobile.presentation.rider.home

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.ScheduledRide
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralAction
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralInk
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingInput
import dev.ridehailing.mobile.presentation.rider.booking.location.AndroidRiderDeviceLocationProvider
import dev.ridehailing.mobile.presentation.rider.booking.location.hasRiderLocationPermission
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiMapControls
import dev.ridehailing.mobile.presentation.toi.ToiSearchBar
import dev.ridehailing.mobile.presentation.toi.ToiServiceCard
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.rememberToiSheetState
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

/**
 * Rider Home: full-bleed real map with the TỚI floating controls and a white
 * service sheet. This is a presentation-only redesign of the production Home.
 *
 * Real-data rules:
 * - The map and pill use only the Rider's real device fix. Denied/unavailable
 *   location stays an explicit permission or retry state; no demo coordinate
 *   is substituted.
 * - Service cards show "Chọn" / "Tính giá sau" because Home has no destination
 *   or server quote. No fare, ETA, nearby driver or promo is invented.
 * - The only "recentered" claim comes from an explicit recenter that produced
 *   a real fix.
 *
 * Preserved behavior: lifecycle GPS refresh, permission/denial/retry entry,
 * canonical active-trip recovery, history, sign-out delegation and all existing
 * navigation callbacks. Canonical state refreshes automatically on entry and
 * every [RiderHomeRefreshInterval] while the screen is STARTED; the permanent
 * manual refresh button was removed and only the error retry remains.
 */
internal val RiderHomeRefreshInterval: Duration = 10.seconds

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
    /**
     * Accepted only because `riderNavGraph` supplies it. The sheet no longer
     * duplicates History ("Chuyến đi" is the single destination), so this screen
     * has nothing to forward it to; deleting the parameter would require a
     * navigation-graph edit, which is outside this screen's ownership.
     */
    onNavigateToHistory: () -> Unit = {},
    onNavigateToPromotions: () -> Unit = {},
    onNavigateToAccount: () -> Unit = {},
    onSessionEnded: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val locationState by viewModel.locationState.collectAsStateWithLifecycle()
    val scheduledState by viewModel.scheduledState.collectAsStateWithLifecycle()
    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val locationProvider = remember(context) {
        AndroidRiderDeviceLocationProvider(context.applicationContext)
    }
    val placeLabelProvider = remember { NominatimRiderHomePlaceLabelProvider() }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Re-read through the provider so a grant immediately produces a real
        // fix and a denial stays honest. No recursive permission launch.
        viewModel.onAction(RiderHomeUiAction.RecenterLocation)
    }

    // Attach the real adapters once, then read on every RESUMED entry. The
    // repeatOnLifecycle scope stops location work in the background and re-reads
    // on return without leaking a collector.
    LaunchedEffect(viewModel, locationProvider, placeLabelProvider, lifecycleOwner) {
        viewModel.attachDeviceLocationProvider(locationProvider)
        viewModel.attachPlaceLabelProvider(placeLabelProvider)
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.onAction(RiderHomeUiAction.RefreshLocation)
        }
    }

    // Canonical active-trip/home state is server-owned and has no push channel.
    // The loop runs immediately on entry/resume and every 10s while STARTED;
    // it pauses in the background and is disabled during sign-out so the old
    // account is never repainted.
    val content = uiState as? RiderHomeUiState.Content
    AutoRefreshEffect(
        interval = RiderHomeRefreshInterval,
        enabled = !sessionEnded && content?.isSigningOut != true,
        key = viewModel
    ) {
        viewModel.onAction(RiderHomeUiAction.AutoRefresh)
    }

    // Navigate only after the auth owner confirmed sign-out. A failed or
    // cancelled logout leaves this screen visible with an honest retry.
    LaunchedEffect(sessionEnded) {
        if (sessionEnded) onSessionEnded()
    }

    RiderHomeScreenContent(
        uiState = uiState,
        locationState = locationState,
        scheduledState = scheduledState,
        onAction = viewModel::onAction,
        onRequestLocationPermission = {
            if (hasRiderLocationPermission(context)) {
                viewModel.onAction(RiderHomeUiAction.RefreshLocation)
            } else {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        },
        onRetryLocation = { viewModel.onAction(RiderHomeUiAction.RefreshLocation) },
        onRecenterLocation = {
            if (hasRiderLocationPermission(context)) {
                viewModel.onAction(RiderHomeUiAction.RecenterLocation)
            } else {
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        },
        onNavigateToBooking = onNavigateToBooking,
        onNavigateToTrip = onNavigateToTrip,
        onNavigateToPromotions = onNavigateToPromotions,
        onNavigateToAccount = onNavigateToAccount,
        modifier = modifier
    )
}

@Composable
fun RiderHomeScreenContent(
    uiState: RiderHomeUiState,
    onAction: (RiderHomeUiAction) -> Unit,
    modifier: Modifier = Modifier,
    locationState: RiderHomeLocationState = RiderHomeLocationState.Idle,
    scheduledState: RiderHomeScheduledUiState = RiderHomeScheduledUiState(),
    onRequestLocationPermission: () -> Unit =
        { onAction(RiderHomeUiAction.RefreshLocation) },
    onRetryLocation: () -> Unit = { onAction(RiderHomeUiAction.RefreshLocation) },
    onRecenterLocation: () -> Unit = { onAction(RiderHomeUiAction.RecenterLocation) },
    onNavigateToBooking: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToPromotions: () -> Unit = {},
    onNavigateToAccount: () -> Unit = {}
) {
    MaterialTheme(colorScheme = ToiHomeColorScheme) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(ToiBrand.Sand)
        ) {
            when (uiState) {
                is RiderHomeUiState.Loading -> {
                    LoadingState(
                        message = "Đang tải trang chủ…",
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                    )
                }
                is RiderHomeUiState.Error -> {
                    ErrorState(
                        title = "Không thể tải trang chủ",
                        message = uiState.message,
                        retryText = "Thử lại",
                        onRetryClick = { onAction(RiderHomeUiAction.Refresh) },
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                    )
                }
                is RiderHomeUiState.Content -> {
                    ToiRiderHomeContent(
                        content = uiState,
                        locationState = locationState,
                        scheduledState = scheduledState,
                        onAction = onAction,
                        onRequestLocationPermission = onRequestLocationPermission,
                        onRetryLocation = onRetryLocation,
                        onRecenterLocation = onRecenterLocation,
                        onNavigateToBooking = onNavigateToBooking,
                        onNavigateToTrip = onNavigateToTrip,
                        onNavigateToPromotions = onNavigateToPromotions,
                        onNavigateToAccount = onNavigateToAccount
                    )
                }
            }
        }
    }
}

@Composable
private fun ToiRiderHomeContent(
    content: RiderHomeUiState.Content,
    locationState: RiderHomeLocationState,
    scheduledState: RiderHomeScheduledUiState,
    onAction: (RiderHomeUiAction) -> Unit,
    onRequestLocationPermission: () -> Unit,
    onRetryLocation: () -> Unit,
    onRecenterLocation: () -> Unit,
    onNavigateToBooking: () -> Unit,
    onNavigateToTrip: (String) -> Unit,
    onNavigateToPromotions: () -> Unit,
    onNavigateToAccount: () -> Unit
) {
    val point = (locationState as? RiderHomeLocationState.Available)?.point
    var recenterSignal by remember { mutableStateOf(0) }
    var sheetHeightPx by remember { mutableStateOf(0) }
    var showRecenteredChip by remember { mutableStateOf(false) }
    val homeSheetState = rememberToiSheetState()
    val density = LocalDensity.current
    val sheetHeight = with(density) { sheetHeightPx.toDp() }
    val recenterToken = (locationState as? RiderHomeLocationState.Available)
        ?.recenterToken
        ?: 0L

    LaunchedEffect(recenterToken) {
        showRecenteredChip = recenterToken > 0L
        if (recenterToken > 0L) {
            delay(3_200)
            showRecenteredChip = false
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val maxSheetContentHeight = (maxHeight * 0.60f).coerceIn(220.dp, 520.dp)
        Box(modifier = Modifier.fillMaxSize()) {
            RiderHomeMapHero(
                point = point,
                locationState = locationState,
                isMatching = content.isMatchingTrip,
                sheetHeight = sheetHeight,
                recenterSignal = recenterSignal
            )

            // Soft paper veil keeps the floating controls readable on the map.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(252.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.94f),
                                Color.White.copy(alpha = 0.58f),
                                Color.Transparent
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                ToiHomeTopBar(
                    locationText = riderHomeLocationText(locationState),
                    onLocationClick = onRecenterLocation,
                    onAvatarClick = onNavigateToAccount
                )
                Spacer(modifier = Modifier.height(12.dp))
                ToiSearchBar(
                    onClick = {
                        if (!content.isSigningOut) onNavigateToBooking()
                    }
                )
                if (showRecenteredChip) {
                    Spacer(modifier = Modifier.height(8.dp))
                    ToiInfoChip(
                        icon = Icons.Rounded.CheckCircle,
                        text = "Đã về vị trí hiện tại"
                    )
                }
            }

            // Data attribution is MapLibre's own ExpandingAttributionButton inside
            // RideMap (map/RideMap.kt:226-232), which reads the loaded style's
            // attribution metadata. A second hand-written credit row here would
            // duplicate that legally required control, so none is drawn.

            ToiMapControls(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    // Sits above the map's required attribution control, which
                    // remains the bottom-most bottom-end element.
                    .padding(end = 16.dp, bottom = sheetHeight + 52.dp),
                onRecenter = {
                    if (point != null) recenterSignal += 1
                    onRecenterLocation()
                }
            )

            ToiSheet(
                state = homeSheetState,
                peekHeight = 148.dp,
                maxHeight = maxSheetContentHeight,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    // Consumed to zero under ProductionRootScaffold; this
                    // keeps standalone/test hosts clear of the system nav bar.
                    .navigationBarsPadding()
                    .widthIn(max = 600.dp)
                    .onSizeChanged { sheetHeightPx = it.height },
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 18.dp),
                contentSpacing = 14.dp,
                // The body keeps its own scroll state so it can be scrolled
                // programmatically; nested vertical scrolling is not allowed.
                scrollableBody = false,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                // A neutral section header: the real booking
                                // entry is the search bar above, so this must not
                                // read as a second "where to?" affordance.
                                text = "Dịch vụ",
                                style = MaterialTheme.typography.titleLarge,
                                color = ToiBrand.Navy,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                // The tier row below is information only: the
                                // authoritative tier lives in Booking, so this
                                // line names where the choice actually happens
                                // instead of inviting a tap that does nothing.
                                text = "Chọn loại xe ở bước đặt xe.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Muted
                            )
                        }
                        Box(
                            modifier = Modifier
                                // The visual chip is ~28 dp tall; the tap target
                                // still has to be 48 dp.
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onNavigateToPromotions),
                            contentAlignment = Alignment.Center
                        ) {
                            ToiInfoChip(
                                icon = Icons.Rounded.LocalOffer,
                                text = "Ưu đãi"
                            )
                        }
                    }

                    if (content.isSigningOut) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Đang đăng xuất…",
                            style = MaterialTheme.typography.labelMedium,
                            color = BrandCoralInk,
                            fontWeight = FontWeight.Bold
                        )
                    } else if (!content.isCheckingActiveTrip && content.statusMessage != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = content.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    if (content.activeTripId != null) {
                        Spacer(modifier = Modifier.height(14.dp))
                        if (content.isCheckingActiveTrip) {
                            ToiCheckingTripCard(
                                tripId = content.activeTripId,
                                message = content.statusMessage
                                    ?: "Đang kết nối để kiểm tra chuyến đi…",
                                // The bounded reconciliation budget can leave
                                // this card holding the last confirmed state;
                                // the refresh affordance re-reads through the
                                // existing user Refresh path (no new polling).
                                onRefresh = { onAction(RiderHomeUiAction.Refresh) }
                            )
                        } else if (content.isMatchingTrip) {
                            ToiMatchingCard(
                                tripId = content.activeTripId,
                                state = content.activeTripState,
                                onOpenTrip = { onNavigateToTrip(content.activeTripId) }
                            )
                        } else {
                            ToiActiveTripCard(
                                tripId = content.activeTripId,
                                state = content.activeTripState,
                                onOpenTrip = { onNavigateToTrip(content.activeTripId) }
                            )
                        }
                    }

                    if (scheduledState.pendingRides.isNotEmpty() ||
                        scheduledState.errorMessage != null
                    ) {
                        Spacer(modifier = Modifier.height(14.dp))
                        ScheduledRidesCard(
                            state = scheduledState,
                            onCancel = { id ->
                                onAction(RiderHomeUiAction.CancelScheduledRide(id))
                            },
                            onRetry = { onAction(RiderHomeUiAction.RefreshScheduledRides) }
                        )
                    }

                    when (locationState) {
                        is RiderHomeLocationState.PermissionDenied -> {
                            Spacer(modifier = Modifier.height(12.dp))
                            RiderHomeLocationPrompt(
                                title = "Bật vị trí để xem bản đồ",
                                message = locationState.message,
                                actionText = "Cấp quyền vị trí",
                                onClick = onRequestLocationPermission
                            )
                        }
                        is RiderHomeLocationState.Unavailable -> {
                            Spacer(modifier = Modifier.height(12.dp))
                            RiderHomeLocationPrompt(
                                title = "Chưa có vị trí hiện tại",
                                message = locationState.message,
                                actionText = "Thử lại",
                                onClick = onRetryLocation
                            )
                        }
                        else -> Unit
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HomeServiceOptions.forEach { service ->
                            // Information only: no onClick, no selected ring.
                            // The Rider graph gives Booking its own tier state and
                            // this screen has no fare authority, so a tappable card
                            // here could only highlight a card while the quote stayed
                            // on Booking's own default. Tier names are the canonical
                            // RiderBookingInput values and no price is invented: the
                            // sheet states that the server prices at booking time.
                            ToiServiceCard(
                                icon = service.icon,
                                title = service.title,
                                price = "Tính giá sau",
                                eta = "",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // The "Ưu đãi" tab above is the single canonical destination,
                    // so the sheet carries no second promotion entry. History is
                    // the "Chuyến đi" tab and sign-out lives in "Tài khoản"; both
                    // stay one tab away instead of being duplicated in the sheet.
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun ToiHomeTopBar(
    locationText: String,
    onLocationClick: () -> Unit,
    onAvatarClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
    ) {
        Surface(
            modifier = Modifier.align(Alignment.CenterStart),
            color = Color.White.copy(alpha = 0.94f),
            shape = RoundedCornerShape(22.dp),
            shadowElevation = 6.dp
        ) {
            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                ToiWordmark(markSize = 28.dp)
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 100.dp)
                .clip(CircleShape)
                .clickable(onClick = onLocationClick),
            color = Color.White.copy(alpha = 0.94f),
            shape = CircleShape,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Place,
                    contentDescription = null,
                    tint = BrandCoralInk,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = locationText,
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Navy,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                // 48 dp product touch target (was 44 dp).
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onAvatarClick),
            shape = CircleShape,
            color = ToiBrand.Navy,
            shadowElevation = 4.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = "Tài khoản",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

/**
 * Full-bleed map. A real fix creates the MapLibre map seeded at that exact
 * point; without one a neutral paper surface states the truth and offers no
 * fake camera.
 */
@Composable
private fun RiderHomeMapHero(
    point: GeoPoint?,
    locationState: RiderHomeLocationState,
    isMatching: Boolean,
    sheetHeight: Dp,
    recenterSignal: Int,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(MapPaper, MapWarm)))
    ) {
        if (point != null) {
            RideMap(
                pickup = null,
                dropoff = null,
                onMapTap = {},
                currentLocation = point,
                contentDescription = "Bản đồ TỚI quanh vị trí hiện tại của bạn.",
                initialCenter = point,
                initialZoom = 15.4,
                recenterTarget = point,
                recenterSignal = recenterSignal,
                recenterZoom = 15.4,
                cameraBottomPadding = sheetHeight * 0.55f,
                attributionBottomPadding = sheetHeight + 8.dp,
                currentLocationColor = ToiBrand.Coral,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(
                        start = 34.dp,
                        end = 34.dp,
                        bottom = sheetHeight * 0.55f
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.9f),
                    shadowElevation = 2.dp
                ) {
                    Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = null,
                            tint = BrandCoralInk,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Text(
                    text = "Bản đồ quanh bạn",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ToiBrand.Navy
                )
                Text(
                    text = when (locationState) {
                        is RiderHomeLocationState.Locating -> "Đang lấy vị trí hiện tại…"
                        is RiderHomeLocationState.PermissionDenied ->
                            "Cần quyền vị trí để hiển thị bản đồ."
                        is RiderHomeLocationState.Unavailable ->
                            "Chưa lấy được vị trí hiện tại."
                        else -> "Đang chờ vị trí hiện tại…"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }

        // The matching pulse is state-driven and independent of location truth.
        if (isMatching) {
            MatchingRadar(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(bottom = sheetHeight * 0.55f)
            )
        }
    }
}

/** Three expanding rings plus a solid core; purely a matching indicator. */
@Composable
private fun MatchingRadar(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "homeMatchingRadar")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_800),
            repeatMode = RepeatMode.Restart
        ),
        label = "homeMatchingPulse"
    )
    Box(modifier = modifier.size(190.dp), contentAlignment = Alignment.Center) {
        repeat(3) { index ->
            val phase = (progress + index / 3f) % 1f
            Box(
                modifier = Modifier
                    .size((54 + phase * 130).dp)
                    .border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.primary.copy(
                            alpha = (1f - phase) * 0.55f
                        ),
                        shape = CircleShape
                    )
            )
        }
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(Color.White.copy(alpha = 0.94f), CircleShape)
                .padding(6.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape)
        )
    }
}

@Composable
private fun RiderHomeLocationPrompt(
    title: String,
    message: String,
    actionText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ToiBrand.Mint.copy(alpha = 0.55f)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(Color.White.copy(alpha = 0.9f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocationOn,
                        contentDescription = null,
                        tint = BrandCoralInk,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.padding(start = 10.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onClick),
                shape = RoundedCornerShape(12.dp),
                // White labelLarge text on the vivid coral is 3.10:1; the action
                // coral is 5.54:1.
                color = BrandCoralInk
            ) {
                Text(
                    text = actionText,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(vertical = 10.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

/**
 * Small server-backed card for PENDING scheduled rides. Every time/id comes
 * from `GET /rides/scheduled`; cancellation is the only action and failures
 * stay inline.
 */
@Composable
private fun ScheduledRidesCard(
    state: RiderHomeScheduledUiState,
    onCancel: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("rider_home_scheduled_card"),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Chuyến đã lên lịch",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy
            )
            state.pendingRides.forEach { ride ->
                ScheduledRideRow(
                    ride = ride,
                    isCancelling = state.cancellingRideId == ride.scheduledRideId,
                    onCancel = { onCancel(ride.scheduledRideId) }
                )
            }
            if (state.errorMessage != null) {
                Text(
                    text = state.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                SecondaryButton(
                    text = "Thử lại",
                    onClick = onRetry,
                    modifier = Modifier.testTag("rider_home_scheduled_retry")
                )
            }
        }
    }
}

@Composable
private fun ScheduledRideRow(
    ride: ScheduledRide,
    isCancelling: Boolean,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = scheduledRideTimeLabel(ride),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy
            )
            Text(
                text = scheduledRideStatusLabel(ride.status),
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
        TextButton(
            onClick = onCancel,
            enabled = !isCancelling,
            modifier = Modifier.testTag("rider_home_scheduled_cancel")
        ) {
            Text(if (isCancelling) "Đang huỷ…" else "Huỷ")
        }
    }
}

private val scheduledRideTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm · dd/MM").withZone(ZoneId.systemDefault())

private fun scheduledRideTimeLabel(ride: ScheduledRide): String =
    scheduledRideTimeFormatter.format(ride.scheduledAt)

private fun scheduledRideStatusLabel(status: String): String = when (status.uppercase()) {
    "PENDING" -> "Đã lên lịch"
    "DISPATCHED" -> "Đang điều phối"
    "CANCELLED" -> "Đã huỷ"
    else -> status
}

@Composable
private fun ToiActiveTripCard(
    tripId: String,
    state: String?,
    onOpenTrip: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = ToiBrand.Navy,
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(riderStatusDotColor(state), CircleShape)
                )
                Text(
                    text = "Chuyến đi đang diễn ra",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(start = 7.dp)
                )
            }
            Text(
                text = riderStatusLabel(state),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = "Mã chuyến",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.65f),
                modifier = Modifier.padding(top = 3.dp)
            )
            Text(
                text = tripId,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            PrimaryButton(
                text = "Xem chuyến đi",
                onClick = onOpenTrip,
                modifier = Modifier.padding(top = 7.dp)
            )
        }
    }
}

/**
 * Server-state-driven matching card. It never shows a driver count, ETA or
 * driver identity because the MATCHING snapshot owns none of those values.
 */
@Composable
private fun ToiMatchingCard(
    tripId: String,
    state: String?,
    onOpenTrip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "homeMatchingDots")
    val pulse by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "homeMatchingDotPulse"
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Đang tìm tài xế",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ToiBrand.Navy
                )
                Spacer(modifier = Modifier.width(6.dp))
                repeat(3) { index ->
                    val alpha = when (index) {
                        0 -> pulse
                        1 -> (pulse * 0.75f).coerceAtLeast(0.22f)
                        else -> (pulse * 0.5f).coerceAtLeast(0.18f)
                    }
                    Box(
                        modifier = Modifier
                            .padding(start = 3.dp)
                            .size(6.dp)
                            .background(ToiBrand.Coral.copy(alpha = alpha), CircleShape)
                    )
                }
            }
            val statusLabel = riderStatusLabel(state)
            if (statusLabel != "Đang tìm tài xế") {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
            Text(
                text = "Mã chuyến",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 3.dp)
            )
            Text(
                text = tripId,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy
            )
            PrimaryButton(
                text = "Xem chuyến đi",
                onClick = onOpenTrip,
                modifier = Modifier.padding(top = 7.dp)
            )
        }
    }
}

@Composable
private fun ToiCheckingTripCard(
    tripId: String,
    message: String,
    modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = ToiBrand.Sand,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = ToiBrand.Mint) {
                    Box(
                        modifier = Modifier.size(38.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MyLocation,
                            contentDescription = null,
                            tint = BrandCoralInk,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Text(
                    text = "Đang kết nối chuyến đi",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ToiBrand.Navy,
                    modifier = Modifier.padding(start = 10.dp)
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
            Text(
                text = "Mã chuyến",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 3.dp)
            )
            Text(
                text = tripId,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy
            )
            if (onRefresh != null) {
                SecondaryButton(
                    text = "Làm mới trạng thái chuyến",
                    onClick = onRefresh,
                    modifier = Modifier
                        .padding(top = 7.dp)
                        .testTag("rider_home_trip_refresh_button")
                )
            }
        }
    }
}

private data class HomeServiceOption(
    val tier: String,
    val title: String,
    val icon: ImageVector
)

private val HomeServiceOptions = listOf(
    HomeServiceOption(RiderBookingInput.MOTORBIKE, "Xe máy", Icons.Rounded.TwoWheeler),
    HomeServiceOption(RiderBookingInput.CAR, "Ô tô", Icons.Rounded.LocalTaxi),
    HomeServiceOption(RiderBookingInput.LARGE_CAR, "Xe lớn", Icons.Rounded.DirectionsCar)
)

/**
 * Orange/cream/navy TỚI home scheme. The production green is intentionally not
 * used here; this screen's active accent is the coral TỚI primary.
 */
private val ToiHomeColorScheme = LightColorScheme.copy(
    // Filled actions carry white label text, so the primary is the 5.54:1
    // action coral, not the 3.10:1 vivid brand coral.
    primary = BrandCoralAction,
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = ToiBrand.Navy,
    secondary = BrandCoralInk,
    onSecondary = Color.White,
    secondaryContainer = ToiBrand.Mint,
    onSecondaryContainer = ToiBrand.Navy,
    background = ToiBrand.Sand,
    onBackground = ToiBrand.Navy,
    surface = Color.White,
    onSurface = ToiBrand.Navy,
    surfaceVariant = Color(0xFFF1ECE4),
    onSurfaceVariant = Color(0xFF5B6069),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF4EFE8),
    surfaceContainerHigh = Color(0xFFEDE6DD),
    surfaceContainerHighest = Color(0xFFE6DED3),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line
)

private val MapPaper = Color(0xFFF5F1E8)
private val MapWarm = Color(0xFFEDE4D8)

private fun riderStatusLabel(state: String?): String = when (state?.uppercase()) {
    "MATCHING" -> "Đang tìm tài xế"
    "ASSIGNED" -> "Đã tìm thấy tài xế"
    "ACCEPTED" -> "Tài xế đã nhận chuyến"
    "READY", "READY_TO_START", "READY_TO_START_TRIP" -> "Sẵn sàng khởi hành"
    "IN_PROGRESS" -> "Đang di chuyển"
    "COMPLETED" -> "Đã hoàn thành"
    "CANCELLED" -> "Đã huỷ"
    "RECOVERING" -> "Đang khôi phục"
    "MATCH_FAILED" -> "Không tìm thấy tài xế"
    else -> state?.let { "Đang cập nhật ($it)" } ?: "Đang cập nhật"
}

private fun riderStatusStyle(state: String?): StatusStyle = when (state?.uppercase()) {
    "ACCEPTED", "READY", "READY_TO_START", "READY_TO_START_TRIP", "IN_PROGRESS", "COMPLETED" ->
        StatusStyle.SUCCESS
    "RECOVERING", "MATCH_FAILED" -> StatusStyle.WARNING
    "CANCELLED" -> StatusStyle.ERROR
    else -> StatusStyle.NEUTRAL
}

private fun riderStatusDotColor(state: String?): Color = when (riderStatusStyle(state)) {
    StatusStyle.SUCCESS -> ToiBrand.OnlineBright
    StatusStyle.WARNING -> ToiBrand.Amber
    StatusStyle.ERROR -> Color(0xFFFFB4AB)
    StatusStyle.NEUTRAL -> Color.White.copy(alpha = 0.7f)
}
