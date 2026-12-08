package dev.ridehailing.mobile.presentation.driver.offer

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.geocode.NominatimReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.geocode.displayText
import dev.ridehailing.mobile.presentation.geocode.resolvePlaceLabel
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiTripBackButton
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Stable semantics identities for the three offer decisions.
 *
 * The card is a scrollable sheet whose action rows move with the notice above
 * them, so a coordinate-addressed tap cannot reliably distinguish Accept from
 * Reject. These tags are the addressable target for automation and cost no
 * visual or announcement change: every tagged control already publishes its
 * visible label as its accessible name, so no redundant contentDescription is
 * added on top of it.
 */
internal const val DRIVER_OFFER_ACCEPT_TAG = "driver_offer_accept_button"
internal const val DRIVER_OFFER_REJECT_TAG = "driver_offer_reject_button"
internal const val DRIVER_OFFER_EXPIRE_TAG = "driver_offer_expire_button"

/** Honest row copy while a real address is absent or still being resolved. */
private const val OFFER_ADDRESS_FALLBACK = "Đang cập nhật địa chỉ"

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
 * - Fare, distance, ETA and addresses render only from a real
 *   [DriverOfferTripDetails] projection. When the offer wire omits them the
 *   sheet shows explicit placeholders.
 *
 * Visual layer: old TỚI language (sand paper, navy ink, coral-orange action,
 * rounded cards, map-first offer sheet). Presentation only; ViewModel, state,
 * actions and navigation are untouched.
 */
@Composable
fun DriverOfferScreen(
    viewModel: DriverOfferViewModel,
    modifier: Modifier = Modifier,
    onNavigateBack: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val acceptState by viewModel.acceptState.collectAsStateWithLifecycle()
    val actionState by viewModel.actionState.collectAsStateWithLifecycle()

    // A detail destination must always be exitable. When the caller owns the
    // navigation callback we invoke it; otherwise fall back to the Activity /
    // NavHost back dispatcher so the visible control still works.
    val backDispatcher =
        LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val exit: () -> Unit = onNavigateBack ?: {
        backDispatcher?.onBackPressed()
    }

    DriverOfferScreenContent(
        uiState,
        viewModel::refresh,
        viewModel::retry,
        modifier,
        acceptState,
        viewModel::accept,
        viewModel::reconcileAccept,
        viewModel::retryPendingAccept,
        actionState,
        viewModel::reject,
        viewModel::expire,
        exit
    )

    // This destination is a *detail* view, never a discovery surface. The one
    // authoritative discovery loop lives in Driver Home, and Navigation Compose
    // moves Home's back-stack entry to CREATED while this destination owns the
    // foreground, which cancels Home's loop (AutoRefreshEffect ->
    // repeatOnLifecycle(STARTED)). Polling here as well would be a second loop;
    // polling here INSTEAD is what produced the observed dead zone. So when this
    // screen has no authoritative offer to show, or the offer it showed has
    // provably ended, it leaves: Home resumes STARTED, its loop restarts with an
    // immediate run, and Home navigates to the next offer on its own.
    val exitReason = offerExitReason(uiState, acceptState, actionState)
    LaunchedEffect(exitReason) {
        if (exitReason != null) exit()
    }

    // The displayed deadline is server metadata. Passing it only *requests*
    // expiry; the authority decides whether the offer actually expires. Once
    // the Trip belongs to this Driver there is nothing left to expire, so the
    // timer is withdrawn together with the Reject/Expire row.
    val deadline = if (DriverOfferExit.showsDecisionActions(acceptState)) {
        (actionState as? DriverOfferActionUiState.Available)
            ?.offer
            ?.let { serverDeadlineOnDeviceClock(it) }
    } else {
        null
    }
    LaunchedEffect(deadline) {
        if (deadline == null) return@LaunchedEffect
        val remaining = Duration.between(Instant.now(), deadline).toMillis()
        if (remaining > 0) delay(remaining)
        viewModel.expire()
    }
}

/**
 * The server's own window expressed on this device's clock.
 *
 * `expiresAt` and `serverTime` come from the same server reply, so their
 * difference is skew-free; only the anchor to "now" is local. When the reply
 * carried no `serverTime` the raw instant is used, which is a best-effort
 * display and refusal bound and never a grant.
 */
private fun serverDeadlineOnDeviceClock(offer: CurrentDriverOffer): Instant =
    offer.localDeadline()

/** Human local clock for the server-owned offer deadline. */
private val OfferLocalDeadlineFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm", Locale.forLanguageTag("vi-VN"))
        .withZone(ZoneId.systemDefault())

private fun formatOfferLocalDeadline(deadline: Instant): String =
    OfferLocalDeadlineFormat.format(deadline)

