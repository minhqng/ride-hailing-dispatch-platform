package dev.ridehailing.mobile.presentation.rider.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StateBadge
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Rider Home screen architectural shell (D-W03-M01, docs/02 2.4).
 *
 * Rules:
 * - Collects [RiderHomeUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Displays active trip recovery state truthfully when refetched from server.
 * - Free of internal milestone text or temporary schedule placeholders.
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
                        .padding(
                            horizontal = Spacing.screenHorizontal,
                            vertical = Spacing.large
                        ),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.Top
                ) {
                    ScreenHeader(
                        eyebrow = "Hành khách",
                        title = "Xin chào",
                        subtitle = "Bạn muốn đi đâu hôm nay?"
                    )

                    Spacer(modifier = Modifier.height(Spacing.large))

                    if (uiState.isSigningOut) {
                        CheckingStatusIndicator(
                            statusText = "Đang đăng xuất.",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = Spacing.small)
                        )
                    } else if (uiState.isCheckingActiveTrip) {
                        CheckingStatusIndicator(
                            statusText = uiState.statusMessage
                                ?: "Đang kiểm tra chuyến đi hiện tại với máy chủ.",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = Spacing.small)
                        )
                    } else if (uiState.statusMessage != null) {
                        // Honest visible outcome (for example an incomplete
                        // sign-out that must stay retryable), never silent.
                        Text(
                            text = uiState.statusMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = Spacing.small)
                        )
                    }

                    if (uiState.activeTripId != null) {
                        SectionCard(
                            title = "Chuyến đi đang diễn ra",
                            subtitle = "Thông tin được đồng bộ từ máy chủ."
                        ) {
                            StatusChip(
                                label = riderStatusLabel(uiState.activeTripState),
                                style = riderStatusStyle(uiState.activeTripState)
                            )
                            InfoRow(
                                label = "Mã chuyến",
                                value = uiState.activeTripId
                            )
                            // Explicit entry into the single canonical RiderTrip
                            // destination; only when the Trip is server-confirmed
                            // (never while the status is still being checked).
                            if (!uiState.isCheckingActiveTrip) {
                                PrimaryButton(
                                    text = "Xem chuyến đi",
                                    onClick = { onNavigateToTrip(uiState.activeTripId) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.small)
                                )
                            }
                        }
                    } else {
                        SectionCard {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                StateBadge(
                                    symbol = "↗",
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = "Chưa có chuyến đi",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(top = Spacing.medium)
                                )
                                Text(
                                    text = "Sẵn sàng cho hành trình tiếp theo.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = Spacing.extraSmall)
                                )
                                PrimaryButton(
                                    text = "Đặt xe",
                                    onClick = onNavigateToBooking,
                                    enabled = !uiState.isSigningOut,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = Spacing.medium)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(Spacing.medium))

                    SecondaryButton(
                        text = "Làm mới trạng thái",
                        onClick = { onAction(RiderHomeUiAction.Refresh) },
                        enabled = !uiState.isSigningOut
                    )

                    SecondaryButton(
                        text = "Lịch sử chuyến đi",
                        onClick = onNavigateToHistory,
                        enabled = !uiState.isSigningOut,
                        modifier = Modifier.padding(top = Spacing.small)
                    )

                    // Logout/account-switch entry. The action delegates to the
                    // single auth owner; this screen never clears credentials
                    // itself and never fabricates a session.
                    SecondaryButton(
                        text = "Đăng xuất",
                        onClick = { onAction(RiderHomeUiAction.EndSession) },
                        enabled = !uiState.isSigningOut,
                        modifier = Modifier.padding(top = Spacing.large)
                    )
                }
            }
        }
    }
}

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
