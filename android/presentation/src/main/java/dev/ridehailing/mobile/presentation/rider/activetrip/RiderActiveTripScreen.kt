package dev.ridehailing.mobile.presentation.rider.activetrip

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InitialsAvatar
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.PillShape
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import kotlinx.coroutines.delay

/**
 * Rider active-trip screen, first pass for the W05 lifecycle
 * (A-W05-M02, docs/05A 9.2 A-W05-M02).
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
 *   local authorization; IN_PROGRESS shows no tracking, route or markers
 *   (W06+ scope). The map backdrop is decorative only.
 * - Statuses are conveyed with text/chips, not color alone (docs/00 6.5).
 *
 * Visual layer: TỚI v2 (cream paper, green primary, ink type, rounded elevated
 * cards, map-first composition with a rounded bottom sheet). Only the
 * presentation changes; ViewModel, actions and navigation are untouched.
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
    MaterialTheme(colorScheme = ToiActiveTripColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            Box(modifier = Modifier.fillMaxSize()) {
                TripMapBackdrop()

                // Soft paper veil keeps the floating brand controls readable
                // without hiding the map itself.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.90f),
                                    Color.White.copy(alpha = 0.40f),
                                    Color.Transparent
                                )
                            )
                        )
                )

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    val sheetMaxHeight = minOf(
                        maxHeight * when {
                            maxHeight < 600.dp -> 0.84f
                            maxHeight < 720.dp -> 0.78f
                            else -> 0.70f
                        },
                        maxHeight - 64.dp
                    )
                    Column(modifier = Modifier.fillMaxSize()) {
                        ToiTripTopBar(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        ToiTripSheet(
                            title = sheetTitle(uiState),
                            maxHeight = sheetMaxHeight,
                            resetKey = uiState::class
                        ) {
                            when (uiState) {
                                is RiderActiveTripUiState.CancelConflict -> {
                                    Text(
                                        text = "Yêu cầu huỷ chưa được áp dụng. " +
                                            "Kiểm tra lại trạng thái chuyến.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    TripHeroCard(canonical = uiState.lastKnown)
                                    RefreshButton(onAction = onAction)
                                }
                                is RiderActiveTripUiState.CancelConfirm -> {
                                    TripHeroCard(canonical = uiState.lastKnown)
                                    PrimaryButton(
                                        text = "Xác nhận huỷ",
                                        onClick = { onAction(RiderActiveTripUiAction.ConfirmCancel) }
                                    )
                                    SecondaryButton(
                                        text = "Giữ chuyến",
                                        onClick = { onAction(RiderActiveTripUiAction.DismissCancel) }
                                    )
                                }
                                is RiderActiveTripUiState.Cancelling -> {
                                    CheckingStatusIndicator(
                                        statusText = "Đang kiểm tra yêu cầu huỷ.",
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    TripHeroCard(canonical = uiState.lastKnown)
                                }
                                is RiderActiveTripUiState.Loading -> {
                                    LoadingState(
                                        message = "Đang tải chuyến đi hiện tại…",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(200.dp)
                                    )
                                }
                                is RiderActiveTripUiState.Refreshing -> {
                                    CheckingStatusIndicator(
                                        statusText = "Đang làm mới trạng thái chuyến.",
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    TripHeroCard(canonical = uiState.lastKnown)
                                    RefreshButton(onAction = onAction)
                                }
                                is RiderActiveTripUiState.NetworkUnavailable -> {
                                    OfflineBanner(message = uiState.message)
                                    val lastKnown = uiState.lastKnown
                                    if (lastKnown != null) {
                                        TripHeroCard(canonical = lastKnown)
                                    } else {
                                        Text(
                                            text = "Trạng thái chuyến chưa được xác nhận. " +
                                                "Thử lại sẽ không tạo chuyến mới.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    RefreshButton(onAction = onAction, text = "Thử lại")
                                }
                                is RiderActiveTripUiState.UnknownOutcome -> {
                                    CheckingStatusIndicator(
                                        statusText = uiState.message,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    val lastKnown = uiState.lastKnown
                                    if (lastKnown != null) {
                                        TripHeroCard(canonical = lastKnown)
                                    }
                                    RefreshButton(onAction = onAction, text = "Kiểm tra lại")
                                }
                                is RiderActiveTripUiState.TripNotFound -> {
                                    EmptyState(
                                        title = "Không có chuyến đi nào",
                                        message = uiState.message,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(280.dp)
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
                                            .height(300.dp)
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
                                            .height(300.dp)
                                    )
                                    val lastKnown = uiState.lastKnown
                                    if (lastKnown != null) {
                                        TripHeroCard(canonical = lastKnown)
                                    }
                                }
                                is RiderActiveTripUiState.Canonical -> {
                                    if (isRefreshingFlag(uiState)) {
                                        CheckingStatusIndicator(
                                            statusText = "Đang làm mới trạng thái chuyến.",
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    TripProgress(canonical = uiState)
                                    val pickupPin = uiState.pickupPinOrNull()
                                    if (pickupPin != null) {
                                        PickupPinCard(state = pickupPin)
                                    }
                                    TripHeroCard(canonical = uiState)
                                    if (uiState is RiderActiveTripUiState.Matching ||
                                        uiState is RiderActiveTripUiState.Assigned ||
                                        uiState is RiderActiveTripUiState.Accepted ||
                                        uiState is RiderActiveTripUiState.ReadyToStart
                                    ) {
                                        PrimaryButton(
                                            text = "Huỷ chuyến",
                                            onClick = {
                                                onAction(RiderActiveTripUiAction.RequestCancel)
                                            }
                                        )
                                    }
                                    RefreshButton(onAction = onAction)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun sheetTitle(uiState: RiderActiveTripUiState): String = when (uiState) {
    is RiderActiveTripUiState.CancelConflict -> "Chuyến đi đã thay đổi"
    is RiderActiveTripUiState.CancelConfirm -> "Huỷ chuyến này?"
    is RiderActiveTripUiState.Cancelling -> "Đang huỷ chuyến"
    else -> "Chuyến đi hiện tại"
}

/**
 * Map backdrop. The canonical snapshot carries no coordinates, so the map is a
 * decorative city canvas only: no pickup/dropoff markers and no route are
 * fabricated, and no tracking behavior is implied.
 */
