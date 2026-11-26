package dev.ridehailing.mobile.presentation.driver.trip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ConflictStateView
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiWordmark

/**
 * Driver Trip execution screen (docs/05D §14, D-W10-01 through D-W10-10).
 *
 * Rules:
 * - Collects [DriverTripUiState] with lifecycle awareness.
 * - StartRide is disabled until READY_TO_START, payment authorized, and pickup verified (RHI-022).
 * - Authoritative local tracking state is rendered during IN_PROGRESS.
 * - COMPLETED displays truthful payment receipt status without synthetic operation keys (RHI-023).
 * - Pickup challenge verification in production fails closed until W12 server integration.
 * - Start/Complete/Unable actions live in a sticky [TripActionBar]; the body always scrolls
 *   independently so compact and landscape viewports keep the primary action reachable.
 *
 * Visual layer: TỚI v2 (cream paper, ink type, green primary, generous rounded
 * surfaces). Active trip states are map-first with a rounded white sheet; the
 * ViewModel, actions, verification behavior and navigation are untouched.
 * Light scheme is scoped to this screen.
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
    MaterialTheme(colorScheme = ToiTripColorScheme) {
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
                    ToiTripLoadingState(
                        message = "Đang tải chuyến đi…",
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.Starting -> {
                    ToiTripLoadingState(
                        message = "Starting ride…",
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.Completing -> {
                    ToiTripLoadingState(
                        message = "Completing ride…",
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.ReportingUnableToPickup -> {
                    ToiTripLoadingState(
                        message = "Reporting unable to pick up…",
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.Accepted -> {
                    ActiveTripLayout(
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
                    ActiveTripLayout(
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

                    ActiveTripLayout(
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
                    CompletedTripContent(
                        uiState = uiState,
                        onGoOffline = {
                            onAction(DriverTripUiAction.DriverGoOffline(onNavigateBack))
                        },
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.Superseded -> {
                    SupersededTripContent(
                        uiState = uiState,
                        onAcknowledge = {
                            onAction(DriverTripUiAction.AcknowledgeSuperseded(onNavigateBack))
                        },
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.Conflict -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    ) {
                        ToiTripBrandBar(
                            modifier = Modifier
                                .padding(horizontal = Spacing.screenHorizontal)
                                .padding(top = Spacing.large)
                        )
                        ConflictStateView(
                            title = "Xung đột trạng thái chuyến",
                            message = uiState.message,
                            refreshButtonText = "Đối soát trạng thái",
                            onRefresh = { onAction(DriverTripUiAction.Refresh) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
                is DriverTripUiState.UnknownOutcome -> {
                    UnknownOutcomeContent(
                        uiState = uiState,
                        onReconcile = { onAction(DriverTripUiAction.ReconcileUnknown) },
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    ) {
                        ToiTripBrandBar(
                            modifier = Modifier
                                .padding(horizontal = Spacing.screenHorizontal)
                                .padding(top = Spacing.large)
                        )
                        ErrorState(
                            message = uiState.lastKnownTrip?.let {
                                "${uiState.message}\nLast confirmed Trip: ${it.tripId} (version ${it.statusVersion})."
                            } ?: uiState.message,
                            onRetryClick = { onAction(DriverTripUiAction.Refresh) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToiTripLoadingState(
    message: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        ToiTripBrandBar(
            modifier = Modifier
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(top = Spacing.large)
        )
        LoadingState(
            message = message,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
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
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 20.dp
    ) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(
                    horizontal = Spacing.screenHorizontal,
                    vertical = 12.dp
                ),
            verticalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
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
}

/**
 * Map-first active trip surface: a real map band (when the viewport allows)
 * above a rounded, internally scrolling white sheet. Compact and landscape
 * heights collapse the map so the sheet and its actions stay reachable.
 */
@Composable
private fun ActiveTripLayout(
    trip: DriverTripUiState.ActiveDriverTripInfo,
    headerChip: Pair<String, StatusStyle>,
    phaseTitle: String,
    noticeText: String,
    pickupVerification: PickupVerificationState?,
    modifier: Modifier = Modifier,
    trackingChip: Pair<String, StatusStyle>? = null
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val mapHeight = when {
            maxHeight < 480.dp -> 0.dp
            maxHeight < 640.dp -> 132.dp
            else -> (maxHeight * 0.34f).coerceIn(180.dp, 300.dp)
        }

        Column(modifier = Modifier.fillMaxSize()) {
            if (mapHeight > 0.dp) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(mapHeight)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    )
                    RideMap(
                        pickup = trip.pickup,
                        dropoff = trip.dropoff,
                        onMapTap = {},
                        contentDescription = "Bản đồ chuyến đi hiện tại của tài xế.",
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(104.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.92f),
                                        Color.Transparent
                                    )
                                )
                            )
                    )
                    Surface(
                        modifier = Modifier.padding(Spacing.medium),
                        shape = RoundedCornerShape(22.dp),
                        color = Color.White.copy(alpha = 0.94f),
                        shadowElevation = 6.dp
                    ) {
                        Box(
                            modifier = Modifier.padding(
                                horizontal = 12.dp,
                                vertical = 7.dp
                            )
                        ) {
                            ToiWordmark(markSize = 26.dp)
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 24.dp
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .padding(top = 10.dp)
                            .width(42.dp)
                            .height(4.dp)
                            .background(ToiBrand.Line, CircleShape)
                            .align(Alignment.CenterHorizontally)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = Spacing.screenHorizontal)
                            .padding(top = Spacing.medium, bottom = Spacing.large),
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        ScreenHeader(
                            eyebrow = "Tài xế",
                            title = "Chuyến hiện tại",
                            subtitle = "Thông tin chuyến do máy chủ xác nhận."
                        )

                        ToiTripStatusHero(
                            headerChip = headerChip,
                            phaseTitle = phaseTitle,
                            noticeText = noticeText,
                            trackingChip = trackingChip
                        )

                        TripRouteCard(trip = trip)

                        if (pickupVerification != null) {
                            PickupVerificationCard(pickupVerification)
                        }

                        TripFactsCard(trip = trip)

                        Spacer(modifier = Modifier.height(Spacing.small))
                    }
                }
            }
        }
    }
}

