package dev.ridehailing.mobile.presentation.driver.offer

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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.presentation.designsystem.components.ActionBar
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.EmptyState
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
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
                        eyebrow = "Tài xế",
                        title = "Chuyến xe mới",
                        subtitle = "Ưu đãi hiện tại từ điều phối."
                    )
                    Spacer(modifier = Modifier.height(Spacing.large))
                    SectionCard {
                        StatusChip(
                            label = "Sẵn sàng nhận",
                            style = StatusStyle.SUCCESS
                        )
                        InfoRow(label = "Mã chuyến", value = state.offer.tripId)
                        Text(
                            text = "Kiểm tra kỹ điểm đón và lộ trình trước khi nhận chuyến.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(Spacing.medium))
                    DriverAcceptStatus(acceptState, onAccept, onReconcile, onRetryPending)
                    Spacer(modifier = Modifier.height(Spacing.medium))
                    DriverOfferActionStatus(actionState, onReject, onExpire)
                    SecondaryButton(
                        text = "Làm mới",
                        onClick = onRefresh,
                        modifier = Modifier.padding(top = Spacing.large)
                    )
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

@Composable
private fun DriverAcceptStatus(
    state: DriverAcceptUiState,
    onAccept: () -> Unit,
    onReconcile: () -> Unit,
    onRetryPending: () -> Unit
) {
    when (state) {
        DriverAcceptUiState.Unavailable -> Text(
            text = "Cần xác nhận chuyến hiện tại và phiên đăng nhập trước khi nhận.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        is DriverAcceptUiState.Ready -> PrimaryButton(text = "Nhận chuyến", onClick = onAccept)
        DriverAcceptUiState.Submitting -> Text("Đang gửi yêu cầu nhận chuyến…")
        DriverAcceptUiState.Checking -> Text("Đang kiểm tra phân công…")
        is DriverAcceptUiState.Outcome -> {
            Text(
                text = when (state.result) {
                    is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Acknowledged ->
                        "Đã ghi nhận yêu cầu nhận chuyến. Đang chờ chuyến xác nhận phân công."
                    is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Confirmed ->
                        "Đã xác nhận phân công. Quay lại Bảng điều khiển để xem chuyến hiện tại."
                    is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Unknown ->
                        "Chưa rõ kết quả nhận chuyến. Kiểm tra trạng thái trước khi thao tác tiếp."
                    dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.SessionChanged ->
                        "Phiên đã thay đổi. Đăng nhập lại và làm mới chuyến hiện tại."
                    dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Conflict ->
                        "Chuyến hoặc phân công đã thay đổi. Làm mới để kiểm tra."
                    dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Rejected ->
                        "Yêu cầu nhận chuyến bị từ chối. Làm mới để kiểm tra quyền và chuyến hiện tại."
                    else -> "Chưa có xác nhận nhận chuyến. Làm mới chuyến hiện tại."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state.result is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Unknown ||
                state.result is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Acknowledged
            ) {
                PrimaryButton(
                    text = "Kiểm tra trạng thái nhận chuyến",
                    onClick = onReconcile,
                    modifier = Modifier.padding(top = Spacing.small)
                )
            }
            if (state.result is dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult.Unknown &&
                state.retryAvailable
            ) {
                SecondaryButton(
                    text = "Thử lại yêu cầu nhận chuyến",
                    onClick = onRetryPending,
                    modifier = Modifier.padding(top = Spacing.small)
                )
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
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    ActionBar {
        SecondaryButton(
            text = "Từ chối",
            onClick = onReject,
            enabled = enabled
        )
        SecondaryButton(
            text = "Hết hạn ngay",
            onClick = onExpire,
            enabled = enabled
        )
    }
}