@Composable
private fun TripMapBackdrop(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(MapPaper, MapSage)
                )
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val blockColor = Color(0xFFE7E0D2).copy(alpha = 0.64f)
            val roadColor = MapRoad.copy(alpha = 0.88f)

            // Soft park patches.
            drawRoundRect(
                color = MapPark,
                topLeft = Offset(w * 0.04f, h * 0.05f),
                size = Size(w * 0.30f, h * 0.17f),
                cornerRadius = CornerRadius(28.dp.toPx())
            )
            drawRoundRect(
                color = MapPark.copy(alpha = 0.72f),
                topLeft = Offset(w * 0.70f, h * 0.28f),
                size = Size(w * 0.24f, h * 0.15f),
                cornerRadius = CornerRadius(24.dp.toPx())
            )

            // City blocks.
            drawRoundRect(
                color = blockColor,
                topLeft = Offset(w * 0.40f, h * 0.08f),
                size = Size(w * 0.13f, h * 0.08f),
                cornerRadius = CornerRadius(8.dp.toPx())
            )
            drawRoundRect(
                color = blockColor,
                topLeft = Offset(w * 0.16f, h * 0.30f),
                size = Size(w * 0.15f, h * 0.09f),
                cornerRadius = CornerRadius(8.dp.toPx())
            )
            drawRoundRect(
                color = blockColor,
                topLeft = Offset(w * 0.62f, h * 0.12f),
                size = Size(w * 0.10f, h * 0.09f),
                cornerRadius = CornerRadius(8.dp.toPx())
            )
            drawRoundRect(
                color = blockColor,
                topLeft = Offset(w * 0.08f, h * 0.52f),
                size = Size(w * 0.18f, h * 0.08f),
                cornerRadius = CornerRadius(8.dp.toPx())
            )

            // A pale river crossing the upper map.
            val river = Path().apply {
                moveTo(-w * 0.10f, h * 0.22f)
                cubicTo(w * 0.22f, h * 0.12f, w * 0.48f, h * 0.34f, w * 1.10f, h * 0.18f)
            }
            drawPath(
                path = river,
                color = MapWater,
                style = Stroke(width = 24.dp.toPx(), cap = StrokeCap.Round)
            )

            // Minor streets.
            for (index in 0..7) {
                val y = h * (0.04f + index * 0.11f)
                drawLine(
                    color = roadColor,
                    start = Offset(0f, y),
                    end = Offset(w, y - h * 0.025f),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
            for (index in 0..5) {
                val x = w * (0.06f + index * 0.18f)
                drawLine(
                    color = roadColor,
                    start = Offset(x, 0f),
                    end = Offset(x + w * 0.05f, h),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Two arterial roads anchor the composition behind the sheet.
            drawLine(
                color = MapRoad,
                start = Offset(-w * 0.15f, h * 0.62f),
                end = Offset(w * 1.15f, h * 0.30f),
                strokeWidth = 15.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                color = MapRoad,
                start = Offset(w * 0.58f, -h * 0.05f),
                end = Offset(w * 0.34f, h * 1.05f),
                strokeWidth = 10.dp.toPx(),
                cap = StrokeCap.Round
            )

            // Tree dots keep the park from reading as a flat rectangle.
            listOf(
                0.10f to 0.09f,
                0.17f to 0.15f,
                0.27f to 0.10f,
                0.80f to 0.33f,
                0.87f to 0.39f
            ).forEach { (fx, fy) ->
                drawCircle(
                    color = Color(0xFFB4D3AA),
                    radius = 4.dp.toPx(),
                    center = Offset(w * fx, h * fy)
                )
            }
        }
    }
}

@Composable
private fun ToiTripTopBar(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shadowElevation = 6.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = ToiBrand.WORDMARK,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.4).sp
                )
                Box(
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .size(5.dp)
                        .background(ToiBrand.Amber, CircleShape)
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Surface(
            shape = PillShape,
            color = Color.White.copy(alpha = 0.94f),
            contentColor = ToiBrand.Navy,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                )
                Text(
                    text = ToiBrand.TAGLINE,
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Navy,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
    }
}