/**
 * Why this destination must hand the foreground back, or null to stay.
 *
 * This is the single answer to "who is discovering offers right now". It never
 * decides an offer outcome; every reason below is a value the server already
 * produced (or the explicit, user-visible Retry state), and it never asserts an
 * expiry or a rejection on its own.
 *
 * Staying is deliberate in five cases:
 * - a live offer the authority still confirms;
 * - [DriverOfferActionUiState.NotExpired] — the server still owns the window, so
 *   there is nothing to leave for and the Driver may still decide;
 * - [DriverOfferActionUiState.ServerUnavailable] / [DriverAcceptResult.Unknown] —
 *   an outcome is unresolved and the on-screen status check is the recovery path;
 * - [DriverAcceptResult.Acknowledged] — the server recorded the accept and the
 *   Trip has not confirmed yet, so the status check must stay reachable;
 * - [DriverAcceptResult.SessionChanged] / [DriverOfferActionUiState.SessionChanged]
 *   — the Driver must read the re-authentication instruction, not be bounced.
 */
internal fun offerExitReason(
    uiState: DriverOfferUiState,
    acceptState: DriverAcceptUiState,
    actionState: DriverOfferActionUiState
): String? {
    when (uiState) {
        // A query that succeeded and confirmed no current offer: nothing to show
        // here, and Home must be free to discover the next one.
        is DriverOfferUiState.NoCurrentOffer -> return "no-current-offer"
        // The authority declared the window closed.
        is DriverOfferUiState.ExpiredConflict -> return "offer-expired"
        // The query failed. Home's loop re-establishes truth; a dead error screen
        // here would strand the Driver.
        is DriverOfferUiState.Error -> return "offer-unavailable"
        is DriverOfferUiState.Loading,
        is DriverOfferUiState.Refreshing,
        is DriverOfferUiState.Accepting,
        is DriverOfferUiState.Rejecting,
        is DriverOfferUiState.OfferReady -> Unit
    }
    when (actionState) {
        DriverOfferActionUiState.Expired,
        DriverOfferActionUiState.AlreadyResolved,
        DriverOfferActionUiState.Stale,
        DriverOfferActionUiState.Rejected -> return "offer-terminal"
        is DriverOfferActionUiState.Available,
        DriverOfferActionUiState.Unavailable,
        DriverOfferActionUiState.Rejecting,
        DriverOfferActionUiState.Expiring,
        DriverOfferActionUiState.NotExpired,
        DriverOfferActionUiState.SessionChanged,
        DriverOfferActionUiState.ServerUnavailable -> Unit
    }
    when (val result = (acceptState as? DriverAcceptUiState.Outcome)?.result) {
        // The accepted reservation became this Driver's trip; the dashboard is
        // the correct destination and shows the active trip.
        is DriverAcceptResult.Confirmed -> return "accept-confirmed"
        // The offer this screen held is gone or was replaced: never keep an
        // obsolete identity on screen, and never let it be acted on again.
        DriverAcceptResult.ContextUnavailable,
        DriverAcceptResult.Conflict,
        DriverAcceptResult.Rejected -> return "offer-superseded"
        is DriverAcceptResult.Acknowledged,
        is DriverAcceptResult.Unknown,
        DriverAcceptResult.SessionChanged,
        DriverAcceptResult.NoPendingOperation,
        null -> Unit
    }
    return null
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
    onNavigateBack: () -> Unit = {},
) {
    BackHandler(onBack = onNavigateBack)
    MaterialTheme(colorScheme = ToiOfferColorScheme) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(ToiBrand.Sand)
                // Compose test tags are private to the semantics tree by
                // default, so `uiautomator`/accessibility tooling sees nothing to
                // address. Publishing them as resource ids makes the decision
                // controls genuinely addressable instead of reachable only by
                // screen coordinates — a coordinate tap is what rejected a real
                // reservation in the previous device run.
                .semantics { testTagsAsResourceId = true }
        ) {
            when (val state = uiState) {
                is DriverOfferUiState.Loading -> OfferStandaloneState(
                    onNavigateBack = onNavigateBack
                ) {
                    LoadingState(message = "Đang tải ưu đãi mới…")
                }
                is DriverOfferUiState.OfferReady -> {
                    // The countdown ticks the server's own window on this
                    // device's clock; it never extends or invents a deadline.
                    // After acceptance the window is no longer actionable.
                    val deadline = if (DriverOfferExit.showsDecisionActions(acceptState)) {
                        (actionState as? DriverOfferActionUiState.Available)
                            ?.offer
                            ?.let { serverDeadlineOnDeviceClock(it) }
                    } else {
                        null
                    }
                    OfferReadyContent(
                        tripId = state.offer.tripId,
                        details = state.details,
                        deadline = deadline,
                        acceptState = acceptState,
                        onAccept = onAccept,
                        onReconcile = onReconcile,
                        onRetryPending = onRetryPending,
                        actionState = actionState,
                        onReject = onReject,
                        onExpire = onExpire,
                        onRefresh = onRefresh,
                        onNavigateBack = onNavigateBack
                    )
                }
                is DriverOfferUiState.NoCurrentOffer -> OfferStandaloneState(
                    onNavigateBack = onNavigateBack
                ) {
                    EmptyState(
                        title = "Không có chuyến mới",
                        message = "Điều phối chưa có chuyến nào cho bạn.",
                        actionText = "Làm mới",
                        onActionClick = onRefresh
                    )
                }
                is DriverOfferUiState.Refreshing -> OfferStandaloneState(
                    onNavigateBack = onNavigateBack
                ) {
                    LoadingState(message = "Đang làm mới ưu đãi…")
                }
                is DriverOfferUiState.Error -> OfferStandaloneState(
                    onNavigateBack = onNavigateBack
                ) {
                    ErrorState(
                        title = "Không thể tải ưu đãi",
                        message = state.message,
                        retryText = "Thử lại",
                        onRetryClick = onRetry
                    )
                }
                is DriverOfferUiState.ExpiredConflict -> OfferStandaloneState(
                    onNavigateBack = onNavigateBack,
                    testTag = "driver_offer_expired_state"
                ) {
                    // The server itself answered EXPIRED. The dead trip is gone
                    // from the sheet; this screen keeps watching so the next
                    // offer replaces it without an app restart.
                    EmptyState(
                        title = "Ưu đãi đã hết hạn",
                        message = "Máy chủ đã đóng ưu đãi này. Chuyến mới sẽ hiện ngay khi điều phối gửi.",
                        actionText = "Làm mới",
                        onActionClick = onRefresh
                    )
                }
                is DriverOfferUiState.Accepting,
                is DriverOfferUiState.Rejecting -> {
                    // Query slice never emits lifecycle states; fail closed if observed.
                    OfferStandaloneState(onNavigateBack = onNavigateBack) {
                        ErrorState(
                            title = "Trạng thái ưu đãi không khả dụng",
                            message = "Làm mới để tải lại ưu đãi hiện tại.",
                            retryText = "Làm mới",
                            onRetryClick = onRefresh
                        )
                    }
                }
            }
        }
    }
}

