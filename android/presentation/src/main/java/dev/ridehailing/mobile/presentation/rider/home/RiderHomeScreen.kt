package dev.ridehailing.mobile.presentation.rider.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StateBadge
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.toi.ToiBrand

/**
 * Rider Home screen architectural shell (D-W03-M01, docs/02 2.4).
 *
 * Rules:
 * - Collects [RiderHomeUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Displays active trip recovery state truthfully when refetched from server.
 * - Free of internal milestone text or temporary schedule placeholders.
 *
 * Visual layer: TỚI v2 (cream paper, green primary, ink type, rounded elevated
 * cards). Only the presentation changes; ViewModel, actions and navigation are
 * untouched. Light scheme is scoped to this screen.
 */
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
    onNavigateToHistory: () -> Unit = {},
    onSessionEnded: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()

    // Navigate only after the auth owner confirmed sign-out. A failed or
    // cancelled logout leaves this screen visible with an honest retry.
    LaunchedEffect(sessionEnded) {
        if (sessionEnded) onSessionEnded()
    }

    RiderHomeScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToBooking = onNavigateToBooking,
        onNavigateToTrip = onNavigateToTrip,
        onNavigateToHistory = onNavigateToHistory,
        modifier = modifier
    )
}

@Composable
fun RiderHomeScreenContent(
    uiState: RiderHomeUiState,
    onAction: (RiderHomeUiAction) -> Unit,
    onNavigateToBooking: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    MaterialTheme(colorScheme = ToiHomeColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            when (uiState) {
                is RiderHomeUiState.Loading -> {
                    LoadingState(
                        message = "Đang tải trang chủ…",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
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
                            .padding(contentPadding)
                    )
                }
                is RiderHomeUiState.Content -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = Spacing.screenHorizontal)
                            .padding(top = Spacing.large, bottom = Spacing.extraLarge),
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        ToiBrandBar()

                        ScreenHeader(
                            eyebrow = "Hành khách",
                            title = "Xin chào",
                            subtitle = "Bạn muốn đi đâu hôm nay?"
                        )

                        if (uiState.isSigningOut) {
                            CheckingStatusIndicator(
                                statusText = "Đang đăng xuất.",
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else if (uiState.isCheckingActiveTrip) {
                            CheckingStatusIndicator(
                                statusText = uiState.statusMessage
                                    ?: "Đang kiểm tra chuyến đi hiện tại với máy chủ.",
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else if (uiState.statusMessage != null) {
                            // Honest visible outcome (for example an incomplete
                            // sign-out that must stay retryable), never silent.
                            Text(
                                text = uiState.statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (uiState.activeTripId != null) {
                            ToiActiveTripCard(
                                tripId = uiState.activeTripId,
                                state = uiState.activeTripState,
                                isChecking = uiState.isCheckingActiveTrip,
                                onOpenTrip = { onNavigateToTrip(uiState.activeTripId) }
                            )
                        } else {
                            ToiEmptyTripCard(
                                onBook = onNavigateToBooking,
                                enabled = !uiState.isSigningOut
                            )
                        }

                        SecondaryButton(
                            text = "Làm mới trạng thái",
                            onClick = { onAction(RiderHomeUiAction.Refresh) },
                            enabled = !uiState.isSigningOut
                        )

                        SecondaryButton(
                            text = "Lịch sử chuyến đi",
                            onClick = onNavigateToHistory,
                            enabled = !uiState.isSigningOut
                        )

                        // Logout/account-switch entry. The action delegates to the
                        // single auth owner; this screen never clears credentials
                        // itself and never fabricates a session.
                        SecondaryButton(
                            text = "Đăng xuất",
                            onClick = { onAction(RiderHomeUiAction.EndSession) },
                            enabled = !uiState.isSigningOut,
                            modifier = Modifier.padding(top = Spacing.small)
                        )

                        // AppScaffold's safeDrawing padding clears the system
                        // navigation bar; this spacer keeps the last action
                        // visibly above the inset on tall and compact screens.
                        Spacer(modifier = Modifier.height(Spacing.large))
                    }
                }
            }
        }
    }
}

@Composable
private fun ToiBrandBar(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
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
private fun ToiActiveTripCard(
    tripId: String,
    state: String?,
    isChecking: Boolean,
    onOpenTrip: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .toiCard(elevation = 12.dp),
        shape = CardShape,
        color = ToiBrand.Navy,
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier.padding(Spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(Spacing.small)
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
                    modifier = Modifier.padding(start = Spacing.small)
                )
            }
            Text(
                text = "Thông tin được đồng bộ từ máy chủ.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f)
            )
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
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
            Text(
                text = tripId,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            // Explicit entry into the single canonical RiderTrip destination;
            // only when the Trip is server-confirmed (never while the status is
            // still being checked).
            if (!isChecking) {
                PrimaryButton(
                    text = "Xem chuyến đi",
                    onClick = onOpenTrip,
                    modifier = Modifier.padding(top = Spacing.small)
                )
            }
        }
    }
}

@Composable
private fun ToiEmptyTripCard(
    onBook: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    SectionCard(
        modifier = modifier.toiCard(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StateBadge(
                symbol = "↗",
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                size = 56.dp
            )
            Column(modifier = Modifier.padding(start = Spacing.medium)) {
                Text(
                    text = "Chưa có chuyến đi",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Sẵn sàng cho hành trình tiếp theo.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Spacing.extraSmall)
                )
            }
        }
        PrimaryButton(
            text = "Đặt xe",
            onClick = onBook,
            enabled = enabled
        )
    }
}

private fun Modifier.toiCard(elevation: Dp = 8.dp): Modifier =
    shadow(elevation = elevation, shape = CardShape, clip = false)

/**
 * Light-only TỚI home scheme. Theme files are owned by the design-system
 * integrator, so the green/cream/ink remap is scoped to the two home screens.
 */
private val ToiHomeColorScheme = LightColorScheme.copy(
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