/**
 * Rounded product sheet. The body scrolls inside a height cap so compact
 * screens keep the map visible while every action stays reachable.
 */
@Composable
private fun ToiTripSheet(
    title: String,
    maxHeight: Dp,
    resetKey: Any,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(resetKey) {
        scrollState.scrollTo(0)
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = Color.White,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 24.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .verticalScroll(scrollState)
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(top = 10.dp, bottom = Spacing.large),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(width = 42.dp, height = 4.dp)
                        .background(ToiBrand.Line, CircleShape)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(width = 4.dp, height = 16.dp)
                            .background(MaterialTheme.colorScheme.secondary, CircleShape)
                    )
                    Text(
                        text = "Chuyến đi".uppercase(),
                        style = MaterialTheme.typography.labelMedium.copy(
                            letterSpacing = 1.2.sp
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() }
                )
            }
            content()
        }
    }
}

@Composable
private fun TripHeroCard(
    canonical: RiderActiveTripUiState.Canonical,
    modifier: Modifier = Modifier
) {
    val trip = canonical.trip
    val (chipLabel, chipStyle, headline) = when (canonical) {
        is RiderActiveTripUiState.Matching ->
            Triple(
                "Đang tìm tài xế",
                StatusStyle.NEUTRAL,
                RiderActiveTripMapper.searchLabel(canonical.trip)
            )
        is RiderActiveTripUiState.Assigned ->
            Triple("Đã giữ chỗ", StatusStyle.WARNING, "Một tài xế đã được giữ chỗ")
        is RiderActiveTripUiState.Accepted ->
            Triple("Tài xế đã nhận chuyến", StatusStyle.SUCCESS, "Tài xế đã nhận chuyến của bạn")
        is RiderActiveTripUiState.ReadyToStart ->
            Triple("Sẵn sàng khởi hành", StatusStyle.SUCCESS, "Chuyến đi đã sẵn sàng khởi hành")
        is RiderActiveTripUiState.InProgress ->
            Triple("Đang di chuyển", StatusStyle.SUCCESS, "Chuyến đi đang di chuyển")
        is RiderActiveTripUiState.Recovering ->
            Triple("Đang khôi phục", StatusStyle.WARNING, "Đang tìm tài xế thay thế")
        is RiderActiveTripUiState.Completed ->
            Triple("Đã hoàn thành", StatusStyle.SUCCESS, "Chuyến đi đã hoàn thành")
        is RiderActiveTripUiState.Cancelled ->
            Triple("Đã huỷ", StatusStyle.ERROR, "Chuyến đi đã bị huỷ")
        is RiderActiveTripUiState.MatchFailed ->
            Triple("Không tìm thấy tài xế", StatusStyle.ERROR, "Không tìm được tài xế phù hợp")
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = 12.dp, shape = CardShape, clip = false)
            .clip(CardShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(HeroGreenDeep, HeroGreenMid)
                )
            )
            .padding(Spacing.cardPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HeroStatusPill(label = chipLabel, style = chipStyle)
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "Vòng ${trip.matchingRound}",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.74f)
            )
        }

        // The status headline is the screen's primary reading target.
        Text(
            text = headline,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier.semantics { heading() }
        )

        // Driver identity is shown only when the canonical snapshot
        // actually carries a current assignment (never fabricated).
        if (trip.assignedDriverId != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InitialsAvatar(initials = trip.assignedDriverId, size = 44.dp)
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text(
                        text = if (canonical is RiderActiveTripUiState.Recovering) {
                            "Tài xế trước"
                        } else {
                            "Tài xế"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.75f)
                    )
                    Text(
                        text = trip.assignedDriverId,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }
        }

        if (canonical is RiderActiveTripUiState.Recovering) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = ToiBrand.Amber.copy(alpha = 0.16f),
                contentColor = Color.White
            ) {
                Text(
                    text = "Cùng chuyến đi, cùng giá cước — không cần đặt lại.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = Color.White.copy(alpha = 0.09f),
            contentColor = Color.White,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                HeroFactRow(label = "Mã chuyến", value = trip.tripId)
                HeroFactRow(
                    label = "Giá cước",
                    value = "${trip.fareAmountMinor} ${trip.fareCurrency}"
                )
                HeroFactRow(
                    label = "Thanh toán",
                    value = if (trip.isPaymentAuthorized) "Đã xác thực" else "Đang chờ"
                )
            }
        }

        Text(
            text = "Phiên bản trạng thái v${trip.statusVersion} • " +
                "Vòng ${trip.matchingRound}",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.74f)
        )
    }
}