/* ---------------------------------------------------------------- Offer ready */

@Composable
private fun OfferReadyContent(
    tripId: String,
    details: DriverOfferTripDetails?,
    deadline: Instant?,
    acceptState: DriverAcceptUiState,
    onAccept: () -> Unit,
    onReconcile: () -> Unit,
    onRetryPending: () -> Unit,
    actionState: DriverOfferActionUiState,
    onReject: () -> Unit,
    onExpire: () -> Unit,
    onRefresh: () -> Unit,
    onNavigateBack: () -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        OfferMapBackground(
            details = details,
            modifier = Modifier
                .fillMaxSize()
                .background(ToiBrand.Sand)
        )

        // Keeps the white top pills readable over map tiles.
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(168.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.92f),
                            Color.White.copy(alpha = 0.40f),
                            Color.Transparent
                        )
                    )
                )
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OfferBackButton(onNavigateBack)
            Spacer(modifier = Modifier.width(8.dp))
            OfferBrandPill()
            Spacer(modifier = Modifier.weight(1f))
            OfferCountdownPill(deadline)
        }

        OfferSheet(
            tripId = tripId,
            details = details,
            acceptState = acceptState,
            onAccept = onAccept,
            onReconcile = onReconcile,
            onRetryPending = onRetryPending,
            actionState = actionState,
            onReject = onReject,
            onExpire = onExpire,
            onRefresh = onRefresh,
            onNavigateBack = onNavigateBack,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(max = maxHeight * 0.72f)
        )
    }
}

@Composable
private fun OfferBackButton(onClick: () -> Unit) {
    ToiTripBackButton(
        onClick = onClick,
        modifier = Modifier
            .testTag("driver_offer_back_button")
            .semantics { contentDescription = DriverOfferExit.BACK_DESCRIPTION }
    )
}

@Composable
private fun OfferBrandPill() {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.96f),
        shadowElevation = 6.dp
    ) {
        Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            ToiWordmark(markSize = 24.dp)
        }
    }
}

