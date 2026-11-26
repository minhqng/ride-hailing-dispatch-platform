package dev.ridehailing.mobile.presentation.driver.trips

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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.navigation.production.ProductionToiColorScheme
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount

/**
 * Driver Trips tab. The production backend exposes the current Driver
 * assignment and a Trip-owned earnings aggregate, but no paginated Driver
 * history. This screen therefore shows only the current assignment and the
 * aggregate counts; it never fabricates a list of past trips.
 */
@Composable
fun DriverTripsScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    onNavigateToTrip: (String) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    DriverTripsScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToTrip = onNavigateToTrip,
        modifier = modifier
    )
}

@Composable
fun DriverTripsScreenContent(
    uiState: DriverHomeUiState,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToTrip: (String) -> Unit = {}
) {
    MaterialTheme(colorScheme = ProductionToiColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            when (uiState) {
                is DriverHomeUiState.Loading -> {
                    LoadingState(
                        message = "Đang tải chuyến…",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverHomeUiState.Error -> {
                    ErrorState(
                        title = "Không thể tải chuyến",
                        message = uiState.message,
                        retryText = "Thử lại",
                        onRetryClick = { onAction(DriverHomeUiAction.Refresh) },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverHomeUiState.Content -> {
                    DriverTripsContent(
                        uiState = uiState,
                        onAction = onAction,
                        onNavigateToTrip = onNavigateToTrip,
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
private fun DriverTripsContent(
    uiState: DriverHomeUiState.Content,
    onAction: (DriverHomeUiAction) -> Unit,
    onNavigateToTrip: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentTripId = uiState.driverState?.currentTripId

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.screenHorizontal)
            .padding(top = Spacing.large, bottom = Spacing.extraLarge),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        ScreenHeader(
            eyebrow = "Tài xế",
            title = "Chuyến",
            subtitle = "Chuyến đang phụ trách và tổng hợp từ máy chủ."
        )

        if (currentTripId != null) {
            SectionCard(
                title = "Chuyến đang phụ trách",
                subtitle = "Thông tin được đồng bộ từ máy chủ."
            ) {
                Text(
                    text = currentTripId,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = currentTripStatus(uiState.driverState.status),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                PrimaryButton(
                    text = "Mở chuyến",
                    onClick = { onNavigateToTrip(currentTripId) }
                )
            }
        } else {
            SectionCard(
                title = "Chưa có chuyến đang phụ trách",
                subtitle = "Khi bạn nhận chuyến, thông tin chuyến sẽ xuất hiện tại đây."
            ) {
                Text(
                    text = "Trạng thái nhận chuyến hiện tại: ${
                        when (uiState.driverState?.status) {
                            DriverStatus.AVAILABLE -> "Đang trực tuyến"
                            DriverStatus.OFFLINE -> "Đang ngoại tuyến"
                            DriverStatus.RESERVED -> "Đã giữ chuyến"
                            DriverStatus.ON_TRIP -> "Đang phục vụ chuyến"
                            null -> "Chưa xác định"
                        }
                    }",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        when (val earnings = uiState.earnings) {
            is DriverEarningsUiState.Unavailable -> {
                SectionCard(
                    title = "Tổng hợp chuyến",
                    subtitle = "Máy chủ chưa cung cấp dữ liệu tổng hợp."
                ) {
                    Text(
                        text = "Lịch sử chuyến chi tiết chưa được máy chủ cung cấp " +
                            "cho tài khoản này. Không có chuyến nào được tạo thay thế.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            is DriverEarningsUiState.Loading -> {
                CheckingStatusIndicator(
                    statusText = "Đang tải tổng hợp chuyến…",
                    modifier = Modifier.fillMaxWidth()
                )
            }
            is DriverEarningsUiState.Error -> {
                SectionCard(
                    title = "Không thể tải tổng hợp chuyến",
                    subtitle = "Dữ liệu được đọc từ máy chủ."
                ) {
                    Text(
                        text = earnings.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    SecondaryButton(
                        text = "Thử tải lại",
                        onClick = { onAction(DriverHomeUiAction.RefreshEarnings(30)) }
                    )
                }
            }
            is DriverEarningsUiState.Loaded -> {
                SectionCard(
                    title = "Tổng hợp chuyến",
                    subtitle = "Số liệu máy chủ trong ${earnings.periodDays} ngày."
                ) {
                    InfoRow(
                        label = "Chuyến hoàn thành",
                        value = earnings.summary.completedTrips.toString()
                    )
                    InfoRow(
                        label = "Đã uỷ quyền thanh toán",
                        value = earnings.summary.paymentAuthorizedTrips.toString()
                    )
                    InfoRow(
                        label = "Đã thu tiền",
                        value = earnings.summary.capturedTrips.toString()
                    )
                    InfoRow(
                        label = "Cước phí gộp",
                        value = formatGrossAmount(
                            earnings.summary.grossFareMinor,
                            earnings.summary.currency
                        )
                    )
                    Text(
                        text = "Máy chủ chỉ cung cấp số liệu tổng hợp; danh sách chi tiết " +
                            "từng chuyến chưa khả dụng.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        SecondaryButton(
            text = "Làm mới",
            onClick = { onAction(DriverHomeUiAction.Refresh) }
        )

        Spacer(modifier = Modifier.height(Spacing.large))
    }
}

private fun currentTripStatus(status: DriverStatus?): String = when (status) {
    DriverStatus.RESERVED -> "Đã giữ chuyến, chờ đón khách."
    DriverStatus.ON_TRIP -> "Đang phục vụ chuyến."
    else -> "Chuyến hiện tại đang được máy chủ ghi nhận."
}
