package dev.ridehailing.mobile.presentation.rider.activetrip

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverLocationSnapshot
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.presentation.chat.chatButtonLabel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.geocode.NominatimReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.displayText
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiTripBackButton
import dev.ridehailing.mobile.presentation.toi.dialToiHotline
import dev.ridehailing.mobile.presentation.toi.ToiTripContactPill
import dev.ridehailing.mobile.presentation.toi.ToiTripFormat
import dev.ridehailing.mobile.presentation.toi.ToiTripInfoNote
import dev.ridehailing.mobile.presentation.toi.ToiTripPaymentRow
import dev.ridehailing.mobile.presentation.toi.ToiTripProgressRail
import dev.ridehailing.mobile.presentation.toi.ToiTripRecenterButton
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.ToiTripStatusPill
import dev.ridehailing.mobile.presentation.toi.rememberToiSheetState
import dev.ridehailing.mobile.presentation.toi.ToiTripStops
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Rider active-trip screen.
 *
 * State authority is unchanged: every visual distinction is derived from the
 * canonical server Trip (plus the authenticated route/driver-location reads).
 * The redesign only changes composition — map band, live pill, white sheet,
 * four-step progress, stops, payment and actions — never the ViewModel,
 * navigation or lifecycle rules.
 *
 * Driver identity is rendered only from `GET /rides/{tripId}/driver-profile`.
 * A 404 hides the card, missing fields read "Đang cập nhật", and no phone,
 * plate or rating is ever invented.
 */

/** Canonical poll interval when the SSE channel is unavailable. */
internal val RiderActiveTripPollInterval: Duration = 5.seconds

/** Safety fallback only while a healthy SSE channel drives the trip state. */
internal val RiderActiveTripSseFallbackInterval: Duration = 15.seconds

/** One canonical loop, with the interval selected by SSE availability. */
internal fun riderActiveTripRefreshInterval(eventStreamActive: Boolean): Duration =
    if (eventStreamActive) RiderActiveTripSseFallbackInterval else RiderActiveTripPollInterval

@Composable
fun RiderActiveTripScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderActiveTripViewModel.Factory? = null,
    onNavigateToChat: (String) -> Unit = {},
    onNavigateBack: () -> Unit = {},
    onRebook: () -> Unit = {},
    onNavigateHome: () -> Unit = {},
    /** Server-confirmed COMPLETED Trip: the post-trip receipt/rating destination owns the screen. */
    onTripCompleted: (String) -> Unit = {},
    viewModel: RiderActiveTripViewModel =
        if (viewModelFactory != null) viewModel(factory = viewModelFactory) else viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val mapState by viewModel.mapState.collectAsStateWithLifecycle()
    val driverProfile by viewModel.driverProfile.collectAsStateWithLifecycle()
    val chatUnreadCount by viewModel.chatUnreadCount.collectAsStateWithLifecycle()
    val placeLabels by viewModel.placeLabels.collectAsStateWithLifecycle()
    val eventStreamActive by viewModel.eventStreamActive.collectAsStateWithLifecycle()
    val sandboxPayment by viewModel.sandboxPayment.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reverseGeocoder = remember { NominatimReverseGeocoder() }
    val lifecycleOwner = LocalLifecycleOwner.current

    // A canonical COMPLETED snapshot is the terminal handoff to the post-trip
    // receipt/rating destination. Only the server value triggers it; the active
    // trip screen never infers completion from a timer or a local action. The
    // host removes this destination from the back stack, so Back never re-opens
    // the finished active-trip sheet.
    val completedTripId = RiderActiveTripPresentation.completionTarget(uiState)
    LaunchedEffect(completedTripId) {
        if (!completedTripId.isNullOrBlank()) onTripCompleted(completedTripId)
    }

    LaunchedEffect(viewModel, reverseGeocoder) {
        viewModel.attachReverseGeocoder(reverseGeocoder)
    }

    // The checkout URL is an ordinary web page: the app only opens it, and
    // only while the screen is RESUMED. A missing browser is reported back to
    // the ViewModel as a typed failure so the session never hangs silently.
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.checkoutRequests.collect { url ->
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: ActivityNotFoundException) {
                    viewModel.onAction(RiderActiveTripUiAction.SandboxCheckoutUnavailable)
                }
            }
        }
    }
    // Sandbox status polling is strictly RESUMED-scoped: leaving the screen
    // (background or another activity such as the browser) cancels the ticker,
    // and returning starts it again. The ViewModel owns the 5-minute window and
    // this loop carries a hard tick cap so the 2s cadence can never run forever.
    val sandboxAwaiting = sandboxPayment is SandboxPaymentUiState.AwaitingPayment
    LaunchedEffect(lifecycleOwner, viewModel, sandboxAwaiting) {
        if (!sandboxAwaiting) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var ticks = 0
            while (isActive && ticks < SANDBOX_PAYMENT_MAX_POLLS) {
                viewModel.onAction(RiderActiveTripUiAction.PollSandboxPayment)
                ticks++
                delay(SANDBOX_PAYMENT_POLL_INTERVAL_MS)
            }
        }
    }
    // ON_STOP is the moment the Rider leaves for the browser (or any other
    // screen). The client-only sandbox observation is reset there so returning
    // can never leave a "Đang chờ thanh toán…" spinner behind; the canonical
    // Trip remains the payment authority.
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.onAction(RiderActiveTripUiAction.SandboxScreenStopped)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // One canonical loop per screen. A healthy SSE channel drives the trip, so
    // the poll is only a 15s safety fallback; without a stream the canonical
    // Trip is refreshed every 5s. The loop pauses below STARTED, and the
    // ViewModel's in-flight guards keep a slow read from overlapping the next.
    val terminal = uiState is RiderActiveTripUiState.Completed ||
        uiState is RiderActiveTripUiState.Cancelled ||
        uiState is RiderActiveTripUiState.MatchFailed
    val completedAwaitingCash = (uiState as? RiderActiveTripUiState.Completed)
        ?.let { RiderActiveTripPresentation.isCashAwaitingCollection(it.trip) } == true
    AutoRefreshEffect(
        interval = riderActiveTripRefreshInterval(eventStreamActive),
        enabled = !terminal || completedAwaitingCash,
        key = viewModel
    ) {
        viewModel.onAction(RiderActiveTripUiAction.Poll)
    }
    // Badge polling is lifecycle-bound and independent of the canonical loop.
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                viewModel.onAction(RiderActiveTripUiAction.PollChatUnread)
                delay(CHAT_UNREAD_POLL_INTERVAL_MS)
            }
        }
    }

    RiderActiveTripScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToChat = onNavigateToChat,
        onNavigateBack = onNavigateBack,
        onRebook = onRebook,
        onNavigateHome = onNavigateHome,
        chatUnreadCount = chatUnreadCount,
        mapState = mapState,
        driverProfile = driverProfile,
        placeLabels = placeLabels,
        sandboxPayment = sandboxPayment,
        onChatOpened = { viewModel.onAction(RiderActiveTripUiAction.ClearChatUnread) },
        modifier = modifier
    )
}