@Composable
private fun HeroStatusPill(
    label: String,
    style: StatusStyle,
    modifier: Modifier = Modifier
) {
    val accent = statusAccent(style)
    Surface(
        modifier = modifier,
        shape = PillShape,
        color = accent.copy(alpha = 0.16f),
        contentColor = Color.White,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.38f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(accent, CircleShape)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

@Composable
private fun HeroFactRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.82f),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            textAlign = TextAlign.End,
            modifier = Modifier
                .weight(1.4f)
                .padding(start = 12.dp)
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
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
        )
    ) {
        Column(
            modifier = Modifier.padding(Spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = "Mã PIN đón khách",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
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
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = "Làm mới trạng thái để thử lại. " +
                            "Chuyến đi của bạn vẫn đang hiện hành.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(
                            alpha = 0.78f
                        )
                    )
                }
                is PickupPinUiState.Pin -> {
                    Text(
                        text = formatPickupPin(state.pin),
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.semantics {
                            contentDescription = pickupPinContentDescription(state.pin)
                        }
                    )
                    Text(
                        text = "Hết hạn lúc: ${state.expiresAt}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(
                            alpha = 0.78f
                        )
                    )
                    Text(
                        text = "Chia sẻ mã PIN này với tài xế khi gặp.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(
                            alpha = 0.78f
                        )
                    )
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
private fun TripProgress(canonical: RiderActiveTripUiState.Canonical) {
    val step = when (canonical) {
        is RiderActiveTripUiState.Matching -> 1
        is RiderActiveTripUiState.Assigned -> 2
        is RiderActiveTripUiState.Accepted -> 3
        is RiderActiveTripUiState.ReadyToStart -> 3
        is RiderActiveTripUiState.InProgress -> 4
        else -> 0
    }
    if (step == 0) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        repeat(4) { index ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(
                        color = if (index < step) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                    )
            )
        }
    }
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

private fun statusAccent(style: StatusStyle): Color = when (style) {
    StatusStyle.SUCCESS -> Color(0xFF6EE7B7)
    StatusStyle.WARNING -> ToiBrand.Amber
    StatusStyle.ERROR -> Color(0xFFFF9E92)
    StatusStyle.NEUTRAL -> Color(0xFFD5DBE3)
}

private val HeroGreenDeep = Color(0xFF083D2A)
private val HeroGreenMid = Color(0xFF0F6240)

private val MapPaper = Color(0xFFF5F1E8)
private val MapSage = Color(0xFFE6EDE1)
private val MapPark = Color(0xFFD2E6CD)
private val MapWater = Color(0xFFCBE3E1)
private val MapRoad = Color(0xFFFFFDF8)

/**
 * Light-only TỚI active-trip scheme. Theme files are owned by the design-system
 * integrator, so the cream/green/ink remap is scoped to this screen.
 */
private val ToiActiveTripColorScheme = LightColorScheme.copy(
    primary = Color(0xFF0F7A4A),
    onPrimary = Color.White,
    primaryContainer = StatusSuccessContainer,
    onPrimaryContainer = OnStatusSuccessContainer,
    secondary = Color(0xFF0F7A4A),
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
