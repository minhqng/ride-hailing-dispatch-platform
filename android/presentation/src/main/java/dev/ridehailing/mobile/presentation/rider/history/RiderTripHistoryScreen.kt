package dev.ridehailing.mobile.presentation.rider.history

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.PillShape
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.toi.ToiBrand

/**
 * Read-only Rider trip-activity/history shell (D-W09-06) with honest
 * receipt/payment states (D-W09-07). Routes carry the stable tripId only.
 *
 * Visual layer: TỚI v2 (cream paper, green primary, ink type, rounded elevated
 * cards). Only presentation changes; ViewModel, actions, text and navigation
 * are untouched. The light TỚI scheme is scoped to this screen.
 */
@Composable
fun RiderTripHistoryScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderTripHistoryViewModel.Factory? = null,
    viewModel: RiderTripHistoryViewModel = if (viewModelFactory != null) {
        viewModel(factory = viewModelFactory)
    } else {
        viewModel()
    }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    RiderTripHistoryScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier
    )
}

@Composable
fun RiderTripHistoryScreenContent(
    uiState: RiderTripHistoryUiState,
    onAction: (RiderTripHistoryUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    MaterialTheme(colorScheme = ToiHistoryColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            when (uiState) {
                is RiderTripHistoryUiState.Loading -> {
                    LoadingState(
                        message = "Đang tải lịch sử chuyến đi…",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is RiderTripHistoryUiState.Error -> {
                    ErrorState(
                        title = "Không thể tải lịch sử chuyến đi",
                        message = uiState.message,
                        retryText = "Thử lại",
                        onRetryClick = { onAction(RiderTripHistoryUiAction.Refresh) },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is RiderTripHistoryUiState.Empty -> {
                    EmptyState(
                        title = "Chưa có chuyến đi",
                        message = uiState.message
                            ?: "Chuyến đi đã được máy chủ xác nhận sẽ xuất hiện tại đây.",
                        actionText = "Làm mới",
                        onActionClick = { onAction(RiderTripHistoryUiAction.Refresh) },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is RiderTripHistoryUiState.Content -> {
                    TripHistoryContent(
                        uiState = uiState,
                        onAction = onAction,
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
private fun TripHistoryContent(
    uiState: RiderTripHistoryUiState.Content,
    onAction: (RiderTripHistoryUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    // Presentation-only filter. It never changes the server-derived trip list.
    var filter by rememberSaveable { mutableStateOf(0) }

    val visibleTrips = when (filter) {
        1 -> uiState.trips.filter { it.state.equals("COMPLETED", ignoreCase = true) }
        2 -> uiState.trips.filter { it.state.equals("CANCELLED", ignoreCase = true) }
        else -> uiState.trips
    }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(top = Spacing.large)
        ) {
            ScreenHeader(
                eyebrow = "Hoạt động",
                title = "Lịch sử chuyến đi",
                subtitle = "${uiState.trips.size} chuyến đã được máy chủ ghi nhận",
                trailing = {
                    Surface(
                        shape = PillShape,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    ) {
                        TextButton(onClick = { onAction(RiderTripHistoryUiAction.Refresh) }) {
                            Text(
                                text = "Làm mới",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            )

            Spacer(modifier = Modifier.height(Spacing.medium))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                HistoryFilterChip(
                    text = "Tất cả",
                    selected = filter == 0,
                    onClick = { filter = 0 },
                    modifier = Modifier.weight(1f)
                )
                HistoryFilterChip(
                    text = "Hoàn thành",
                    selected = filter == 1,
                    onClick = { filter = 1 },
                    modifier = Modifier.weight(1f)
                )
                HistoryFilterChip(
                    text = "Chuyến huỷ",
                    selected = filter == 2,
                    onClick = { filter = 2 },
                    modifier = Modifier.weight(1f)
                )
            }

            if (uiState.notice != null) {
                Spacer(modifier = Modifier.height(Spacing.medium))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = ToiBrand.Mint,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ) {
                    Text(
                        text = uiState.notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(Spacing.medium - Spacing.extraSmall)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(Spacing.small))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = Spacing.screenHorizontal,
                end = Spacing.screenHorizontal,
                top = Spacing.extraSmall,
                bottom = Spacing.extraLarge
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium - Spacing.extraSmall)
        ) {
            if (visibleTrips.isEmpty()) {
                item(key = "history-filter-empty") {
                    FilterEmptyCard(filter = filter)
                }
            } else {
                items(visibleTrips, key = { it.tripId }) { trip ->
                    TripHistoryCard(trip = trip)
                }
            }
        }
    }
}

@Composable
private fun HistoryFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(PillShape)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick
            ),
        shape = PillShape,
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        border = if (selected) {
            null
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        }
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.small, vertical = 10.dp)
        )
    }
}

@Composable
private fun TripHistoryCard(trip: TripHistoryItem) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(elevation = 8.dp, shape = CardShape, clip = false),
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
        )
    ) {
        Column(
            modifier = Modifier.padding(Spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusChip(
                    label = historyStatusLabel(trip.state),
                    style = historyStatusStyle(trip.state)
                )
                Spacer(modifier = Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "Cước phí",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${trip.fareAmountMinor} ${trip.fareCurrency}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
            )

            Column(verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
                InfoRow(label = "Mã chuyến", value = trip.tripId)
                InfoRow(label = "Yêu cầu lúc", value = trip.createdAt)
                InfoRow(label = "Cập nhật lúc", value = trip.lastUpdatedAt)
            }

            // Canonical server facts only. The authorization flag is not a
            // capture result and never replaces the unavailable receipt.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = ToiBrand.Sand,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(Spacing.medium),
                verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)
            ) {
                Text(
                    text = "Thanh toán",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (trip.isPaymentAuthorized) {
                    Text(
                        text = "Uỷ quyền thanh toán: đã được dịch vụ chuyến đi ghi nhận.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = when (trip.receiptState) {
                        ReceiptPresentation.Pending ->
                            "Thanh toán đang chờ đến khi chuyến đi hoàn thành."
                        ReceiptPresentation.ReceiptUnavailable ->
                            "Hoá đơn sẽ xuất hiện khi dịch vụ thanh toán được kết nối."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FilterEmptyCard(filter: Int) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.large, vertical = Spacing.extraLarge),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ReceiptLong,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
            }
            Text(
                text = "Không có chuyến phù hợp",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = Spacing.medium)
            )
            Text(
                text = when (filter) {
                    1 -> "Chưa có chuyến nào đã hoàn thành."
                    2 -> "Chưa có chuyến nào bị huỷ."
                    else -> "Chọn bộ lọc khác để xem các chuyến đã được ghi nhận."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
        }
    }
}

/**
 * Light-only TỚI history scheme. Theme files are owned by the design-system
 * integrator, so the green/cream/ink remap is scoped to this screen and
 * mirrors the reskinned rider and driver home screens.
 */
private val ToiHistoryColorScheme = LightColorScheme.copy(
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

private fun historyStatusLabel(state: String): String = when (state.uppercase()) {
    "COMPLETED" -> "Đã hoàn thành"
    "IN_PROGRESS" -> "Đang di chuyển"
    "CANCELLED" -> "Đã huỷ"
    "MATCHING" -> "Đang tìm tài xế"
    "DRIVER_RESERVED" -> "Đã giữ chỗ"
    "DRIVER_ACCEPTED" -> "Tài xế đã nhận chuyến"
    "READY_TO_START" -> "Sẵn sàng khởi hành"
    "RECOVERING" -> "Đang khôi phục"
    "MATCH_FAILED" -> "Không tìm thấy tài xế"
    else -> state
}

private fun historyStatusStyle(state: String): StatusStyle = when (state.uppercase()) {
    "COMPLETED", "IN_PROGRESS", "DRIVER_ACCEPTED", "READY_TO_START" -> StatusStyle.SUCCESS
    "RECOVERING", "MATCH_FAILED" -> StatusStyle.WARNING
    "CANCELLED" -> StatusStyle.ERROR
    else -> StatusStyle.NEUTRAL
}