@Composable
private fun ToiTripStatusHero(
    headerChip: Pair<String, StatusStyle>,
    phaseTitle: String,
    noticeText: String,
    modifier: Modifier = Modifier,
    trackingChip: Pair<String, StatusStyle>? = null
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier.padding(Spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                verticalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                StatusChip(label = headerChip.first, style = headerChip.second)
                if (trackingChip != null) {
                    StatusChip(label = trackingChip.first, style = trackingChip.second)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DirectionsCar,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Text(
                    text = phaseTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = Spacing.medium)
                )
            }
            Text(
                text = noticeText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
            )
        }
    }
}

@Composable
private fun TripRouteCard(
    trip: DriverTripUiState.ActiveDriverTripInfo,
    modifier: Modifier = Modifier
) {
    SectionCard(
        modifier = modifier,
        title = "Lộ trình"
    ) {
        TripStopRow(
            icon = Icons.Rounded.MyLocation,
            label = "Điểm đón",
            value = formatGeoPoint(trip.pickup)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        )
        TripStopRow(
            icon = Icons.Rounded.Place,
            label = "Điểm trả",
            value = formatGeoPoint(trip.dropoff)
        )
    }
}

@Composable
private fun TripStopRow(
    icon: ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun TripFactsCard(
    trip: DriverTripUiState.ActiveDriverTripInfo,
    modifier: Modifier = Modifier
) {
    SectionCard(
        modifier = modifier,
        title = "Thông tin chuyến"
    ) {
        InfoRow(
            label = "Mã chuyến",
            value = trip.tripId
        )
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
    val containerColor = if (verification.isVerified) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        color = containerColor,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
        ),
        shadowElevation = 1.dp
    ) {
        Column(
            modifier = Modifier.padding(Spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(
                            color = if (verification.isVerified) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = if (verification.isVerified) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(21.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                ) {
                    Text(
                        text = "Mã PIN đón khách",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Mã PIN do hành khách cung cấp cho chuyến này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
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
}

@Composable
private fun CompletedTripContent(
    uiState: DriverTripUiState.Completed,
    onGoOffline: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (payLabel, payStyle) = when (uiState.paymentState) {
        is PaymentReceiptState.Captured -> "Thanh toán: Đã thu" to StatusStyle.SUCCESS
        is PaymentReceiptState.PendingCapture -> "Thanh toán: Chờ quyết toán" to StatusStyle.NEUTRAL
        is PaymentReceiptState.PendingReview -> "Thanh toán: Đang chờ duyệt" to StatusStyle.WARNING
        is PaymentReceiptState.Failed -> "Thanh toán: Thất bại" to StatusStyle.ERROR
        else -> "Thanh toán: Không khả dụng" to StatusStyle.NEUTRAL
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.screenHorizontal)
            .padding(top = Spacing.medium, bottom = Spacing.large),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        ToiTripBrandBar()
        ScreenHeader(
            eyebrow = "Tài xế",
            title = "Chuyến đã kết thúc",
            subtitle = "Không còn thao tác nào trên chuyến này."
        )
        SectionCard(containerColor = MaterialTheme.colorScheme.primaryContainer) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = Spacing.medium)
                ) {
                    Text(
                        text = "Chuyến đã hoàn tất",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = uiState.rideCompletionText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                verticalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                StatusChip(
                    label = "Đã hoàn thành",
                    style = StatusStyle.SUCCESS,
                    modifier = Modifier.testTag("driver_trip_completed_chip")
                )
                StatusChip(label = payLabel, style = payStyle)
            }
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
            onClick = onGoOffline,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(Spacing.small))
    }
}

@Composable
private fun SupersededTripContent(
    uiState: DriverTripUiState.Superseded,
    onAcknowledge: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.screenHorizontal)
            .padding(top = Spacing.medium, bottom = Spacing.large),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        ToiTripBrandBar()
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
            onClick = onAcknowledge,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("driver_trip_superseded_return_button")
        )
        Spacer(modifier = Modifier.height(Spacing.small))
    }
}

@Composable
private fun UnknownOutcomeContent(
    uiState: DriverTripUiState.UnknownOutcome,
    onReconcile: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.screenHorizontal)
            .padding(top = Spacing.medium, bottom = Spacing.large),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        ToiTripBrandBar()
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
            onClick = onReconcile
        )
        Spacer(modifier = Modifier.height(Spacing.small))
    }
}

@Composable
private fun ToiTripBrandBar(modifier: Modifier = Modifier) {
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

/**
 * Light-only TỚI trip scheme. Theme files are owned by the design-system
 * integrator, so the green/cream/ink remap is scoped to this screen.
 */
private val ToiTripColorScheme = LightColorScheme.copy(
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