@Composable
private fun OfferCountdownPill(deadline: Instant?) {
    val remainingSeconds = rememberRemainingSeconds(deadline)
    val live = deadline != null && remainingSeconds > 0
    val urgent = live && remainingSeconds <= 10
    val accent = when {
        // Not-live is still a text colour: White at 42% over this pill's Navy
        // #0E1220 renders #73767E and measured 4.06:1 under strict ATF. 62% is
        // the pill's own secondary-text alpha; it renders #A3A5AA, 7.57:1, so
        // the alpha was the defect, not the token.
        !live -> Color.White.copy(alpha = 0.62f)
        urgent -> ToiBrand.TealBright
        else -> ToiBrand.Amber
    }
    val label = when {
        deadline == null -> "Chờ hạn máy chủ"
        remainingSeconds == 0L -> "Đã tới hạn"
        else -> "Còn ${formatOfferCountdown(remainingSeconds)}"
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = ToiBrand.Navy,
        shadowElevation = 10.dp
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, top = 7.dp, end = 14.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .background(accent.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(modifier = Modifier.padding(start = 8.dp)) {
                Text(
                    text = "Chuyến mới",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.62f),
                    fontWeight = FontWeight.Medium
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontSize = 14.sp,
                        color = accent,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1
                    )
                    if (live) {
                        Spacer(modifier = Modifier.width(6.dp))
                        PulsingDot(color = accent)
                    }
                }
            }
        }
    }
}

@Composable
private fun PulsingDot(color: Color) {
    val transition = rememberInfiniteTransition(label = "offerLiveDot")
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 820),
            repeatMode = RepeatMode.Reverse
        ),
        label = "offerLiveDotAlpha"
    )
    Box(
        modifier = Modifier
            .size(6.dp)
            .background(color.copy(alpha = alpha), CircleShape)
    )
}

/* ---------------------------------------------------------------- Map surface */

@Composable
private fun OfferMapBackground(
    details: DriverOfferTripDetails?,
    modifier: Modifier = Modifier
) {
    val pickup = details?.pickup
    val dropoff = details?.dropoff
    val route = details?.route.orEmpty()

    if (pickup != null || dropoff != null || route.size >= 2) {
        RideMap(
            pickup = pickup,
            dropoff = dropoff,
            onMapTap = {},
            modifier = modifier,
            contentDescription = "Bản đồ ưu đãi chuyến mới",
            route = route,
            initialCenter = pickup ?: dropoff,
            initialZoom = 14.6
        )
    } else {
        OfferMapPlaceholder(modifier = modifier)
    }
}

/**
 * Decorative sand map when the server has not supplied coordinates. It draws
 * only abstract blocks/roads, never a route or a pin that could be mistaken for
 * the real trip.
 */
@Composable
private fun OfferMapPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFFF1EAE1), ToiBrand.Sand)
                )
            )
            .semantics {
                contentDescription = "Bản đồ ưu đãi; máy chủ chưa gửi vị trí đón và trả"
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val width = size.width
            val height = size.height

            // Pale river band.
            drawLine(
                color = Color(0xFFDCEBE5).copy(alpha = 0.9f),
                start = Offset(width * 0.72f, -20f),
                end = Offset(width * 0.54f, height * 0.62f),
                strokeWidth = width * 0.16f,
                cap = StrokeCap.Round
            )

            // City blocks.
            drawRoundRect(
                color = Color.White.copy(alpha = 0.52f),
                topLeft = Offset(width * 0.05f, height * 0.08f),
                size = Size(width * 0.32f, height * 0.14f),
                cornerRadius = CornerRadius(22f, 22f)
            )
            drawRoundRect(
                color = Color.White.copy(alpha = 0.44f),
                topLeft = Offset(width * 0.60f, height * 0.05f),
                size = Size(width * 0.30f, height * 0.16f),
                cornerRadius = CornerRadius(26f, 26f)
            )
            drawRoundRect(
                color = Color(0xFFE7EFE3).copy(alpha = 0.82f),
                topLeft = Offset(width * 0.08f, height * 0.30f),
                size = Size(width * 0.26f, height * 0.13f),
                cornerRadius = CornerRadius(30f, 30f)
            )
            drawRoundRect(
                color = Color.White.copy(alpha = 0.48f),
                topLeft = Offset(width * 0.42f, height * 0.27f),
                size = Size(width * 0.30f, height * 0.12f),
                cornerRadius = CornerRadius(20f, 20f)
            )
            drawRoundRect(
                color = Color.White.copy(alpha = 0.42f),
                topLeft = Offset(width * 0.16f, height * 0.50f),
                size = Size(width * 0.32f, height * 0.11f),
                cornerRadius = CornerRadius(24f, 24f)
            )

            // Roads.
            drawLine(
                color = Color.White.copy(alpha = 0.88f),
                start = Offset(-20f, height * 0.24f),
                end = Offset(width + 20f, height * 0.18f),
                strokeWidth = 24f,
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color.White.copy(alpha = 0.84f),
                start = Offset(width * 0.36f, -20f),
                end = Offset(width * 0.47f, height * 0.70f),
                strokeWidth = 20f,
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color.White.copy(alpha = 0.70f),
                start = Offset(-20f, height * 0.46f),
                end = Offset(width + 20f, height * 0.42f),
                strokeWidth = 12f,
                cap = StrokeCap.Round
            )
        }

        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 116.dp, start = 24.dp, end = 24.dp),
            shape = RoundedCornerShape(20.dp),
            color = Color.White.copy(alpha = 0.94f),
            shadowElevation = 5.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .background(ToiBrand.Mint, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Place,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Column(modifier = Modifier.padding(start = 8.dp)) {
                    Text(
                        text = "Lộ trình chuyến mới",
                        style = MaterialTheme.typography.labelLarge,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Chưa có vị trí từ máy chủ",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted
                    )
                }
            }
        }
    }
}

