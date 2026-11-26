package dev.ridehailing.mobile.presentation.rider.activetrip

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.InitialsAvatar
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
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
 *   local authorization; IN_PROGRESS shows no map/tracking (W06+ scope).
 * - Statuses are conveyed with text/chips, not color alone (docs/00 6.5).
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
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is RiderActiveTripUiState.CancelConflict -> {
                ActiveTripColumn(
                    title = "Chuyến đi đã thay đổi",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    Text(
                        text = "Yêu cầu huỷ chưa được áp dụng. Kiểm tra lại trạng thái chuyến.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    CanonicalCard(uiState.lastKnown)
                    RefreshButton(onAction = onAction)
                }
            }
            is RiderActiveTripUiState.CancelConfirm -> {
                ActiveTripColumn(
                    title = "Huỷ chuyến này?",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    CanonicalCard(uiState.lastKnown)
                    PrimaryButton(
                        text = "Xác nhận huỷ",
                        onClick = { onAction(RiderActiveTripUiAction.ConfirmCancel) }
                    )
                    SecondaryButton(
                        text = "Giữ chuyến",
                        onClick = { onAction(RiderActiveTripUiAction.DismissCancel) },
                        modifier = Modifier.padding(top = Spacing.small)
                    )
                }
            }
            is RiderActiveTripUiState.Cancelling -> {
                ActiveTripColumn(
                    title = "Đang huỷ chuyến",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    CanonicalCard(uiState.lastKnown)
                    CheckingStatusIndicator(statusText = "Đang kiểm tra yêu cầu huỷ.")
                }
            }
            is RiderActiveTripUiState.Loading -> {
                LoadingState(
                    message = "Đang tải chuyến đi hiện tại…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderActiveTripUiState.Refreshing -> {
                ActiveTripColumn(
                    title = "Chuyến đi hiện tại",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    CheckingStatusIndicator(
                        statusText = "Đang làm mới trạng thái chuyến.",
                        modifier = Modifier.fillMaxWidth()
                    )
                    CanonicalCard(canonical = uiState.lastKnown)
                    RefreshButton(onAction = onAction)
                }
            }
            is RiderActiveTripUiState.NetworkUnavailable -> {
                ActiveTripColumn(
                    title = "Chuyến đi hiện tại",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    OfflineBanner(message = uiState.message)
                    val lastKnown = uiState.lastKnown
                    if (lastKnown != null) {
                        CanonicalCard(canonical = lastKnown)
                    } else {
                        Text(
                            text = "Trạng thái chuyến chưa được xác nhận. Thử lại sẽ không tạo chuyến mới.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = Spacing.medium)
                        )
                    }
                    RefreshButton(onAction = onAction, text = "Thử lại")
                }
            }
            is RiderActiveTripUiState.UnknownOutcome -> {
                ActiveTripColumn(
                    title = "Chuyến đi hiện tại",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    CheckingStatusIndicator(
                        statusText = uiState.message,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val lastKnown = uiState.lastKnown
                    if (lastKnown != null) {
                        CanonicalCard(canonical = lastKnown)
                    }
                    RefreshButton(onAction = onAction, text = "Kiểm tra lại")
                }
            }
            is RiderActiveTripUiState.TripNotFound -> {
                EmptyState(
                    title = "Không có chuyến đi nào",
                    message = uiState.message,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderActiveTripUiState.Unauthorized -> {
                ErrorState(
                    title = "Phiên đã hết hạn",
                    message = uiState.message,
                    retryText = null,
                    onRetryClick = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is RiderActiveTripUiState.Inconsistent -> {
                ActiveTripColumn(
                    title = "Chuyến đi hiện tại",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    ErrorState(
                        title = "Cần kiểm tra lại trạng thái chuyến",
                        message = uiState.message,
                        retryText = "Làm mới trạng thái",
                        onRetryClick = { onAction(RiderActiveTripUiAction.Refresh) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    val lastKnown = uiState.lastKnown
                    if (lastKnown != null) {
                        CanonicalCard(canonical = lastKnown)
                    }
                }
            }
            is RiderActiveTripUiState.Canonical -> {
                ActiveTripColumn(
                    title = "Chuyến đi hiện tại",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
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
                    CanonicalCard(canonical = uiState)
                    if (uiState is RiderActiveTripUiState.Matching ||
                        uiState is RiderActiveTripUiState.Assigned ||
                        uiState is RiderActiveTripUiState.Accepted ||
                        uiState is RiderActiveTripUiState.ReadyToStart
                    ) {
                        PrimaryButton(
                            text = "Huỷ chuyến",
                            onClick = { onAction(RiderActiveTripUiAction.RequestCancel) }
                        )
                    }
                    RefreshButton(onAction = onAction)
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
            .padding(bottom = Spacing.medium),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        repeat(4) { index ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .background(
                        color = if (index < step) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        },
                        shape = CircleShape
                    )
            )
        }
    }
}

@Composable
private fun PickupPinCard(
    state: PickupPinUiState,
    modifier: Modifier = Modifier
) {
    SectionCard(
        modifier = modifier.padding(bottom = Spacing.medium),
        title = "Mã PIN đón khách",
        containerColor = MaterialTheme.colorScheme.secondaryContainer
    ) {
        when (state) {
            is PickupPinUiState.Loading -> CheckingStatusIndicator(
                statusText = "Đang tải mã PIN…",
                modifier = Modifier.fillMaxWidth()
            )
            is PickupPinUiState.Unavailable -> {
                Text(
                    text = "Chưa có mã PIN",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = "Làm mới trạng thái để thử lại. Chuyến đi của bạn vẫn đang hiện hành.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            is PickupPinUiState.Pin -> {
                Text(
                    text = formatPickupPin(state.pin),
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.semantics {
                        contentDescription = pickupPinContentDescription(state.pin)
                    }
                )
                Text(
                    text = "Hết hạn lúc: ${state.expiresAt}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = "Chia sẻ mã PIN này với tài xế khi gặp.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
private fun ActiveTripColumn(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.screenHorizontal, vertical = Spacing.large),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.Top
    ) {
        ScreenHeader(
            eyebrow = "Chuyến đi",
            title = title
        )
        Spacer(modifier = Modifier.height(Spacing.large))
        content()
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
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.medium)
    )
}

@Composable
private fun CanonicalCard(canonical: RiderActiveTripUiState.Canonical) {
    val trip = canonical.trip
    val (chipLabel, chipStyle, headline) = when (canonical) {
        is RiderActiveTripUiState.Matching ->
            Triple("Đang tìm tài xế", StatusStyle.NEUTRAL, RiderActiveTripMapper.searchLabel(canonical.trip))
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

    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusChip(label = chipLabel, style = chipStyle)
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "Vòng ${trip.matchingRound}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = headline,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        // Driver identity is shown only when the canonical snapshot
        // actually carries a current assignment (never fabricated).
        if (trip.assignedDriverId != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InitialsAvatar(initials = trip.assignedDriverId)
                Column(modifier = Modifier.padding(start = Spacing.small)) {
                    Text(
                        text = if (canonical is RiderActiveTripUiState.Recovering) {
                            "Tài xế trước"
                        } else {
                            "Tài xế"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = trip.assignedDriverId,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
        InfoRow(label = "Mã chuyến", value = trip.tripId)
        InfoRow(
            label = "Giá cước",
            value = "${trip.fareAmountMinor} ${trip.fareCurrency}"
        )
        InfoRow(
            label = "Thanh toán",
            value = if (trip.isPaymentAuthorized) "Đã xác thực" else "Đang chờ"
        )
        if (canonical is RiderActiveTripUiState.Recovering) {
            Text(
                text = "Cùng chuyến đi, cùng giá cước — không cần đặt lại.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = "Phiên bản trạng thái v${trip.statusVersion} • Vòng ${trip.matchingRound}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