@Composable
fun RiderActiveTripScreenContent(
    uiState: RiderActiveTripUiState,
    onAction: (RiderActiveTripUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToChat: (String) -> Unit = {},
    chatUnreadCount: Int = 0,
    mapState: RiderActiveTripMapState = RiderActiveTripMapState(),
    onChatOpened: () -> Unit = {},
    driverProfile: DriverProfileUiState = DriverProfileUiState.Unknown,
    placeLabels: RiderActiveTripPlaceLabels = RiderActiveTripPlaceLabels(),
    sandboxPayment: SandboxPaymentUiState = SandboxPaymentUiState.Idle,
    onNavigateBack: () -> Unit = {},
    onRebook: () -> Unit = {},
    onNavigateHome: () -> Unit = {}
) {
    MaterialTheme(colorScheme = ToiActiveTripColorScheme) {
        AppScaffold(
            modifier = modifier,
            contentWindowInsets = WindowInsets(0)
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ToiBrand.Sand)
            ) {
                val activeInfo = uiState.activeTripInfoOrNull()
                // The sheet owns a continuous peek→content travel; the map band
                // keeps at least MIN_MAP_BAND and grows with weight(1f) while the
                // sheet is dragged down.
                val sheetMaxHeight = (maxHeight - MIN_MAP_BAND).coerceAtLeast(260.dp)
                val sheetState = rememberToiSheetState()
                var recenterSignal by remember(activeInfo?.tripId) { mutableIntStateOf(0) }

                Column(modifier = Modifier.fillMaxSize()) {
                    RiderTripMapBand(
                        info = activeInfo,
                        canonical = uiState.canonicalOrNull(),
                        mapState = mapState,
                        placeLabels = placeLabels,
                        recenterSignal = recenterSignal,
                        onRecenter = { recenterSignal++ },
                        onNavigateBack = onNavigateBack,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        ToiSheet(
                            state = sheetState,
                            peekHeight = SHEET_PEEK_HEIGHT,
                            maxHeight = sheetMaxHeight,
                            modifier = Modifier.widthIn(max = 600.dp),
                            // Narrowed so polling and observation banners never yank
                            // the sheet back to the top; only a different Trip does.
                            resetKey = activeInfo?.tripId,
                            // The screen owns its body scroll: the factual content
                            // scrolls, while the action area below is pinned so
                            // "Huỷ chuyến" cannot be pushed off-screen.
                            scrollableBody = false,
                            contentPadding = PaddingValues(
                                start = 20.dp,
                                end = 20.dp,
                                bottom = 18.dp
                            ),
                        ) {
                            val canonical = uiState.canonicalOrNull()
                            val showCanonicalSheet = uiState is RiderActiveTripUiState.Canonical ||
                                uiState is RiderActiveTripUiState.Refreshing ||
                                uiState is RiderActiveTripUiState.NetworkUnavailable
                            // Polling never resets the body scroll; only switching
                            // to a compact dialog/error surface rewinds it so the
                            // dialog title is never left off-screen.
                            val bodyScroll = rememberScrollState()
                            LaunchedEffect(showCanonicalSheet) {
                                if (!showCanonicalSheet) bodyScroll.scrollTo(0)
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // Only the canonical sheet owns a pinned action
                                    // area; short states keep their natural height.
                                    .then(
                                        if (showCanonicalSheet) {
                                            Modifier.weight(1f, fill = false)
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .then(
                                        if (showCanonicalSheet) {
                                            Modifier
                                        } else {
                                            Modifier.navigationBarsPadding()
                                        }
                                    )
                                    .verticalScroll(bodyScroll),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                when (uiState) {
                                    is RiderActiveTripUiState.CancelConflict -> {
                                        Text(
                                            text = "Chuyến đi đã thay đổi",
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = ToiBrand.Navy,
                                            modifier = Modifier.semantics { heading() }
                                        )
                                        Text(
                                            text = "Yêu cầu huỷ chưa được áp dụng. " +
                                                "Kiểm tra lại trạng thái chuyến.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ToiBrand.Muted
                                        )
                                        TripSummaryCard(
                                            canonical = uiState.lastKnown,
                                            placeLabels = placeLabels
                                        )
                                        RefreshButton(onAction = onAction)
                                    }
                                    is RiderActiveTripUiState.CancelConfirm -> {
                                        val dialogCopy =
                                            RiderActiveTripPresentation.cancelDialogCopy(uiState.lastKnown)
                                        Text(
                                            text = dialogCopy.title,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = ToiBrand.Navy,
                                            modifier = Modifier.semantics { heading() }
                                        )
                                        Text(
                                            text = dialogCopy.message,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ToiBrand.Muted
                                        )
                                        TripSummaryCard(
                                            canonical = uiState.lastKnown,
                                            placeLabels = placeLabels
                                        )
                                        PrimaryButton(
                                            text = "Xác nhận huỷ",
                                            onClick = {
                                                onAction(RiderActiveTripUiAction.ConfirmCancel)
                                            }
                                        )
                                        SecondaryButton(
                                            text = "Giữ chuyến",
                                            onClick = {
                                                onAction(RiderActiveTripUiAction.DismissCancel)
                                            }
                                        )
                                    }
                                    is RiderActiveTripUiState.Cancelling -> {
                                        CheckingStatusIndicator(
                                            statusText = "Đang kiểm tra yêu cầu huỷ.",
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        TripSummaryCard(
                                            canonical = uiState.lastKnown,
                                            placeLabels = placeLabels
                                        )
                                    }
                                    is RiderActiveTripUiState.Loading -> {
                                        LoadingState(
                                            message = "Đang tải chuyến đi hiện tại…",
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(160.dp)
                                        )
                                    }
                                    is RiderActiveTripUiState.UnknownOutcome -> {
                                        CheckingStatusIndicator(
                                            statusText = uiState.message,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        val lastKnown = uiState.lastKnown
                                        if (lastKnown != null) {
                                            TripSummaryCard(
                                                canonical = lastKnown,
                                                placeLabels = placeLabels
                                            )
                                        }
                                        RefreshButton(
                                            onAction = onAction,
                                            text = "Kiểm tra lại"
                                        )
                                    }
                                    is RiderActiveTripUiState.TripNotFound -> {
                                        EmptyState(
                                            title = "Không có chuyến đi nào",
                                            message = uiState.message,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(220.dp)
                                        )
                                    }
                                    is RiderActiveTripUiState.Unauthorized -> {
                                        ErrorState(
                                            title = "Phiên đã hết hạn",
                                            message = uiState.message,
                                            retryText = null,
                                            onRetryClick = null,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(220.dp)
                                        )
                                    }
                                    is RiderActiveTripUiState.Inconsistent -> {
                                        ErrorState(
                                            title = "Cần kiểm tra lại trạng thái chuyến",
                                            message = uiState.message,
                                            retryText = "Làm mới trạng thái",
                                            onRetryClick = {
                                                onAction(RiderActiveTripUiAction.Refresh)
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(240.dp)
                                        )
                                        val lastKnown = uiState.lastKnown
                                        if (lastKnown != null) {
                                            TripSummaryCard(
                                                canonical = lastKnown,
                                                placeLabels = placeLabels
                                            )
                                        }
                                    }
                                    is RiderActiveTripUiState.Canonical,
                                    is RiderActiveTripUiState.Refreshing,
                                    is RiderActiveTripUiState.NetworkUnavailable -> Unit
                                }

                                if (uiState is RiderActiveTripUiState.Refreshing) {
                                    CheckingStatusIndicator(
                                        statusText = "Đang làm mới trạng thái chuyến.",
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (uiState is RiderActiveTripUiState.NetworkUnavailable) {
                                    OfflineBanner(message = uiState.message)
                                    if (uiState.lastKnown == null) {
                                        Text(
                                            text = "Trạng thái chuyến chưa được xác nhận. " +
                                                "Thử lại sẽ không tạo chuyến mới.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = ToiBrand.Muted
                                        )
                                    }
                                }

                                // One composition path for every canonical snapshot:
                                // polling, Refreshing and offline readbacks reuse the same
                                // call site, so the ETA/profile cards and the sheet scroll
                                // are never re-created by a state update.
                                if (showCanonicalSheet && canonical != null) {
                                    CanonicalScrollContent(
                                        canonical = canonical,
                                        mapState = mapState,
                                        driverProfile = driverProfile,
                                        placeLabels = placeLabels,
                                        onNavigateToChat = onNavigateToChat,
                                        onChatOpened = onChatOpened,
                                    )
                                }
                            }

                            if (showCanonicalSheet && canonical != null) {
                                // Pinned action area: the Rider can always reach the
                                // primary actions without scrolling the facts.
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding(),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    CanonicalActions(
                                        canonical = canonical,
                                        placeLabels = placeLabels,
                                        driverProfile = driverProfile,
                                        chatUnreadCount = chatUnreadCount,
                                        sandboxPayment = sandboxPayment,
                                        onAction = onAction,
                                        onNavigateToChat = onNavigateToChat,
                                        onChatOpened = onChatOpened,
                                        onRebook = onRebook,
                                        onNavigateHome = onNavigateHome,
                                    )
                                }
                            }
                            if (uiState is RiderActiveTripUiState.NetworkUnavailable) {
                                RefreshButton(onAction = onAction, text = "Thử lại")
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Factual sheet body. Emitted inside the screen-owned scroll area, so its
 * composition identity is shared by every canonical snapshot and never reset
 * by a poll.
 */
@Composable
private fun ColumnScope.CanonicalScrollContent(
    canonical: RiderActiveTripUiState.Canonical,
    mapState: RiderActiveTripMapState,
    driverProfile: DriverProfileUiState,
    placeLabels: RiderActiveTripPlaceLabels,
    onNavigateToChat: (String) -> Unit,
    onChatOpened: () -> Unit,
) {
    val copy = RiderActiveTripPresentation.copy(canonical, placeLabels)
    if (isRefreshingFlag(canonical)) {
        CheckingStatusIndicator(
            statusText = "Đang làm mới trạng thái chuyến.",
            modifier = Modifier.fillMaxWidth()
        )
    }
    if (canonical is RiderActiveTripUiState.Matching) {
        MatchingHeadline(
            info = canonical.trip,
            headline = copy.headline,
            subtitle = copy.subtitle,
        )
    } else {
        RiderTripHeadline(headline = copy.headline, subtitle = copy.subtitle)
        RiderTripEtaCard(canonical = canonical, mapState = mapState)
        if (RiderActiveTripPresentation.profileEligible(canonical)) {
            when (driverProfile) {
                is DriverProfileUiState.Loaded -> DriverProfileCard(
                    profile = driverProfile.profile,
                    onChat = if (RiderActiveTripPresentation.canChat(canonical)) {
                        {
                            onChatOpened()
                            onNavigateToChat(canonical.trip.tripId)
                        }
                    } else {
                        null
                    }
                )
                DriverProfileUiState.Loading -> DriverProfileLoadingCard()
                DriverProfileUiState.Unknown,
                DriverProfileUiState.Unavailable,
                DriverProfileUiState.Failed -> Unit
            }
        } else if (RiderActiveTripPresentation.driverSearchCardVisible(canonical)) {
            // A reserved Driver has not accepted yet: no name, plate or
            // vehicle is rendered before that server fact.
            NeutralDriverSearchCard()
        }
    }

    if (canonical !is RiderActiveTripUiState.Cancelled &&
        canonical !is RiderActiveTripUiState.MatchFailed
    ) {
        ToiTripProgressRail(currentStep = copy.progressStep)
    }

    val pickupPin = canonical.pickupPinOrNull()
    if (pickupPin != null) {
        PickupPinCard(state = pickupPin)
    }

    RouteStatusLine(routeState = mapState.routeState)

    ToiTripStops(
        pickupValue = RiderActiveTripPresentation.pickupValue(canonical.trip, placeLabels),
        dropoffValue = RiderActiveTripPresentation.dropoffValue(canonical.trip, placeLabels),
        stopValues = canonical.trip.stops.mapIndexed { index, _ ->
            val fallback = if (canonical.trip.stops.size > 1) {
                "Điểm dừng ${index + 1}"
            } else {
                "Điểm dừng"
            }
            placeLabels.stops.getOrNull(index).displayText(fallback)
        },
    )

    ToiTripPaymentRow(
        methodLabel = RiderActiveTripPresentation.paymentLabel(canonical.trip),
        fareLabel = RiderActiveTripPresentation.fareLabel(canonical.trip),
    )

    RiderActiveTripPresentation.paymentStatusLine(canonical)?.let { line ->
        ToiTripInfoNote(text = line)
    }

    if (canonical is RiderActiveTripUiState.Recovering) {
        NoteCard(
            text = "Cùng chuyến đi, cùng giá cước — không cần đặt lại."
        )
    }

    if (canonical is RiderActiveTripUiState.Completed) {
        ToiTripInfoNote(
            text = "Chuyến đã kết thúc. Cảm ơn bạn đã đi cùng TỚI."
        )
    }
}

/**
 * Pinned action area of the sheet. It is a sibling of the scroll area, so no
 * amount of factual content can push "Huỷ chuyến" off-screen.
 */
@Composable
private fun ColumnScope.CanonicalActions(
    canonical: RiderActiveTripUiState.Canonical,
    placeLabels: RiderActiveTripPlaceLabels,
    driverProfile: DriverProfileUiState,
    chatUnreadCount: Int,
    sandboxPayment: SandboxPaymentUiState,
    onAction: (RiderActiveTripUiAction) -> Unit,
    onNavigateToChat: (String) -> Unit,
    onChatOpened: () -> Unit,
    onRebook: () -> Unit,
    onNavigateHome: () -> Unit,
) {
    // MATCH_FAILED retry keeps the previous journey by handing the canonical
    // points to the booking form instead of resetting it.
    if (canonical is RiderActiveTripUiState.MatchFailed) {
        val draft = RiderActiveTripPresentation.retryDraft(canonical, placeLabels)
        PrimaryButton(
            text = "Đặt lại",
            onClick = {
                RiderRebookHandoff.offer(draft)
                onRebook()
            },
            modifier = Modifier.fillMaxWidth()
        )
        SecondaryButton(
            text = "Về trang chủ",
            onClick = onNavigateHome
        )
    }

    if (RiderActiveTripPresentation.sandboxActionVisible(canonical, sandboxPayment)) {
        SecondaryButton(
            text = "Thanh toán online (Sandbox)",
            onClick = { onAction(RiderActiveTripUiAction.StartSandboxPayment) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("rider_sandbox_payment_button"),
        )
        Text(
            text = RiderActiveTripPresentation.SANDBOX_CAPTION,
            style = MaterialTheme.typography.labelSmall,
            color = ToiBrand.Muted,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .testTag("rider_sandbox_payment_caption"),
        )
    }
    if (sandboxPayment is SandboxPaymentUiState.Starting &&
        RiderActiveTripPresentation.sandboxObservationVisible(canonical, sandboxPayment)
    ) {
        SecondaryButton(
            text = "Đang mở cổng thanh toán…",
            onClick = {},
            enabled = false,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("rider_sandbox_payment_button"),
        )
    }
    if (sandboxPayment is SandboxPaymentUiState.AwaitingPayment &&
        RiderActiveTripPresentation.sandboxObservationVisible(canonical, sandboxPayment)
    ) {
        SandboxPendingChip()
    }
    RiderActiveTripPresentation.sandboxNotice(sandboxPayment)?.let { notice ->
        SandboxNoticeCard(notice)
    }

    if (RiderActiveTripPresentation.canChat(canonical) &&
        driverProfile !is DriverProfileUiState.Loaded
    ) {
        PrimaryButton(
            text = chatButtonLabel(chatUnreadCount),
            onClick = {
                onChatOpened()
                onNavigateToChat(canonical.trip.tripId)
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("rider_trip_chat_button")
        )
    }

    if (RiderActiveTripPresentation.canCancel(canonical)) {
        TextButton(
            onClick = { onAction(RiderActiveTripUiAction.RequestCancel) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .testTag("rider_trip_cancel_button")
        ) {
            Text(
                text = "Huỷ chuyến",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

/**
 * Sheet header: the existing factual copy with a tighter title rhythm and a
 * slightly larger subtitle gap. Presentational only — the strings, state
 * derivation and test tags above it are unchanged.
 */
@Composable
private fun RiderTripHeadline(
    headline: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = headline,
            style = MaterialTheme.typography.titleLarge,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.2).sp,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            lineHeight = 18.sp,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

/**
 * Rider-facing remaining-time line for the active trip.
 *
 * Visible only while the latest authenticated Driver location is present and
 * at most two minutes old. The pure [RiderTripEta] object owns the formula and
 * returns null for every missing/stale case, so no marker, ETA or distance is
 * ever fabricated. A 15s tick re-evaluates freshness without a new poll.
 *
 * Composition identity is tied to the Trip, never to a tick: the 15s clock is
 * remembered per `tripId`, and the last real fix for the current assignment is
 * kept across a transient 404. A single missing read therefore no longer
 * removes/re-creates the card (the "blink"); the estimator's own two-minute age
 * rule still hides a genuinely stale estimate.
 */
@Composable
private fun RiderTripEtaCard(
    canonical: RiderActiveTripUiState.Canonical,
    mapState: RiderActiveTripMapState,
    modifier: Modifier = Modifier,
) {
    val driverLocation = rememberRiderEtaLocation(
        tripId = canonical.trip.tripId,
        assignedDriverId = canonical.trip.assignedDriverId,
        matchingRound = canonical.trip.matchingRound,
        live = mapState.driverLocation,
    )
    val nowMillis = rememberRiderEtaNowMillis(canonical.trip.tripId)
    val estimate = RiderTripEta.estimate(
        state = canonical,
        driver = driverLocation,
        routePoints = mapState.routePoints,
        nowEpochMillis = nowMillis,
    )
    if (estimate != null) {
        // The distance line is held stable for the current minute bucket, so a
        // location tick can only change the minute value, never reflow the card
        // on every 5s poll.
        val stableDetail = remember(estimate.target, estimate.minutes, estimate.routeBased) {
            RiderTripEta.detail(estimate)
        }
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .testTag("rider_trip_eta"),
            shape = RoundedCornerShape(16.dp),
            color = ToiBrand.Mint,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(Color.White, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DirectionsCar,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.padding(start = 10.dp)) {
                    Text(
                        text = RiderTripEta.headline(estimate),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = ToiBrand.Navy,
                    )
                    Text(
                        text = stableDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberRiderEtaNowMillis(tripId: String): Long {
    // Keyed by the Trip, not by the location capture time: a fresh fix must not
    // restart (and visually re-create) the card's clock.
    var nowMillis by remember(tripId) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(tripId) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(RIDER_ETA_TICK_MILLIS)
        }
    }
    return nowMillis
}

/**
 * Keeps the last real Driver fix for the current Trip/assignment while the
 * live stream briefly reports none. Assignment identity is part of the key, so
 * a replacement Driver can never inherit the previous approach estimate.
 */
@Composable
private fun rememberRiderEtaLocation(
    tripId: String,
    assignedDriverId: String?,
    matchingRound: Int,
    live: DriverLocationSnapshot?,
): DriverLocationSnapshot? {
    val remembered = remember(tripId, assignedDriverId, matchingRound) { mutableStateOf(live) }
    LaunchedEffect(live) {
        if (live != null) remembered.value = live
    }
    return remembered.value
}

@Composable
private fun DriverProfileCard(
    profile: DriverProfileSnapshot,
    onChat: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val initials = ToiTripFormat.driverInitials(profile.displayName)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .background(ToiBrand.Mint, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (initials != null) {
                        Text(
                            text = initials,
                            color = ToiBrand.Teal,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = ToiBrand.Teal,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = ToiTripFormat.nameLabel(profile),
                            style = MaterialTheme.typography.titleMedium,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold,
                        )
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = ToiBrand.Amber,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .size(15.dp),
                        )
                        Text(
                            text = ToiTripFormat.ratingLabel(profile),
                            style = MaterialTheme.typography.labelSmall,
                            color = ToiBrand.Muted,
                            modifier = Modifier.padding(start = 3.dp),
                        )
                    }
                    Text(
                        text = ToiTripFormat.vehicleLabel(profile),
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                    Text(
                        text = ToiTripFormat.plateLabel(profile),
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ToiTripContactPill(
                    icon = Icons.Rounded.Phone,
                    text = "Gọi tổng đài TỚI",
                    enabled = true,
                    onClick = { dialToiHotline(context) },
                    modifier = Modifier.weight(1f),
                )
                ToiTripContactPill(
                    icon = Icons.Rounded.ChatBubble,
                    text = if (onChat != null) "Nhắn tin" else "Đã đóng trò chuyện",
                    enabled = onChat != null,
                    onClick = { onChat?.invoke() },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DriverProfileLoadingCard(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = ToiBrand.Sand,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = ToiBrand.Teal,
            )
            Text(
                text = "Đang tải thông tin tài xế…",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

@Composable
private fun NeutralDriverSearchCard(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("rider_trip_driver_searching"),
        shape = RoundedCornerShape(20.dp),
        color = ToiBrand.Sand,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.padding(start = 12.dp)) {
                Text(
                    text = "Đang tìm tài xế",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Tài xế đã được giữ chỗ và chưa xác nhận. " +
                        "Thông tin tài xế sẽ hiện khi tài xế nhận chuyến.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun MatchingHeadline(
    info: RiderActiveTripUiState.ActiveTripInfo,
    headline: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val elapsedSeconds = rememberMatchingElapsedSeconds(info)
    val stageHint = RiderActiveTripPresentation.matchingStageHint(
        matchingStage = info.matchingStage,
        matchingStatus = info.matchingStatus,
        matchingRound = info.matchingRound,
        elapsedSeconds = elapsedSeconds,
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Column(
                modifier = Modifier.padding(start = 12.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(
                    text = "Đã chờ",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                )
                Text(
                    text = RiderActiveTripPresentation.matchingElapsedLabel(elapsedSeconds),
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
        }
        if (stageHint != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = ToiBrand.Sand,
            ) {
                Text(
                    text = stageHint,
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * Real-clock elapsed seconds since the canonical Trip was created. The server
 * `createdAt` is authoritative when parseable; otherwise the first rendering
 * of this Trip starts the clock. The local tick only advances display text and
 * never mutates the Trip state.
 */
@Composable
private fun rememberMatchingElapsedSeconds(
    info: RiderActiveTripUiState.ActiveTripInfo,
): Long {
    val fallbackStartMillis = remember(info.tripId) { System.currentTimeMillis() }
    val serverStartMillis = remember(info.createdAt) {
        RiderActiveTripPresentation.matchingCreatedAtMillis(info.createdAt)
    }
    var nowMillis by remember(info.tripId) {
        mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(info.tripId) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(MATCHING_TIMER_TICK_MILLIS)
        }
    }
    val startMillis = serverStartMillis
        ?.coerceAtMost(nowMillis)
        ?: fallbackStartMillis.coerceAtMost(nowMillis)
    return ((nowMillis - startMillis) / 1_000L).coerceAtLeast(0L)
}

private const val MATCHING_TIMER_TICK_MILLIS = 1_000L

@Composable
private fun NoteCard(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ToiBrand.Mint,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Navy,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/** Sandbox status cadence; the screen gates it on Lifecycle.State.RESUMED. */
internal const val SANDBOX_PAYMENT_POLL_INTERVAL_MS = 2_000L

/**
 * Hard tick cap for one RESUMED stretch, matching the ViewModel's 5-minute
 * session window: the 2s cadence can never become an unbounded loop.
 */
internal const val SANDBOX_PAYMENT_MAX_POLLS = 150

@Composable
private fun SandboxPendingChip(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("rider_sandbox_payment_pending_chip"),
        shape = RoundedCornerShape(14.dp),
        color = ToiBrand.Mint,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = ToiBrand.Teal,
            )
            Text(
                text = "Đang chờ thanh toán…",
                style = MaterialTheme.typography.labelMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun SandboxNoticeCard(
    notice: RiderActiveTripPresentation.SandboxNotice,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("rider_sandbox_payment_result"),
        shape = RoundedCornerShape(16.dp),
        color = if (notice.isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            ToiBrand.Mint
        },
    ) {
        Text(
            text = notice.text,
            style = MaterialTheme.typography.bodySmall,
            color = if (notice.isError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                ToiBrand.Navy
            },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun RiderTripMapBand(
    info: RiderActiveTripUiState.ActiveTripInfo?,
    canonical: RiderActiveTripUiState.Canonical?,
    mapState: RiderActiveTripMapState,
    placeLabels: RiderActiveTripPlaceLabels,
    recenterSignal: Int,
    onRecenter: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pickup = info?.pickup
    val dropoff = info?.dropoff
    val copy = canonical?.let { RiderActiveTripPresentation.copy(it, placeLabels) }
    val center = when {
        pickup != null && dropoff != null -> GeoPoint(
            latitude = (pickup.latitude + dropoff.latitude) / 2.0,
            longitude = (pickup.longitude + dropoff.longitude) / 2.0,
        )
        pickup != null -> pickup
        else -> dropoff
    }
    val recenterTarget = mapState.driverLocation?.point ?: pickup ?: dropoff
    Box(
        modifier = modifier.background(ToiBrand.Sand)
    ) {
        if (pickup != null || dropoff != null) {
            RideMap(
                pickup = pickup,
                dropoff = dropoff,
                onMapTap = {},
                contentDescription = "Bản đồ điểm đón, điểm đến và lộ trình chuyến đi.",
                route = mapState.routePoints,
                driver = mapState.driverLocation?.point,
                initialCenter = center,
                initialZoom = if (pickup != null && dropoff != null) 12.6 else 14.5,
                recenterTarget = recenterTarget,
                recenterSignal = recenterSignal,
                recenterZoom = 15.0,
                attributionBottomPadding = 10.dp,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = "Chưa có vị trí",
                style = MaterialTheme.typography.bodyMedium,
                color = ToiBrand.Muted,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(124.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.88f),
                            Color.White.copy(alpha = 0.28f),
                            Color.Transparent,
                        )
                    )
                )
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            ToiTripBackButton(
                onClick = onNavigateBack,
                modifier = Modifier.align(Alignment.TopStart),
            )
            ToiTripStatusPill(
                status = copy?.headline ?: "Chuyến TỚI",
                detail = copy?.pillDetail ?: "Đang cập nhật vị trí",
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 52.dp),
            )
        }

        when (mapState.routeState) {
            RiderTripRouteState.Loading -> MapRouteChip(
                text = "Đang tải lộ trình…",
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = 14.dp),
            )
            RiderTripRouteState.Unavailable -> MapRouteChip(
                text = "Chưa tải được lộ trình — chỉ hiển thị điểm đón/đến.",
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = 14.dp),
            )
            RiderTripRouteState.Idle,
            RiderTripRouteState.Loaded -> Unit
        }

        ToiTripRecenterButton(
            onClick = onRecenter,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = 14.dp),
        )
    }
}

/**
 * Compact factual summary used only by the cancel/reconcile sheets. It never
 * exposes technical version/round fields.
 */
@Composable
private fun TripSummaryCard(
    canonical: RiderActiveTripUiState.Canonical,
    placeLabels: RiderActiveTripPlaceLabels = RiderActiveTripPlaceLabels(),
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Sand,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SummaryRow(
                label = "Giá cước",
                value = RiderActiveTripPresentation.fareLabel(canonical.trip)
            )
            SummaryRow(
                label = "Thanh toán",
                value = RiderActiveTripPresentation.paymentLabel(canonical.trip)
            )
            SummaryRow(
                label = "Điểm đón",
                value = RiderActiveTripPresentation.pickupValue(canonical.trip, placeLabels)
            )
            canonical.trip.stops.forEachIndexed { index, _ ->
                val fallback = if (canonical.trip.stops.size > 1) {
                    "Điểm dừng ${index + 1}"
                } else {
                    "Điểm dừng"
                }
                SummaryRow(
                    label = fallback,
                    value = placeLabels.stops.getOrNull(index).displayText(fallback)
                )
            }
            SummaryRow(
                label = "Điểm trả",
                value = RiderActiveTripPresentation.dropoffValue(canonical.trip, placeLabels)
            )
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ToiBrand.Muted,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1.6f),
        )
    }
}

@Composable
private fun RouteStatusLine(routeState: RiderTripRouteState) {
    val message = when (routeState) {
        RiderTripRouteState.Loading -> "Đang tải lộ trình thực tế…"
        RiderTripRouteState.Unavailable ->
            "Chưa tải được lộ trình. Bản đồ chỉ hiển thị điểm đón và điểm đến."
        RiderTripRouteState.Idle,
        RiderTripRouteState.Loaded -> null
    } ?: return
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = ToiBrand.Muted,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun MapRouteChip(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.94f),
        contentColor = ToiBrand.Navy,
        shadowElevation = 3.dp
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun PickupPinCard(
    state: PickupPinUiState,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        color = ToiBrand.Mint,
        contentColor = ToiBrand.Navy,
        border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.24f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(ToiBrand.Teal.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = "Mã PIN đón khách",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ToiBrand.Navy,
                    modifier = Modifier.padding(start = 10.dp)
                )
            }
            when (state) {
                is PickupPinUiState.Loading -> CheckingStatusIndicator(
                    statusText = "Đang tải mã PIN…",
                    modifier = Modifier.fillMaxWidth()
                )
                is PickupPinUiState.Unavailable -> {
                    Text(
                        text = "Chưa có mã PIN",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = ToiBrand.Navy
                    )
                    Text(
                        text = "TỚI sẽ tự cập nhật mã PIN. " +
                            "Chuyến đi của bạn vẫn đang hiện hành.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
                is PickupPinUiState.Pin -> {
                    Text(
                        text = formatPickupPin(state.pin),
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        color = ToiBrand.Navy,
                        modifier = Modifier.semantics {
                            contentDescription = pickupPinContentDescription(state.pin)
                        }
                    )
                    formatPickupPinExpiry(state.expiresAt)?.let { expiry ->
                        Text(
                            text = "Hết hạn lúc: $expiry",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted
                        )
                    }
                    Text(
                        text = "Chia sẻ mã PIN này với tài xế khi gặp.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }
        }
    }
}

private val PickupPinExpiryFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm · dd/MM/yyyy", Locale.forLanguageTag("vi-VN"))

/** Server ISO instant → local Vietnamese clock; null when unparseable. */
private fun formatPickupPinExpiry(raw: String): String? =
    runCatching {
        OffsetDateTime.parse(raw)
            .atZoneSameInstant(ZoneId.systemDefault())
            .format(PickupPinExpiryFormat)
    }.getOrNull()

private fun RiderActiveTripUiState.activeTripInfoOrNull(): RiderActiveTripUiState.ActiveTripInfo? =
    canonicalOrNull()?.trip

private fun RiderActiveTripUiState.canonicalOrNull(): RiderActiveTripUiState.Canonical? =
    when (this) {
        is RiderActiveTripUiState.CancelConflict -> lastKnown
        is RiderActiveTripUiState.CancelConfirm -> lastKnown
        is RiderActiveTripUiState.Cancelling -> lastKnown
        is RiderActiveTripUiState.Canonical -> this
        is RiderActiveTripUiState.Refreshing -> lastKnown
        is RiderActiveTripUiState.NetworkUnavailable -> lastKnown
        is RiderActiveTripUiState.UnknownOutcome -> lastKnown
        is RiderActiveTripUiState.Inconsistent -> lastKnown
        else -> null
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
private fun RefreshButton(
    onAction: (RiderActiveTripUiAction) -> Unit,
    text: String = "Làm mới trạng thái"
) {
    SecondaryButton(
        text = text,
        onClick = { onAction(RiderActiveTripUiAction.Refresh) },
        modifier = Modifier.fillMaxWidth()
    )
}

private val MapPaper = Color(0xFFF5F1E8)
private val MapSage = Color(0xFFE6EDE1)

private const val CHAT_UNREAD_POLL_INTERVAL_MS = 5_000L

/** Freshness re-evaluation cadence for the Driver-location ETA line. */
private const val RIDER_ETA_TICK_MILLIS = 15_000L

/**
 * Light-only TỚI active-trip scheme. Theme files are owned by the design-system
 * integrator, so the brand remap is scoped to this screen.
 */
private val ToiActiveTripColorScheme = LightColorScheme.copy(
    primary = ToiBrand.Teal,
    onPrimary = Color.White,
    primaryContainer = StatusSuccessContainer,
    onPrimaryContainer = OnStatusSuccessContainer,
    secondary = ToiBrand.Teal,
    onSecondary = Color.White,
    secondaryContainer = StatusSuccessContainer,
    onSecondaryContainer = OnStatusSuccessContainer,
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

/** Map height kept visible when the trip sheet is fully expanded. */
private val MIN_MAP_BAND = 190.dp

/** Collapsed sheet height: handle plus one readable status/headline row. */
private val SHEET_PEEK_HEIGHT = 132.dp