/* ---------------------------------------------------------------- Bottom sheet */

@Composable
private fun OfferSheet(
    tripId: String,
    details: DriverOfferTripDetails?,
    acceptState: DriverAcceptUiState,
    onAccept: () -> Unit,
    onReconcile: () -> Unit,
    onRetryPending: () -> Unit,
    actionState: DriverOfferActionUiState,
    onReject: () -> Unit,
    onExpire: () -> Unit,
    onRefresh: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Centered ≤600dp column keeps the sheet readable on tablets while the
    // map stays full-bleed behind it.
    // A live offer is a decision surface with a server deadline: collapsing it
    // would hide Accept/Reject and the countdown, so it keeps one stable,
    // scrollable height and exposes no inert drag affordance.
    val scrollState = rememberScrollState()

    // The canonical Trip snapshot carries coordinates, not address strings
    // (the domain mapper drops GeoDto.label), so resolve the real addresses the
    // same way the rider active-trip screen does. The server label wins when it
    // exists; otherwise the rows show an honest placeholder, never a blank.
    val reverseGeocoder = remember { NominatimReverseGeocoder() }
    var pickupLabelState by remember(details?.pickup) {
        mutableStateOf<PlaceLabelUiState>(PlaceLabelUiState.Unavailable)
    }
    var dropoffLabelState by remember(details?.dropoff) {
        mutableStateOf<PlaceLabelUiState>(PlaceLabelUiState.Unavailable)
    }
    LaunchedEffect(details?.pickup, details?.dropoff) {
        val pickupPoint = details?.pickup
        val dropoffPoint = details?.dropoff
        pickupLabelState = if (pickupPoint == null) {
            PlaceLabelUiState.Unavailable
        } else {
            PlaceLabelUiState.Loading
        }
        dropoffLabelState = if (dropoffPoint == null) {
            PlaceLabelUiState.Unavailable
        } else {
            PlaceLabelUiState.Loading
        }
        // Sequential on purpose: the public geocoder is rate-limited, and the
        // rider active-trip screen resolves its endpoints one at a time too.
        if (pickupPoint != null) {
            pickupLabelState = resolvePlaceLabel(reverseGeocoder, pickupPoint)
        }
        if (dropoffPoint != null) {
            dropoffLabelState = resolvePlaceLabel(reverseGeocoder, dropoffPoint)
        }
    }
    val pickupText = details?.pickupLabel?.takeIf { it.isNotBlank() }
        ?: pickupLabelState.displayText(OFFER_ADDRESS_FALLBACK)
    val dropoffText = details?.dropoffLabel?.takeIf { it.isNotBlank() }
        ?: dropoffLabelState.displayText(OFFER_ADDRESS_FALLBACK)

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = Color.White,
            shadowElevation = 28.dp
        ) {
            Column(modifier = Modifier.navigationBarsPadding()) {
                Column(
                    modifier = Modifier
                        .verticalScroll(scrollState)
                        .padding(horizontal = 20.dp)
                        .padding(top = 18.dp, bottom = 18.dp)
                ) {
                    OfferSheetHeader(tripId = tripId, onRefresh = onRefresh)
                    Spacer(modifier = Modifier.height(14.dp))
                    OfferFareBlock(details = details)
                    Spacer(modifier = Modifier.height(14.dp))
                    OfferRouteCard(
                        pickupLabel = pickupText,
                        dropoffLabel = dropoffText
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    DriverAcceptStatus(
                        state = acceptState,
                        onAccept = onAccept,
                        onReconcile = onReconcile,
                        onRetryPending = onRetryPending,
                        onNavigateBack = onNavigateBack,
                        actionBusy = actionState is DriverOfferActionUiState.Rejecting ||
                            actionState is DriverOfferActionUiState.Expiring
                    )
                    if (DriverOfferExit.showsDecisionActions(acceptState)) {
                        Spacer(modifier = Modifier.height(14.dp))
                        DriverOfferActionStatus(
                            state = actionState,
                            onReject = onReject,
                            onExpire = onExpire,
                            acceptBusy = acceptState is DriverAcceptUiState.Submitting ||
                                acceptState is DriverAcceptUiState.Checking
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun OfferSheetHeader(
    tripId: String,
    onRefresh: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Chuyến mới",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.4).sp
            )
            Text(
                text = "Ưu đãi hiện tại từ điều phối",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
            Text(
                text = "Mã chuyến ${shortTripReference(tripId)}",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        // 42dp visual, 48dp reserved touch target (see ToiTripBackButton).
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(onClick = onRefresh),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier.size(42.dp),
                shape = CircleShape,
                color = ToiBrand.Sand
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Làm mới ưu đãi",
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OfferFareBlock(details: DriverOfferTripDetails?) {
    val fareText = details?.let { detail ->
        val amount = detail.fareAmountMinor
        val currency = detail.fareCurrency
        if (amount != null && !currency.isNullOrBlank()) {
            formatOfferFare(amount, currency)
        } else {
            null
        }
    }
    // Distance/ETA are rendered only when the server published a real value;
    // a permanent "—" placeholder reads as broken data, so the chip is simply
    // omitted. Nothing is fabricated.
    val distanceText = details?.distanceMeters
        ?.takeIf { it.isFinite() && it > 0.0 }
        ?.let { "Cách ${formatOfferDistance(it)}" }
    val etaText = details?.etaSeconds
        ?.takeIf { it > 0 }
        ?.let(::formatOfferEta)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                // The big number is the rider's payable, never the driver's
                // income; the caption matches the completed-trip summary.
                text = "Cước hành khách",
                style = MaterialTheme.typography.labelMedium,
                color = ToiBrand.Muted
            )
            Text(
                text = fareText ?: "—",
                style = MaterialTheme.typography.displaySmall,
                fontSize = 34.sp,
                lineHeight = 38.sp,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (fareText == null) {
                Text(
                    text = "Máy chủ chưa gửi giá cước",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
            }
            Text(
                text = "Xem thu nhập ước tính sau thuế và hoa hồng trong tab Thu nhập.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
        ) {
            if (distanceText != null) {
                OfferInfoChip(icon = Icons.Rounded.DirectionsCar, text = distanceText)
            }
            if (etaText != null) {
                OfferInfoChip(icon = Icons.Rounded.Schedule, text = etaText)
            }
        }
    }
}

@Composable
private fun OfferInfoChip(
    icon: ImageVector,
    text: String
) {
    Surface(
        shape = CircleShape,
        color = ToiBrand.Sand
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Navy,
                modifier = Modifier.padding(start = 4.dp),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun OfferRouteCard(
    pickupLabel: String,
    dropoffLabel: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = ToiBrand.Sand
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        ) {
            OfferStopRow(
                icon = Icons.Rounded.MyLocation,
                title = "Điểm đón",
                value = pickupLabel,
                iconBackground = ToiBrand.Mint,
                iconTint = ToiBrand.Teal
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 46.dp)
                    .height(1.dp)
                    .background(ToiBrand.Line)
            )
            OfferStopRow(
                icon = Icons.Rounded.Place,
                title = "Điểm trả",
                value = dropoffLabel,
                iconBackground = Color.White,
                iconTint = ToiBrand.Navy
            )
        }
    }
}

@Composable
private fun OfferStopRow(
    icon: ImageVector,
    title: String,
    value: String,
    iconBackground: Color,
    iconTint: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(iconBackground, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                fontWeight = FontWeight.Bold
            )
            // The caller supplies either the server label, the real
            // reverse-geocoded address, or the explicit "updating" placeholder;
            // the row is never allowed to collapse to an icon-only blank.
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Navy,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/* ---------------------------------------------------------------- Actions */

@Composable
private fun DriverAcceptStatus(
    state: DriverAcceptUiState,
    onAccept: () -> Unit,
    onReconcile: () -> Unit,
    onRetryPending: () -> Unit,
    onNavigateBack: () -> Unit,
    /** True while a Reject/Expire command owns the offer; Accept must not race it. */
    actionBusy: Boolean = false
) {
    when (state) {
        DriverAcceptUiState.Unavailable -> OfferNoticeCard(
            message = "Cần xác nhận chuyến hiện tại và phiên đăng nhập trước khi nhận.",
            accent = ToiBrand.Muted
        )
        is DriverAcceptUiState.Ready -> OfferAcceptButton(
            text = "Nhận chuyến",
            onClick = onAccept,
            enabled = !actionBusy,
            modifier = Modifier
                .testTag(DRIVER_OFFER_ACCEPT_TAG)
                // Published as an accessibility resource id by the screen root,
                // and mirrored as an explicit description so an accessibility
                // driver can address Accept by name alone. The string is the
                // control's own visible label, so the announcement is unchanged.
                .semantics { contentDescription = "Nhận chuyến" }
        )
        DriverAcceptUiState.Submitting -> OfferAcceptButton(
            text = "Đang nhận chuyến…",
            onClick = {},
            enabled = false,
            loading = true
        )
        DriverAcceptUiState.Checking -> OfferNoticeCard(
            message = "Đang kiểm tra phân công…",
            accent = ToiBrand.Teal,
            loading = true
        )
        is DriverAcceptUiState.Outcome -> {
            val message = when (state.result) {
                is DriverAcceptResult.Acknowledged ->
                    "Đã ghi nhận yêu cầu nhận chuyến. Đang chờ chuyến xác nhận phân công."
                is DriverAcceptResult.Confirmed ->
                    "Đã xác nhận phân công. Quay lại Bảng điều khiển để xem chuyến hiện tại."
                is DriverAcceptResult.Unknown ->
                    "Chưa rõ kết quả nhận chuyến. Kiểm tra trạng thái trước khi thao tác tiếp."
                DriverAcceptResult.ContextUnavailable ->
                    "Ưu đãi này không còn hiệu lực trên máy chủ. Đang kiểm tra ưu đãi hiện tại."
                DriverAcceptResult.SessionChanged ->
                    "Phiên đã thay đổi. Đăng nhập lại và làm mới chuyến hiện tại."
                DriverAcceptResult.Conflict ->
                    "Chuyến hoặc phân công đã thay đổi. Làm mới để kiểm tra."
                DriverAcceptResult.Rejected ->
                    "Yêu cầu nhận chuyến bị từ chối. Làm mới để kiểm tra quyền và chuyến hiện tại."
                else -> "Chưa có xác nhận nhận chuyến. Làm mới chuyến hiện tại."
            }
            val accent = when (state.result) {
                is DriverAcceptResult.Acknowledged,
                is DriverAcceptResult.Confirmed -> ToiBrand.Online
                is DriverAcceptResult.Unknown,
                DriverAcceptResult.Conflict -> ToiBrand.Amber
                DriverAcceptResult.SessionChanged,
                DriverAcceptResult.Rejected -> MaterialTheme.colorScheme.error
                else -> ToiBrand.Muted
            }
            OfferNoticeCard(message = message, accent = accent) {
                // Once the server recorded this offer as this Driver's trip,
                // the only remaining action is to open that trip. Reject and
                // Expire are hidden by the action-row policy, and the status
                // check is replaced by the single Open-trip action.
                val openTripLabel = DriverOfferExit.openTripLabel(state)
                if (openTripLabel != null) {
                    OfferCompactButton(
                        text = openTripLabel,
                        onClick = onNavigateBack,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            // Existing automation identifies the post-accept
                            // navigation action by this tag; the destination is
                            // unchanged, only its label is now "Mở chuyến".
                            .testTag("driver_offer_home_button")
                    )
                }
                if (state.result is DriverAcceptResult.Unknown) {
                    OfferCompactButton(
                        text = "Kiểm tra trạng thái nhận chuyến",
                        onClick = onReconcile,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                if (state.result is DriverAcceptResult.Unknown &&
                    state.retryAvailable
                ) {
                    OfferCompactOutlineButton(
                        text = "Thử lại yêu cầu nhận chuyến",
                        onClick = onRetryPending,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OfferAcceptButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp),
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = ToiBrand.Teal,
            contentColor = Color.White,
            disabledContainerColor = ToiBrand.Teal.copy(alpha = 0.58f),
            disabledContentColor = Color.White.copy(alpha = 0.92f)
        ),
        contentPadding = PaddingValues(horizontal = 18.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = Color.White,
                strokeWidth = 2.dp
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.DirectionsCar,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.ExtraBold
        )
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
    onExpire: () -> Unit,
    /**
     * True while an Accept command owns the offer. One offer never carries two
     * contradictory decisions: the authority lock already drops the second
     * request, and this keeps the control from offering it.
     */
    acceptBusy: Boolean = false
) {
    val enabled = state is DriverOfferActionUiState.Available && !acceptBusy
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(ToiBrand.Line)
        )
        Text(
            text = when (state) {
                is DriverOfferActionUiState.Available ->
                    "Ưu đãi hết hạn lúc " +
                        "${formatOfferLocalDeadline(serverDeadlineOnDeviceClock(state.offer))} " +
                        "(theo giờ máy)."
                DriverOfferActionUiState.Unavailable ->
                    "Chưa thể từ chối/hết hạn cho đến khi máy chủ xác nhận chuyến hiện tại."
                DriverOfferActionUiState.Rejecting -> "Đang gửi từ chối…"
                DriverOfferActionUiState.Expiring -> "Đang yêu cầu hết hạn…"
                DriverOfferActionUiState.Rejected -> "Đã từ chối chuyến. Làm mới để xác nhận."
                DriverOfferActionUiState.Expired -> "Máy chủ đã đánh dấu chuyến hết hạn."
                DriverOfferActionUiState.AlreadyResolved -> "Chuyến này đã được xử lý."
                DriverOfferActionUiState.Stale -> "Chuyến không còn hiện hành. Làm mới để kiểm tra."
                DriverOfferActionUiState.NotExpired -> "Máy chủ vẫn giữ chuyến này trước hạn."
                DriverOfferActionUiState.SessionChanged -> "Phiên đã thay đổi. Đăng nhập lại và làm mới."
                DriverOfferActionUiState.ServerUnavailable ->
                    "Máy chủ chưa xác nhận từ chối/hết hạn. Làm mới và thử lại."
            },
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OfferOutlineAction(
                text = "Từ chối",
                icon = Icons.Rounded.Close,
                enabled = enabled,
                onClick = onReject,
                modifier = Modifier
                    .weight(1f)
                    .testTag(DRIVER_OFFER_REJECT_TAG)
            )
            OfferOutlineAction(
                text = "Hết hạn ngay",
                icon = Icons.Rounded.Schedule,
                enabled = enabled,
                onClick = onExpire,
                modifier = Modifier
                    .weight(1f)
                    .testTag(DRIVER_OFFER_EXPIRE_TAG)
            )
        }
    }
}

@Composable
private fun OfferOutlineAction(
    text: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) ToiBrand.Line else ToiBrand.Line.copy(alpha = 0.55f)
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = ToiBrand.Navy,
            // A disabled label is still text: Muted at 55% measured 2.39:1 under
            // strict ATF. The token itself is 5.0:1, so the alpha was the defect.
            disabledContentColor = ToiBrand.Muted
        ),
        contentPadding = PaddingValues(horizontal = 8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun OfferNoticeCard(
    message: String,
    accent: Color,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    actions: @Composable ColumnScope.() -> Unit = {}
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Sand
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(14.dp),
                        color = accent,
                        strokeWidth = 2.dp
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .size(8.dp)
                            .background(accent, CircleShape)
                    )
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Navy,
                    modifier = Modifier.padding(start = 10.dp)
                )
            }
            actions()
        }
    }
}

@Composable
private fun OfferCompactButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp),
        shape = RoundedCornerShape(15.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = ToiBrand.Navy,
            contentColor = Color.White
        ),
        contentPadding = PaddingValues(horizontal = 14.dp)
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}

@Composable
private fun OfferCompactOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp),
        shape = RoundedCornerShape(15.dp),
        border = BorderStroke(1.dp, ToiBrand.Line),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = ToiBrand.Navy),
        contentPadding = PaddingValues(horizontal = 14.dp)
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}

/* ---------------------------------------------------------------- Standalone states */

@Composable
private fun OfferStandaloneState(
    onNavigateBack: () -> Unit,
    testTag: String? = null,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OfferBackButton(onNavigateBack)
            Spacer(modifier = Modifier.width(8.dp))
            OfferBrandPill()
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = ToiBrand.TAGLINE,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted
            )
        }
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            shape = RoundedCornerShape(28.dp),
            color = Color.White,
            shadowElevation = 10.dp
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
            ) {
                content()
            }
        }
    }
}

