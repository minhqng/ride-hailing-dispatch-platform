package dev.ridehailing.mobile.presentation.driver.trip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.designsystem.components.ActionBar
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ConflictStateView
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.RouteStops
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Driver Trip execution screen (docs/05D §14, D-W10-01 through D-W10-10).
 *
 * Rules:
 * - Collects [DriverTripUiState] with lifecycle awareness.
 * - StartRide is disabled until READY_TO_START, payment authorized, and pickup verified (RHI-022).
 * - Authoritative local tracking state is rendered during IN_PROGRESS.
 * - COMPLETED displays truthful payment receipt status without synthetic operation keys (RHI-023).
 * - Pickup challenge verification in production fails closed until W12 server integration.
 * - Start/Complete/Unable actions live in a sticky [ActionBar]; the body always scrolls
 *   independently so compact and landscape viewports keep the primary action reachable.
 */
@Composable
fun DriverTripScreen(
    viewModel: DriverTripViewModel,
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val canStart = viewModel.canStartTrip
    val canComplete = viewModel.canCompleteTrip
    val canReportUnable = viewModel.canReportUnableToPickup

    BackHandler(enabled = uiState is DriverTripUiState.Superseded) {
        viewModel.onAction(DriverTripUiAction.AcknowledgeSuperseded(onNavigateBack))
    }

    DriverTripScreenContent(
        uiState = uiState,
        canStart = canStart,
        canComplete = canComplete,
        onAction = viewModel::onAction,
        onNavigateBack = onNavigateBack,
        modifier = modifier,
        canReportUnable = canReportUnable
    )
}

