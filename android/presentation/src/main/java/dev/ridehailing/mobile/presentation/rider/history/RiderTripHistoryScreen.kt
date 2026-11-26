package dev.ridehailing.mobile.presentation.rider.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Read-only Rider trip-activity/history shell (D-W09-06) with honest
 * receipt/payment states (D-W09-07). Routes carry the stable tripId only.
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
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(
                            horizontal = Spacing.screenHorizontal,
                            vertical = Spacing.large
                        )
                ) {
                    ScreenHeader(
                        eyebrow = "Hoạt động",
                        title = "Lịch sử chuyến đi",
                        subtitle = "${uiState.trips.size} chuyến đã được máy chủ ghi nhận",
                        trailing = {
                            TextButton(onClick = { onAction(RiderTripHistoryUiAction.Refresh) }) {
                                Text(
                                    text = "Làm mới",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    )
                    Spacer(modifier = Modifier.height(Spacing.medium))
                    if (uiState.notice != null) {
                        Text(
                            text = uiState.notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = Spacing.medium)
                        )
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = Spacing.large),
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        items(uiState.trips, key = { it.tripId }) { trip ->
                            TripHistoryCard(trip = trip)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TripHistoryCard(trip: TripHistoryItem) {
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusChip(
                label = historyStatusLabel(trip.state),
                style = historyStatusStyle(trip.state)
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "${trip.fareAmountMinor} ${trip.fareCurrency}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        InfoRow(label = "Mã chuyến", value = trip.tripId)
        InfoRow(label = "Yêu cầu lúc", value = trip.createdAt)
        InfoRow(label = "Cập nhật lúc", value = trip.lastUpdatedAt)
        // The canonical Trip-side authorization flag is reported as a
        // neutral server fact. It is not a capture result and does not
        // replace the unavailable payment/receipt contract.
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
