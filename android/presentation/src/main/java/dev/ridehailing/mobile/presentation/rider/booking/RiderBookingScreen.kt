package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.PillShape
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import dev.ridehailing.mobile.presentation.toi.ToiBrand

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
 * canonical CreateRide state below untouched.
 *
 * Visual layer: TỚI v2 (cream paper, deep-green primary, ink type, mint accents,
 * rounded elevated cards). The theme is scoped to this screen only; the
 * ViewModel, actions, callbacks and navigation branches are unchanged.
 */
@Composable
fun RiderBookingScreenContent(
    uiState: RiderBookingUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    onNavigateToTrip: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    mapReadinessOverride: RideMapReadiness? = null
) {
    MaterialTheme(colorScheme = ToiBookingColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            when (uiState) {
                is RiderBookingUiState.Editing -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    ) {
                        ToiBookingBrandBar(
                            modifier = Modifier.padding(
                                start = Spacing.screenHorizontal,
                                end = Spacing.screenHorizontal,
                                top = Spacing.medium,
                                bottom = Spacing.small
                            )
                        )
                        MapFirstBookingForm(
                            input = uiState.input,
                            canSubmit = uiState.canSubmit,
                            onAction = onAction,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            mapReadinessOverride = mapReadinessOverride
                        )
                    }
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
                    BrandedErrorContent(contentPadding = contentPadding) {
                        ErrorState(
                            title = "Tọa độ không hợp lệ.",
                            message = uiState.message,
                            retryText = "Chỉnh sửa",
                            onRetryClick = { onAction(RiderBookingUiAction.DismissError) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
                is RiderBookingUiState.NetworkUnavailable -> {
                    NetworkUnavailableContent(
                        uiState = uiState,
                        onAction = onAction,
                        contentPadding = contentPadding
                    )
                }
                is RiderBookingUiState.Failed -> {
                    BrandedErrorContent(contentPadding = contentPadding) {
                        ErrorState(
                            title = "Không thể đặt xe",
                            message = uiState.message,
                            retryText = "Chỉnh sửa",
                            onRetryClick = { onAction(RiderBookingUiAction.DismissError) },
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
private fun SubmittingContent(contentPadding: PaddingValues) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(top = Spacing.large, bottom = Spacing.medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            ToiBookingBrandBar()
            ToiBookingHeader(
                title = "Đi đâu hôm nay?",
                subtitle = "Yêu cầu đặt xe đang được gửi đi."
            )
            SectionCard(modifier = Modifier.toiBookingCard()) {
                LoadingState(
                    message = "Đang gửi yêu cầu đặt xe…",
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                )
            }
            Spacer(modifier = Modifier.height(Spacing.small))
        }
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
            .padding(horizontal = Spacing.screenHorizontal)
            .padding(top = Spacing.large, bottom = Spacing.extraLarge),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        ToiBookingBrandBar()
        ToiBookingHeader(
            title = "Đang kiểm tra chuyến đi",
            subtitle = "Hệ thống kiểm tra lại trạng thái trên máy chủ trước khi cho phép thao tác."
        )
        SectionCard(
            modifier = Modifier.toiBookingCard(),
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
        Spacer(modifier = Modifier.height(Spacing.small))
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
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(top = Spacing.large, bottom = Spacing.medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            ToiBookingBrandBar()
            ToiBookingHeader(
                title = "Chuyến đi đã tạo",
                eyebrow = "Đặt xe",
                subtitle = "Yêu cầu đặt xe của bạn đã được ghi nhận."
            )
            StatusChip(
                label = "Đã tạo chuyến",
                style = StatusStyle.SUCCESS
            )
            SectionCard(
                modifier = Modifier.toiBookingCard(),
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
                    value = "${uiState.fareAmountMinor} ${uiState.fareCurrency}",
                    valueColor = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.height(Spacing.small))
        }
        ActionBar {
            PrimaryButton(
                text = "Xem chuyến đi",
                onClick = { onNavigateToTrip(uiState.tripId) }
            )
        }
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
            .padding(horizontal = Spacing.screenHorizontal)
            .padding(top = Spacing.large, bottom = Spacing.extraLarge),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        ToiBookingBrandBar()
        OfflineBanner(message = "Không có kết nối mạng.")
        ToiBookingHeader(
            title = "Chưa thể gửi yêu cầu",
            eyebrow = "Đặt xe",
            subtitle = "Yêu cầu của bạn vẫn được giữ nguyên; thử lại sẽ tiếp tục đúng yêu cầu đó."
        )
        SectionCard(
            modifier = Modifier.toiBookingCard(),
            title = "Chi tiết"
        ) {
            InfoRow(label = "Kết nối", value = uiState.message)
            PrimaryButton(
                text = "Thử lại",
                onClick = { onAction(RiderBookingUiAction.RetryPending) }
            )
        }
        Spacer(modifier = Modifier.height(Spacing.small))
    }
}

@Composable
private fun BrandedErrorContent(
    contentPadding: PaddingValues,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
    ) {
        ToiBookingBrandBar(
            modifier = Modifier.padding(
                start = Spacing.screenHorizontal,
                end = Spacing.screenHorizontal,
                top = Spacing.large
            )
        )
        content()
    }
}

/** Compact TỚI wordmark strip: deep-green badge, amber dot, quiet tagline. */
@Composable
private fun ToiBookingBrandBar(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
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
                    letterSpacing = (-0.4).sp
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

/** Large Vietnamese heading with a mint eyebrow pill and optional support copy. */
@Composable
private fun ToiBookingHeader(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = "Đặt xe",
    subtitle: String? = null
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (eyebrow != null) {
            Surface(
                shape = PillShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ) {
                Text(
                    text = eyebrow.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() }
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

/** Soft elevation for the white product cards over the cream page. */
private fun Modifier.toiBookingCard(elevation: Dp = 6.dp): Modifier =
    shadow(elevation = elevation, shape = CardShape, clip = false)

/**
 * Light-only TỚI booking scheme. Theme files are owned by the design-system
 * integrator, so the cream/green/ink remap is scoped to this screen.
 */
private val ToiBookingColorScheme = LightColorScheme.copy(
    primary = Color(0xFF0F7A4A),
    onPrimary = Color.White,
    primaryContainer = StatusSuccessContainer,
    onPrimaryContainer = OnStatusSuccessContainer,
    secondary = Color(0xFF0F7A4A),
    onSecondary = Color.White,
    secondaryContainer = StatusSuccessContainer,
    onSecondaryContainer = OnStatusSuccessContainer,
    background = ToiBrand.Sand,
    onBackground = ToiBrand.Ink,
    surface = Color.White,
    onSurface = ToiBrand.Ink,
    surfaceVariant = Color(0xFFF1ECE4),
    onSurfaceVariant = Color(0xFF5B6069),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF4EFE8),
    surfaceContainerHigh = Color(0xFFEDE6DD),
    surfaceContainerHighest = Color(0xFFE6DED3),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line,
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002)
)