@Composable
fun DriverTripScreenContent(
    uiState: DriverTripUiState,
    canStart: Boolean,
    onAction: (DriverTripUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onNavigateBack: () -> Unit = {},
    canReportUnable: Boolean = false,
    canComplete: Boolean = true
) {
    AppScaffold(
        modifier = modifier,
        bottomBar = {
            when (uiState) {
                is DriverTripUiState.Accepted -> TripActionBar(
                    primaryText = "Bắt đầu chuyến (Đang chờ xác thực)",
                    primaryEnabled = false,
                    onPrimaryClick = {},
                    secondaryText = "Không thể đón khách",
                    secondaryEnabled = canReportUnable,
                    onSecondaryClick = { onAction(DriverTripUiAction.RequestUnableToPickup) }
                )
                is DriverTripUiState.ReadyToStart -> TripActionBar(
                    primaryText = "Bắt đầu chuyến",
                    primaryEnabled = canStart,
                    onPrimaryClick = { onAction(DriverTripUiAction.StartRide) },
                    secondaryText = "Không thể đón khách",
                    secondaryEnabled = canReportUnable,
                    onSecondaryClick = { onAction(DriverTripUiAction.RequestUnableToPickup) }
                )
                is DriverTripUiState.InProgress -> TripActionBar(
                    primaryText = "Hoàn thành chuyến",
                    primaryEnabled = canComplete,
                    onPrimaryClick = { onAction(DriverTripUiAction.CompleteRide) }
                )
                else -> Unit
            }
        }
    ) { contentPadding ->
        when (uiState) {
            is DriverTripUiState.Loading -> {
                LoadingState(
                    message = "Đang tải chuyến đi…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is DriverTripUiState.Starting -> {
                LoadingState(
                    message = "Starting ride…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is DriverTripUiState.Completing -> {
                LoadingState(
                    message = "Completing ride…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is DriverTripUiState.ReportingUnableToPickup -> {
                LoadingState(
                    message = "Reporting unable to pick up…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is DriverTripUiState.Accepted -> {
                DriverTripDetailContent(
                    trip = uiState.trip,
                    headerChip = "Tài xế đã nhận chuyến" to StatusStyle.NEUTRAL,
                    phaseTitle = "Đang chờ xác thực thanh toán",
                    noticeText = "Chờ máy chủ xác nhận thanh toán trước khi bắt đầu.",
                    pickupVerification = uiState.pickupVerificationState,
                    modifier = Modifier.padding(contentPadding)
                )
                if (uiState.showUnableConfirmation) {
                    UnableToPickupConfirmationDialog(
                        onConfirm = { onAction(DriverTripUiAction.ConfirmUnableToPickup) },
                        onDismiss = { onAction(DriverTripUiAction.DismissUnableToPickupConfirmation) }
                    )
                }
            }
            is DriverTripUiState.ReadyToStart -> {
                DriverTripDetailContent(
                    trip = uiState.trip,
                    headerChip = "Sẵn sàng khởi hành" to StatusStyle.SUCCESS,
                    phaseTitle = "Chuyến đã sẵn sàng khởi hành",
                    noticeText = if (uiState.pickupVerificationState.isVerified)
                        "Đã xác thực thanh toán và mã PIN. Sẵn sàng khởi hành."
                    else
                        "Đã xác thực thanh toán. Cần xác minh mã PIN trước khi khởi hành.",
                    pickupVerification = uiState.pickupVerificationState,
                    modifier = Modifier.padding(contentPadding)
                )
                if (uiState.showUnableConfirmation) {
                    UnableToPickupConfirmationDialog(
                        onConfirm = { onAction(DriverTripUiAction.ConfirmUnableToPickup) },
                        onDismiss = { onAction(DriverTripUiAction.DismissUnableToPickupConfirmation) }
                    )
                }
            }
            is DriverTripUiState.InProgress -> {
                val (trackingLabel, trackingStyle, trackingNotice) = when (val tracking = uiState.trackingState) {
                    is TrackingState.Running -> Triple(
                        "Theo dõi: Đang bật",
                        StatusStyle.SUCCESS,
                        "Dịch vụ vị trí nền đang hoạt động."
                    )
                    is TrackingState.Starting -> Triple(
                        "Tracking: Starting",
                        StatusStyle.WARNING,
                        "Starting foreground location tracking…"
                    )
                    is TrackingState.Stopping -> Triple(
                        "Tracking: Stopping",
                        StatusStyle.WARNING,
                        "Stopping foreground location tracking…"
                    )
                    is TrackingState.RecoveryRequired -> Triple(
                        "Tracking: Recovery Required",
                        StatusStyle.ERROR,
                        "Tracking recovery required: ${tracking.reason}"
                    )
                    is TrackingState.Error -> Triple(
                        "Tracking: Error",
                        StatusStyle.ERROR,
                        "Tracking error: ${tracking.message}"
                    )
                    is TrackingState.Stopped -> Triple(
                        "Theo dõi: Đã tắt",
                        StatusStyle.WARNING,
                        "Theo dõi vị trí đang tắt. Vị trí tài xế không được tải lên."
                    )
                }

                DriverTripDetailContent(
                    trip = uiState.trip,
                    headerChip = "Đang di chuyển" to StatusStyle.SUCCESS,
                    phaseTitle = "Chuyến đang di chuyển",
                    trackingChip = trackingLabel to trackingStyle,
                    noticeText = trackingNotice,
                    pickupVerification = null,
                    modifier = Modifier.padding(contentPadding)
                )
            }
            is DriverTripUiState.Completed -> {
                val (payLabel, payStyle) = when (uiState.paymentState) {
                    is PaymentReceiptState.Captured -> "Thanh toán: Đã thu" to StatusStyle.SUCCESS
                    is PaymentReceiptState.PendingCapture -> "Thanh toán: Chờ quyết toán" to StatusStyle.NEUTRAL
                    is PaymentReceiptState.PendingReview -> "Thanh toán: Đang chờ duyệt" to StatusStyle.WARNING
                    is PaymentReceiptState.Failed -> "Thanh toán: Thất bại" to StatusStyle.ERROR
                    else -> "Thanh toán: Không khả dụng" to StatusStyle.NEUTRAL
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.large),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    ScreenHeader(
                        eyebrow = "Tài xế",
                        title = "Chuyến đã kết thúc",
                        subtitle = "Không còn thao tác nào trên chuyến này."
                    )
                    SectionCard(containerColor = MaterialTheme.colorScheme.secondaryContainer) {
                        StatusChip(
                            label = "Đã hoàn thành",
                            style = StatusStyle.SUCCESS,
                            modifier = Modifier.testTag("driver_trip_completed_chip")
                        )
                        Text(
                            text = uiState.rideCompletionText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        StatusChip(label = payLabel, style = payStyle)
                    }
                    SectionCard(title = "Tổng kết chuyến") {
                        InfoRow(label = "Mã chuyến", value = uiState.trip.tripId)
                        InfoRow(
                            label = "Giá cước",
                            value = "${uiState.trip.fareAmountMinor} ${uiState.trip.fareCurrency}"
                        )
                    }
                    PrimaryButton(
                        text = "Tắt nhận chuyến & kết thúc",
                        onClick = {
                            onAction(DriverTripUiAction.DriverGoOffline(onNavigateBack))
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            is DriverTripUiState.Superseded -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.large),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    ScreenHeader(
                        eyebrow = "Tài xế",
                        title = "Chuyến hiện tại"
                    )
                    SectionCard(containerColor = MaterialTheme.colorScheme.tertiaryContainer) {
                        StatusChip(
                            label = "Đã giải phóng chuyến",
                            style = StatusStyle.WARNING,
                            modifier = Modifier.testTag("driver_trip_superseded_chip")
                        )
                        Text(
                            text = if (uiState.recovering) "Chuyến đang khôi phục" else "Chuyến đã kết thúc",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = supersededReasonText(uiState.reason),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        InfoRow(label = "Mã chuyến", value = uiState.trip.tripId)
                        InfoRow(
                            label = "Trạng thái",
                            value = if (uiState.recovering) "Đang khôi phục"
                            else tripStateLabel(uiState.trip.state)
                        )
                    }
                    PrimaryButton(
                        text = "Quay lại bảng điều khiển",
                        onClick = {
                            onAction(DriverTripUiAction.AcknowledgeSuperseded(onNavigateBack))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("driver_trip_superseded_return_button")
                    )
                }
            }
            is DriverTripUiState.Conflict -> {
                ConflictStateView(
                    title = "Xung đột trạng thái chuyến",
                    message = uiState.message,
                    refreshButtonText = "Đối soát trạng thái",
                    onRefresh = { onAction(DriverTripUiAction.Refresh) },
                    modifier = Modifier.padding(contentPadding)
                )
            }
            is DriverTripUiState.UnknownOutcome -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.large),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    ScreenHeader(
                        eyebrow = "Tài xế",
                        title = "Kết quả chưa xác định"
                    )
                    SectionCard(containerColor = MaterialTheme.colorScheme.tertiaryContainer) {
                        StatusChip(label = "Chưa rõ kết quả", style = StatusStyle.WARNING)
                        Text(
                            text = uiState.message,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                    PrimaryButton(
                        text = "Đối soát trạng thái",
                        onClick = { onAction(DriverTripUiAction.ReconcileUnknown) }
                    )
                }
            }
            is DriverTripUiState.Error -> {
                ErrorState(
                    message = uiState.lastKnownTrip?.let { "${uiState.message}\nLast confirmed Trip: ${it.tripId} (version ${it.statusVersion})." } ?: uiState.message,
                    onRetryClick = { onAction(DriverTripUiAction.Refresh) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
        }
    }
}

@Composable
private fun TripActionBar(
    primaryText: String,
    primaryEnabled: Boolean,
    onPrimaryClick: () -> Unit,
    secondaryText: String? = null,
    secondaryEnabled: Boolean = true,
    onSecondaryClick: (() -> Unit)? = null
) {
    ActionBar(modifier = Modifier.navigationBarsPadding()) {
        PrimaryButton(
            text = primaryText,
            onClick = onPrimaryClick,
            enabled = primaryEnabled,
            modifier = Modifier.testTag("driver_trip_primary_button")
        )
        if (secondaryText != null && onSecondaryClick != null) {
            SecondaryButton(
                text = secondaryText,
                onClick = onSecondaryClick,
                enabled = secondaryEnabled,
                modifier = Modifier.testTag("driver_trip_unable_button")
            )
        }
    }
}

@Composable
private fun DriverTripDetailContent(
    trip: DriverTripUiState.ActiveDriverTripInfo,
    headerChip: Pair<String, StatusStyle>,
    phaseTitle: String,
    noticeText: String,
    pickupVerification: PickupVerificationState?,
    modifier: Modifier = Modifier,
    trackingChip: Pair<String, StatusStyle>? = null
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.large),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        ScreenHeader(
            eyebrow = "Tài xế",
            title = "Chuyến hiện tại",
            subtitle = "Thông tin chuyến do máy chủ xác nhận."
        )

        SectionCard(containerColor = MaterialTheme.colorScheme.primaryContainer) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                StatusChip(label = headerChip.first, style = headerChip.second)
                if (trackingChip != null) {
                    StatusChip(label = trackingChip.first, style = trackingChip.second)
                }
            }
            Text(
                text = phaseTitle,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            InfoRow(label = "Mã chuyến", value = trip.tripId)
            Text(
                text = noticeText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }

        SectionCard(title = "Lộ trình") {
            RouteStops(
                pickupLabel = "Điểm đón",
                pickupValue = formatGeoPoint(trip.pickup),
                dropoffLabel = "Điểm trả",
                dropoffValue = formatGeoPoint(trip.dropoff)
            )
        }

        SectionCard(title = "Thông tin chuyến") {
            InfoRow(
                label = "Giá cước",
                value = "${trip.fareAmountMinor} ${trip.fareCurrency}"
            )
            InfoRow(
                label = "Thanh toán",
                value = if (trip.isPaymentAuthorized) "Đã xác thực" else "Chưa xác thực"
            )
            trip.assignedDriverId?.let { InfoRow(label = "Tài xế", value = it) }
            trip.reservationId?.let { InfoRow(label = "Mã giữ chỗ", value = it) }
        }

        if (pickupVerification != null) {
            PickupVerificationCard(pickupVerification)
        }
    }
}

@Composable
private fun PickupVerificationCard(
    state: PickupVerificationState,
    modifier: Modifier = Modifier
) {
    val verification = state.toPresentation()
    val style = when (verification.status) {
        PickupVerificationUiStatus.VERIFIED -> StatusStyle.SUCCESS
        PickupVerificationUiStatus.WRONG,
        PickupVerificationUiStatus.EXPIRED,
        PickupVerificationUiStatus.REVOKED -> StatusStyle.ERROR
        PickupVerificationUiStatus.SUBMITTING,
        PickupVerificationUiStatus.REFRESHING -> StatusStyle.NEUTRAL
        PickupVerificationUiStatus.EDITING -> StatusStyle.WARNING
    }
    val chipLabel = when (verification.status) {
        PickupVerificationUiStatus.VERIFIED -> "Đã xác minh"
        else -> "Chưa xác minh"
    }

    SectionCard(
        modifier = modifier,
        title = "Mã PIN đón khách",
        subtitle = "Mã PIN do hành khách cung cấp cho chuyến này."
    ) {
        StatusChip(
            label = chipLabel,
            style = style,
            modifier = Modifier.testTag("pickup_verification_status")
        )
        Text(
            text = if (state == PickupVerificationState.Unverified)
                "Chưa thể xác minh mã PIN. Chuyến đi chỉ có thể bắt đầu sau khi máy chủ xác minh."
            else verification.supportingText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("pickup_verification_message")
        )
    }
}

private fun formatGeoPoint(point: GeoPoint): String =
    "Lat ${point.latitude}, Lon ${point.longitude}"

/**
 * Displays the exact screen copy for the known replacement reason while leaving
 * every other server/state message untouched.
 */
private fun supersededReasonText(reason: String): String =
    if (reason == "Another driver has been assigned to this trip.") {
        "Tài xế khác đã nhận chuyến này."
    } else {
        reason
    }

private fun tripStateLabel(state: String): String = when (state) {
    "READY_TO_START" -> "Sẵn sàng khởi hành"
    "RECOVERING" -> "Đang khôi phục"
    "DRIVER_ACCEPTED", "ACCEPTED" -> "Đã nhận chuyến"
    "IN_PROGRESS" -> "Đang di chuyển"
    "COMPLETED" -> "Đã hoàn thành"
    else -> state.replace('_', ' ')
}

@Composable
private fun UnableToPickupConfirmationDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Không thể đón khách?") },
        text = {
            Text("Bạn chắc chắn không thể đón hành khách này? Thao tác sẽ giải phóng chuyến và tìm tài xế thay thế cho cùng chuyến đi.")
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("driver_trip_confirm_unable_button")
            ) {
                Text("Xác nhận", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("driver_trip_dismiss_unable_button")
            ) {
                Text("Huỷ")
            }
        }
    )
}