/* ---------------------------------------------------------------- Countdown */

@Composable
internal fun rememberRemainingSeconds(deadline: Instant?): Long {
    var seconds by remember(deadline) {
        mutableStateOf(secondsUntil(deadline))
    }
    LaunchedEffect(deadline) {
        if (deadline == null) return@LaunchedEffect
        while (true) {
            val remaining = secondsUntil(deadline)
            seconds = remaining
            if (remaining <= 0L) break
            delay(1_000L)
        }
    }
    return seconds
}

private fun secondsUntil(deadline: Instant?): Long =
    deadline?.let {
        Duration.between(Instant.now(), it).seconds.coerceAtLeast(0L)
    } ?: 0L

/**
 * Old TỚI offer scheme: warm sand paper, navy ink, coral-orange action and a
 * mint accent. Theme files are owned by the design-system integrator, so this
 * remap stays scoped to the offer screen.
 */
private val ToiOfferColorScheme = LightColorScheme.copy(
    primary = ToiBrand.Teal,
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = ToiBrand.Navy,
    secondary = ToiBrand.Teal,
    onSecondary = Color.White,
    secondaryContainer = ToiBrand.Mint,
    onSecondaryContainer = ToiBrand.Navy,
    tertiary = ToiBrand.Amber,
    onTertiary = ToiBrand.Navy,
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
    error = Color(0xFFB42318),
    onError = Color.White,
    errorContainer = Color(0xFFFDE8E4),
    onErrorContainer = Color(0xFF7A1A12),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line
)
