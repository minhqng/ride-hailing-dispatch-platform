package dev.ridehailing.mobile.presentation.driver.offer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.toi.ToiBrand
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
 *
 * Visual layer: TỚI v2 (cream paper, green primary, ink type, navy hero card,
 * rounded elevation). Presentation only; ViewModel, state, actions and
 * navigation are untouched. The light scheme is scoped to this screen.
 */
@Composable
fun DriverOfferScreen(
    viewModel: DriverOfferViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val acceptState by viewModel.acceptState.collectAsStateWithLifecycle()
    val actionState by viewModel.actionState.collectAsStateWithLifecycle()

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
        viewModel::expire
    )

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
    MaterialTheme(colorScheme = ToiOfferColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            when (val state = uiState) {
                is DriverOfferUiState.Loading -> {
                    LoadingState(
                        message = "Đang tải chuyến xe mới…",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverOfferUiState.OfferReady -> {
                    val deadline =
                        (actionState as? DriverOfferActionUiState.Available)?.offer?.expiresAt
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = Spacing.screenHorizontal)
                            .padding(top = Spacing.large, bottom = Spacing.extraLarge),
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        ToiOfferBrandBar()
                        ScreenHeader(
                            eyebrow = "Tài xế",
                            title = "Chuyến xe mới",
                            subtitle = "Ưu đãi hiện tại từ điều phối."
                        )
                        OfferHeroCard(
                            tripId = state.offer.tripId,
                            deadline = deadline
                        )
                        OfferRouteCard()
                        DriverAcceptStatus(acceptState, onAccept, onReconcile, onRetryPending)
                        DriverOfferActionStatus(actionState, onReject, onExpire)
                        SecondaryButton(
                            text = "Làm mới",
                            onClick = onRefresh,
                            modifier = Modifier.padding(top = Spacing.small)
                        )
                        Spacer(modifier = Modifier.height(Spacing.small))
                    }
                }
                is DriverOfferUiState.NoCurrentOffer -> {
                    EmptyState(
                        title = "Không có chuyến mới",
                        message = "Điều phối chưa có chuyến nào cho bạn.",
                        actionText = "Làm mới",
                        onActionClick = onRefresh,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverOfferUiState.Refreshing -> {
                    LoadingState(
                        message = "Đang làm mới chuyến xe…",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverOfferUiState.Error -> {
                    ErrorState(
                        title = "Không thể tải chuyến xe",
                        message = state.message,
                        retryText = "Thử lại",
                        onRetryClick = onRetry,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverOfferUiState.Accepting,
                is DriverOfferUiState.Rejecting,
                is DriverOfferUiState.ExpiredConflict -> {
                    // Query slice never emits lifecycle states; fail closed if observed.
                    ErrorState(
                        title = "Trạng thái chuyến xe không khả dụng",
                        message = "Làm mới để tải lại chuyến hiện tại.",
                        retryText = "Làm mới",
                        onRetryClick = onRefresh,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
            }
        }
    }
}

@Composable
private fun DriverAcceptStatus(
    state: DriverAcceptUiState,
    onAccept: () -> Unit,
    onReconcile: () -> Unit,
    onRetryPending: () -> Unit
) {
    when (state) {
        DriverAcceptUiState.Unavailable -> OfferNoticeCard(
            message = "Cần xác nhận chuyến hiện tại và phiên đăng nhập trước khi nhận.",
            accent = MaterialTheme.colorScheme.outline
        )
        is DriverAcceptUiState.Ready -> PrimaryButton(
            text = "Nhận chuyến",
            onClick = onAccept,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
        )
        DriverAcceptUiState.Submitting -> OfferNoticeCard(
            message = "Đang gửi yêu cầu nhận chuyến…",
            accent = MaterialTheme.colorScheme.primary
        )
        DriverAcceptUiState.Checking -> OfferNoticeCard(
            message = "Đang kiểm tra phân công…",
            accent = MaterialTheme.colorScheme.primary
        )
        is DriverAcceptUiState.Outcome -> {
            val message = when (state.result) {
                is DriverAcceptResult.Acknowledged ->
                    "Đã ghi nhận yêu cầu nhận chuyến. Đang chờ chuyến xác nhận phân công."
                is DriverAcceptResult.Confirmed ->
                    "Đã xác nhận phân công. Quay lại Bảng điều khiển để xem chuyến hiện tại."
                is DriverAcceptResult.Unknown ->
                    "Chưa rõ kết quả nhận chuyến. Kiểm tra trạng thái trước khi thao tác tiếp."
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
                is DriverAcceptResult.Confirmed -> MaterialTheme.colorScheme.primary
                is DriverAcceptResult.Unknown,
                DriverAcceptResult.Conflict -> MaterialTheme.colorScheme.tertiary
                DriverAcceptResult.SessionChanged,
                DriverAcceptResult.Rejected -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.outline
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .toiCard(elevation = 5.dp),
                shape = CardShape,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .size(8.dp)
                                .background(accent, CircleShape)
                        )
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = 10.dp)
                        )
                    }
                    if (state.result is DriverAcceptResult.Unknown ||
                        state.result is DriverAcceptResult.Acknowledged
                    ) {
                        PrimaryButton(
                            text = "Kiểm tra trạng thái nhận chuyến",
                            onClick = onReconcile,
                            modifier = Modifier.padding(top = Spacing.extraSmall)
                        )
                    }
                    if (state.result is DriverAcceptResult.Unknown &&
                        state.retryAvailable
                    ) {
                        SecondaryButton(
                            text = "Thử lại yêu cầu nhận chuyến",
                            onClick = onRetryPending,
                            modifier = Modifier.padding(top = Spacing.extraSmall)
                        )
                    }
                }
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
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
        Text(
            text = when (state) {
                is DriverOfferActionUiState.Available ->
                    "Ưu đãi hết hạn lúc ${state.offer.expiresAt} (giờ máy chủ)."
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.extraSmall)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
            SecondaryButton(
                text = "Từ chối",
                onClick = onReject,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = "Hết hạn ngay",
                onClick = onExpire,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/**
 * Countdown-first offer hero. The production offer projection only carries the
 * trip reference and the server deadline, so the countdown is the one truthful
 * anchor metric; no fare, ETA or stop address is invented here.
 */
@Composable
private fun OfferHeroCard(
    tripId: String,
    deadline: Instant?
) {
    val remainingSeconds = rememberRemainingSeconds(deadline)
    val hasDeadline = deadline != null
    val urgent = hasDeadline && remainingSeconds in 1..10
    val countdownColor = when {
        !hasDeadline -> Color.White.copy(alpha = 0.38f)
        urgent || remainingSeconds == 0L -> ToiBrand.TealBright
        else -> ToiBrand.Amber
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = ToiBrand.Navy,
        contentColor = Color.White,
        shadowElevation = 12.dp
    ) {
        Column(
            modifier = Modifier.padding(Spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            OfferReadyPill()
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
                Text(
                    text = "Thời gian còn lại",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.68f)
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = if (hasDeadline) formatCountdown(remainingSeconds) else "--:--",
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 44.sp,
                        lineHeight = 48.sp,
                        letterSpacing = (-1).sp,
                        color = countdownColor
                    )
                    if (hasDeadline && (urgent || remainingSeconds == 0L)) {
                        Text(
                            text = if (remainingSeconds == 0L) "Đã tới hạn" else "Sắp tới hạn",
                            style = MaterialTheme.typography.labelSmall,
                            color = countdownColor,
                            modifier = Modifier.padding(start = Spacing.small, bottom = 8.dp)
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.14f))
            )
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
                Text(
                    text = "Mã chuyến",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.62f)
                )
                Text(
                    text = tripId,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = Color.White.copy(alpha = 0.92f)
                )
            }
        }
    }
}

@Composable
private fun OfferReadyPill() {
    Row(
        modifier = Modifier
            .background(
                color = Color.White.copy(alpha = 0.10f),
                shape = RoundedCornerShape(percent = 50)
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(ToiBrand.OnlineBright, CircleShape)
        )
        Text(
            text = "Sẵn sàng nhận",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier.padding(start = Spacing.small)
        )
    }
}

@Composable
private fun OfferRouteCard() {
    SectionCard(
        modifier = Modifier.toiCard(elevation = 5.dp),
        title = "Lộ trình chuyến mới",
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RoutePoint(
                label = "Điểm đón",
                color = MaterialTheme.colorScheme.secondary
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = Spacing.medium)
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
            RoutePoint(
                label = "Điểm trả",
                color = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            text = "Kiểm tra kỹ điểm đón và lộ trình trước khi nhận chuyến.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RoutePoint(
    label: String,
    color: Color
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(color, CircleShape)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

@Composable
private fun OfferNoticeCard(
    message: String,
    accent: Color
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .toiCard(elevation = 5.dp),
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Row(
            modifier = Modifier.padding(Spacing.medium),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(8.dp)
                    .background(accent, CircleShape)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 10.dp)
            )
        }
    }
}

@Composable
private fun ToiOfferBrandBar() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primary,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = ToiBrand.WORDMARK,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.4).sp,
                    color = MaterialTheme.colorScheme.onPrimary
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
        Text(
            text = ToiBrand.TAGLINE,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun rememberRemainingSeconds(deadline: Instant?): Long {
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

private fun formatCountdown(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val minutes = safe / 60
    val seconds = safe % 60
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
}

private fun Modifier.toiCard(elevation: Dp = 6.dp): Modifier =
    shadow(elevation = elevation, shape = CardShape, clip = false)

/**
 * Light-only TỚI offer scheme. Theme files are owned by the design-system
 * integrator, so the cream/green/ink remap is scoped to this screen.
 */
private val ToiOfferColorScheme = LightColorScheme.copy(
    primary = Color(0xFF0F7A4A),
    onPrimary = Color.White,
    primaryContainer = StatusSuccessContainer,
    onPrimaryContainer = OnStatusSuccessContainer,
    secondary = Color(0xFF0F7A4A),
    onSecondary = Color.White,
    secondaryContainer = StatusSuccessContainer,
    onSecondaryContainer = OnStatusSuccessContainer,
    tertiary = ToiBrand.Amber,
    onTertiary = ToiBrand.Navy,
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
