package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.ActionBar
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.map.RideMapReadiness

/**
 * Rider Booking screen for the A-W04 CreateRide vertical (docs/05A §8.3 A-W04-M02).
 *
 * Rules:
 * - Collects [RiderBookingUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Renders canonical CreateRide semantics only: editing, submitting, checking-existing,
 *   created, validation error, network-unavailable and fail-closed failure.
 * - Never shows "create new" after an ambiguous timeout: [RiderBookingUiState.NetworkUnavailable]
 *   offers same-key retry only, never a fresh submit.
 * - Created is the W4 terminal state; no W5 RiderTrip navigation is emitted here.
 * - Coordinates are plain decimal inputs (no geocoding/routing/map validation in W4).
 *
 * A-W05 adds an explicit onward seam: the Created card offers entry into the
 * single canonical RiderTrip destination via [onNavigateToTrip]. Navigation is
 * user-initiated only, so the back stack never duplicates CreateRide and the
 * terminal Created state never re-submits.
 */
@Composable
fun RiderBookingScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderBookingViewModel.Factory? = null,
    onNavigateToTrip: (String) -> Unit = {},
    viewModel: RiderBookingViewModel =
        if (viewModelFactory != null) viewModel(factory = viewModelFactory) else viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    RiderBookingScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToTrip = onNavigateToTrip,
        modifier = modifier
    )
}

/**
 * Rider Booking screen for the A-W04 CreateRide vertical (docs/05A §8.3, A-W05).
 * W14 map slice: the Editing state is the owner-approved map-first booking form
 * (real OpenFreeMap map), keeping the manual coordinate fallback and every
 * canonical CreateRide state below untouched. v1.2 restyle keeps the same state
 * machine and callbacks while presenting the navy/teal product shell.
 */
@Composable
fun RiderBookingScreenContent(
    uiState: RiderBookingUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    onNavigateToTrip: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    mapReadinessOverride: RideMapReadiness? = null
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is RiderBookingUiState.Editing -> {
                MapFirstBookingForm(
                    input = uiState.input,
                    canSubmit = uiState.canSubmit,
                    onAction = onAction,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding),
                    mapReadinessOverride = mapReadinessOverride
                )
            }
            is RiderBookingUiState.Submitting -> {
                SubmittingContent(contentPadding = contentPadding)
            }
            is RiderBookingUiState.CheckingExistingTrip -> {
                CheckingExistingTripContent(contentPadding = contentPadding)
            }
            is RiderBookingUiState.Created -> {
                CreatedContent(
                    uiState = uiState,
                    onNavigateToTrip = onNavigateToTrip,
                    contentPadding = contentPadding
                )
            }
            is RiderBookingUiState.ValidationError -> {
                ErrorState(
                    title = "Tọa độ không hợp lệ.",
                    message = uiState.message,
                    retryText = "Chỉnh sửa",
                    onRetryClick = { onAction(RiderBookingUiAction.DismissError) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderBookingUiState.NetworkUnavailable -> {
                NetworkUnavailableContent(
                    uiState = uiState,
                    onAction = onAction,
                    contentPadding = contentPadding
                )
            }
            is RiderBookingUiState.Failed -> {
                ErrorState(
                    title = "Không thể đặt xe",
                    message = uiState.message,
                    retryText = "Chỉnh sửa",
                    onRetryClick = { onAction(RiderBookingUiAction.DismissError) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
        }
    }
}

@Composable
private fun SubmittingContent(contentPadding: PaddingValues) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
    ) {
        BookingScreenHeader(
            subtitle = "Yêu cầu đặt xe đang được gửi đi."
        )
        LoadingState(
            message = "Đang gửi yêu cầu đặt xe…",
            modifier = Modifier.weight(1f)
        )
        ActionBar {
            PrimaryButton(
                text = "Đặt xe",
                onClick = {},
                enabled = false,
                isLoading = true
            )
        }
    }
}

@Composable
private fun CheckingExistingTripContent(contentPadding: PaddingValues) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
    ) {
        BookingScreenHeader(
            title = "Đang kiểm tra chuyến đi",
            subtitle = "Hệ thống kiểm tra lại trạng thái trên máy chủ trước khi cho phép thao tác."
        )
        SectionCard(
            modifier = Modifier.padding(
                horizontal = Spacing.screenHorizontal,
                vertical = Spacing.medium
            ),
            title = "Đang đối chiếu chuyến đi",
            subtitle = "Không có yêu cầu trùng lặp nào được tạo."
        ) {
            CheckingStatusIndicator(statusText = "Đang kiểm tra chuyến đi hiện có…")
            Text(
                text = "Yêu cầu đặt xe có thể đã được ghi nhận trên máy chủ. Không có yêu cầu trùng lặp nào được tạo.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CreatedContent(
    uiState: RiderBookingUiState.Created,
    onNavigateToTrip: (String) -> Unit,
    contentPadding: PaddingValues
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
    ) {
        ScreenHeader(
            title = "Chuyến đi đã tạo",
            eyebrow = "Đặt xe",
            subtitle = "Yêu cầu đặt xe của bạn đã được ghi nhận.",
            modifier = Modifier.padding(
                horizontal = Spacing.screenHorizontal,
                vertical = Spacing.medium
            )
        )
        StatusChip(
            label = "Đã tạo chuyến",
            style = StatusStyle.SUCCESS,
            modifier = Modifier.padding(horizontal = Spacing.screenHorizontal)
        )
        SectionCard(
            modifier = Modifier.padding(
                horizontal = Spacing.screenHorizontal,
                vertical = Spacing.medium
            ),
            title = "Thông tin chuyến đi"
        ) {
            InfoRow(label = "Mã chuyến", value = uiState.tripId)
            InfoRow(
                label = "Trạng thái",
                value = uiState.tripState,
                valueColor = MaterialTheme.colorScheme.primary
            )
            InfoRow(
                label = "Giá cước",
                value = "${uiState.fareAmountMinor} ${uiState.fareCurrency}"
            )
        }
        PrimaryButton(
            text = "Xem chuyến đi",
            onClick = { onNavigateToTrip(uiState.tripId) },
            modifier = Modifier
                .padding(
                    start = Spacing.screenHorizontal,
                    end = Spacing.screenHorizontal,
                    bottom = Spacing.large
                )
        )
    }
}

@Composable
private fun NetworkUnavailableContent(
    uiState: RiderBookingUiState.NetworkUnavailable,
    onAction: (RiderBookingUiAction) -> Unit,
    contentPadding: PaddingValues
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(
                horizontal = Spacing.screenHorizontal,
                vertical = Spacing.medium
            ),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        OfflineBanner(message = "Không có kết nối mạng.")
        ScreenHeader(
            title = "Chưa thể gửi yêu cầu",
            eyebrow = "Đặt xe",
            subtitle = "Yêu cầu của bạn vẫn được giữ nguyên; thử lại sẽ tiếp tục đúng yêu cầu đó."
        )
        SectionCard(title = "Chi tiết") {
            InfoRow(label = "Kết nối", value = uiState.message)
            PrimaryButton(
                text = "Thử lại",
                onClick = { onAction(RiderBookingUiAction.RetryPending) }
            )
        }
    }
}

@Composable
private fun BookingScreenHeader(
    title: String = "Đi đâu hôm nay?",
    subtitle: String? = null
) {
    ScreenHeader(
        title = title,
        eyebrow = "Đặt xe",
        subtitle = subtitle,
        modifier = Modifier.padding(
            horizontal = Spacing.screenHorizontal,
            vertical = Spacing.medium
        )
    )
}
