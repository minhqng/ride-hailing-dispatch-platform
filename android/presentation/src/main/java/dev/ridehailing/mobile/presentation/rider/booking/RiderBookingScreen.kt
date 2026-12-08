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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.ActionBar
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.PillShape
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import dev.ridehailing.mobile.presentation.rider.booking.location.AndroidRiderDeviceLocationProvider
import dev.ridehailing.mobile.presentation.rider.booking.location.hasRiderLocationPermission
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import kotlinx.coroutines.delay

/**
 * Rider Booking screen for the A-W04 CreateRide vertical (docs/05A §8.3 A-W04-M02).
 *
 * Rules:
 * - Collects [RiderBookingUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Renders canonical CreateRide semantics only: editing, submitting, checking-existing,
 *   created, validation error, network-unavailable and fail-closed failure.
 * - Never shows "create new" after an ambiguous timeout: [RiderBookingUiState.NetworkUnavailable]
 *   offers same-key retry only, never a fresh submit.
 * - Created is the W4 terminal state; a MATCHING trip opens the canonical
 *   RiderTrip search screen once so the live wait is rendered where it belongs.
 * - Coordinates are plain decimal inputs (no geocoding/routing/map validation in W4).
 *
 * A-W05 adds an explicit onward seam: the Created card offers entry into the
 * single canonical RiderTrip destination via [onNavigateToTrip]. A MATCHING
 * Created trip opens that destination once automatically so the Rider sees the
 * live search clock, stage hint and cancel action instead of a static status
 * card. Assigned/terminal states never auto-open, and returning to Booking does
 * not re-open the same Trip.
 */
@Composable
fun RiderBookingScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderBookingViewModel.Factory? = null,
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToHome: () -> Unit = {},
    viewModel: RiderBookingViewModel =
        if (viewModelFactory != null) viewModel(factory = viewModelFactory) else viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val createdState = uiState as? RiderBookingUiState.Created
    var autoOpenedTripId by rememberSaveable { mutableStateOf("") }
    var leftCreatedTripId by rememberSaveable { mutableStateOf("") }

    // A created-Trip card is a one-shot handoff, never a return destination.
    // If this screen already opened the live Trip, coming back (including the
    // Back press after a Rider cancellation) must not resurrect the
    // pre-booking "Chuyến đi đã tạo" copy; leave for Home instead. A Trip that
    // converged to CANCELLED is terminal and takes the same exit.
    LaunchedEffect(Unit) {
        val created = createdState ?: return@LaunchedEffect
        if (shouldLeaveCreatedConfirmation(created.tripId, autoOpenedTripId, created.tripState) &&
            leftCreatedTripId != created.tripId
        ) {
            leftCreatedTripId = created.tripId
            onNavigateToHome()
        }
    }

    // A just-created MATCHING trip is a live wait, not a confirmation detail.
    // Open the canonical RiderTrip screen once per Trip so the searching UI owns
    // the experience; the same screen then follows DRIVER_RESERVED/ACCEPTED and
    // terminal server states without any client-driven navigation.
    LaunchedEffect(createdState?.tripId, createdState?.tripState) {
        val created = createdState ?: return@LaunchedEffect
        if (created.tripState.equals("CANCELLED", ignoreCase = true)) {
            if (leftCreatedTripId != created.tripId) {
                leftCreatedTripId = created.tripId
                onNavigateToHome()
            }
            return@LaunchedEffect
        }
        if (!created.tripState.equals("MATCHING", ignoreCase = true)) return@LaunchedEffect
        if (autoOpenedTripId == created.tripId) return@LaunchedEffect
        autoOpenedTripId = created.tripId
        onNavigateToTrip(created.tripId)
    }

    // Production location wiring: bind the real Android adapter once and make
    // the first GPS attempt on entry. A denial is surfaced as an explicit
    // "Bật GPS" state; no coordinate is ever defaulted.
    LaunchedEffect(viewModel, context) {
        // "Đặt lại" arrives as a process-local draft. Consume it before the
        // first GPS attempt so the failed Trip's pickup is not replaced by the
        // Rider's current position, and so the form is never briefly empty.
        viewModel.onAction(RiderBookingUiAction.ConsumeRebookHandoff)
        viewModel.attachDeviceLocationProvider(
            AndroidRiderDeviceLocationProvider(context.applicationContext)
        )
        val editing = viewModel.uiState.value as? RiderBookingUiState.Editing ?: return@LaunchedEffect
        if (hasRiderLocationPermission(context)) {
            viewModel.onAction(RiderBookingUiAction.StartPickupLocation)
        } else if (editing.input.pickupLatitude.isBlank()) {
            viewModel.onAction(RiderBookingUiAction.PickupLocationPermissionDenied)
        }
    }

    // Server expiry is authoritative. Wake exactly at `expiresAt` and mark the
    // displayed quote stale; submission is blocked until "Cập nhật giá".
    val displayedQuote = ((uiState as? RiderBookingUiState.Editing)?.quote
        as? RiderQuoteUiState.Ready)?.takeIf { !it.stale }
    LaunchedEffect(
        displayedQuote?.quote?.quoteId,
        displayedQuote?.quote?.expiresAt
    ) {
        val quote = displayedQuote ?: return@LaunchedEffect
        val remainingMillis = quote.quote.expiresAt.toEpochMilli() - System.currentTimeMillis()
        if (remainingMillis > 0) delay(remainingMillis)
        viewModel.onAction(RiderBookingUiAction.QuoteExpired)
    }

    RiderBookingScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToTrip = onNavigateToTrip,
        onNavigateToHome = onNavigateToHome,
        modifier = modifier
    )
}

/**
 * Rider Booking screen for the A-W04 CreateRide vertical (docs/05A §8.3, A-W05).
 * W14 map slice: the Editing state is the owner-approved map-first booking form
 * (real OpenFreeMap map), keeping the manual coordinate fallback and every
 * canonical CreateRide state below untouched.
 *
 * Visual layer: TỚI (warm sand page, navy ink, orange action, peach accents,
 * floating white rounded cards over a full-bleed map). The theme is scoped to
 * this screen only; the ViewModel, actions and canonical CreateRide branches
 * are unchanged, with the caller supplying the explicit Home seam for a
 * terminal match failure.
 */
@Composable
fun RiderBookingScreenContent(
    uiState: RiderBookingUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToHome: () -> Unit = {},
    modifier: Modifier = Modifier,
    mapReadinessOverride: RideMapReadiness? = null
) {
    MaterialTheme(colorScheme = ToiBookingColorScheme) {
        when (val state = uiState) {
            // Map-first TỚI surface: edge-to-edge map with floating white
            // cards; the form owns its own safe-area insets.
            is RiderBookingUiState.Editing -> {
                MapFirstBookingForm(
                    input = state.input,
                    canSubmit = state.canSubmit,
                    onAction = onAction,
                    pickupLocation = state.pickupLocation,
                    destinationQuery = state.destinationQuery,
                    destinationSearch = state.destinationSearch,
                    quoteState = state.quote,
                    stopQuery = state.stopQuery,
                    stopSearch = state.stopSearch,
                    scheduledTiming = state.scheduledTiming,
                    scheduledConfirmation = state.scheduledConfirmation,
                    scheduleError = state.scheduleError,
                    isScheduling = state.isScheduling,
                    modifier = modifier.fillMaxSize(),
                    mapReadinessOverride = mapReadinessOverride
                )
            }
            else -> {
                AppScaffold(modifier = modifier) { contentPadding ->
                    when (state) {
                        is RiderBookingUiState.Submitting -> {
                            SubmittingContent(contentPadding = contentPadding)
                        }
                        is RiderBookingUiState.CheckingExistingTrip -> {
                            CheckingExistingTripContent(contentPadding = contentPadding)
                        }
                        is RiderBookingUiState.Created -> {
                            // The confirmation converges on the canonical Trip
                            // snapshot while it is on screen, so a backend
                            // MATCH_FAILED replaces the MATCHING label the
                            // creation response captured. Terminal states stop
                            // the loop - there is nothing further to wait for.
                            AutoRefreshEffect(
                                interval = CreatedTripConvergenceInterval,
                                enabled = !isTerminalTripState(state.tripState)
                            ) {
                                onAction(RiderBookingUiAction.RefreshCreatedTrip)
                            }
                            CreatedContent(
                                uiState = state,
                                onNavigateToTrip = onNavigateToTrip,
                                onNavigateToHome = onNavigateToHome,
                                onAction = onAction,
                                contentPadding = contentPadding
                            )
                        }
                        is RiderBookingUiState.ValidationError -> {
                            BrandedErrorContent(contentPadding = contentPadding) {
                                ErrorState(
                                    title = "Tọa độ không hợp lệ.",
                                    message = state.message,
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
                                uiState = state,
                                onAction = onAction,
                                contentPadding = contentPadding
                            )
                        }
                        is RiderBookingUiState.Failed -> {
                            BrandedErrorContent(contentPadding = contentPadding) {
                                ErrorState(
                                    title = "Không thể đặt xe",
                                    message = state.message,
                                    retryText = "Chỉnh sửa",
                                    onRetryClick = { onAction(RiderBookingUiAction.DismissError) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                )
                            }
                        }
                        is RiderBookingUiState.Editing -> Unit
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
                title = "Bạn muốn đi đâu?",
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
            subtitle = "Đang kết nối để xác nhận trạng thái trước khi cho phép thao tác."
        )
        SectionCard(
            modifier = Modifier.toiBookingCard(),
            title = "Đang đối chiếu chuyến đi",
            subtitle = "Không có yêu cầu trùng lặp nào được tạo."
        ) {
            CheckingStatusIndicator(statusText = "Đang kiểm tra chuyến đi hiện có…")
            Text(
                text = "Yêu cầu đặt xe có thể đã được ghi nhận. Không có yêu cầu trùng lặp nào được tạo.",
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
    onNavigateToHome: () -> Unit,
    onAction: (RiderBookingUiAction) -> Unit,
    contentPadding: PaddingValues
) {
    val terminal = isTerminalTripState(uiState.tripState)
    val cancelled = uiState.tripState.equals("CANCELLED", ignoreCase = true)
    val matchFailed = uiState.tripState.equals("MATCH_FAILED", ignoreCase = true)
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
                title = if (cancelled) "Chuyến đã huỷ" else "Chuyến đi đã tạo",
                eyebrow = "Đặt xe",
                subtitle = if (cancelled) {
                    "Yêu cầu đặt xe đã được huỷ."
                } else {
                    "Yêu cầu đặt xe của bạn đã được ghi nhận."
                }
            )
            StatusChip(
                label = when {
                    cancelled -> "Đã huỷ"
                    terminal -> "Chuyến đã kết thúc"
                    else -> "Đã tạo chuyến"
                },
                style = if (terminal) StatusStyle.WARNING else StatusStyle.SUCCESS
            )
            SectionCard(
                modifier = Modifier.toiBookingCard(),
                title = "Thông tin chuyến đi"
            ) {
                InfoRow(label = "Mã chuyến", value = uiState.tripId)
                InfoRow(
                    label = "Trạng thái",
                    value = riderCreatedTripStateLabel(uiState.tripState),
                    valueColor = MaterialTheme.colorScheme.primary
                )
                if (createdTripShowsFare(uiState.tripState)) {
                    InfoRow(
                        label = "Giá cước",
                        value = createdTripFareLabel(
                            uiState.fareAmountMinor,
                            uiState.fareCurrency
                        ),
                        valueColor = MaterialTheme.colorScheme.primary
                    )
                }
            }
            if (matchFailed) {
                Text(
                    text = "Không tìm thấy tài xế cho chuyến này. Bạn có thể đặt lại chuyến mới.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            Spacer(modifier = Modifier.height(Spacing.small))
        }
        ActionBar {
            if (matchFailed) {
                PrimaryButton(
                    text = "Đặt lại",
                    onClick = { onAction(RiderBookingUiAction.StartNewBooking) }
                )
                SecondaryButton(
                    text = "Về trang chủ",
                    onClick = onNavigateToHome
                )
            } else if (cancelled) {
                PrimaryButton(
                    text = "Đặt chuyến mới",
                    onClick = { onAction(RiderBookingUiAction.StartNewBooking) }
                )
                SecondaryButton(
                    text = "Về trang chủ",
                    onClick = onNavigateToHome
                )
            } else {
                PrimaryButton(
                    text = "Xem chuyến đi",
                    onClick = { onNavigateToTrip(uiState.tripId) }
                )
                if (terminal) {
                    SecondaryButton(
                        text = "Đặt chuyến mới",
                        onClick = { onAction(RiderBookingUiAction.StartNewBooking) }
                    )
                }
            }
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

/** Floating TỚI wordmark chip with a quiet tagline. */
@Composable
private fun ToiBookingBrandBar(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color.White,
            contentColor = ToiBrand.Navy,
            shadowElevation = 5.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .background(ToiBrand.Navy, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "t",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Black,
                    )
                }
                Text(
                    text = ToiBrand.WORDMARK,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.5).sp,
                    color = ToiBrand.Navy,
                    modifier = Modifier.padding(start = 5.dp)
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

/** Large Vietnamese heading with a peach eyebrow pill and support copy. */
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
            fontWeight = FontWeight.Black,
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

/** Soft elevation for the white product cards over the sand page. */
private fun Modifier.toiBookingCard(elevation: Dp = 6.dp): Modifier =
    shadow(elevation = elevation, shape = CardShape, clip = false)

/**
 * Light-only TỚI booking scheme: navy ink, orange action, warm sand page,
 * peach tints. Theme files are owned by the design-system integrator, so the
 * remap stays scoped to this screen.
 */
/**
 * Convergence cadence for the created-Trip confirmation. It reuses the existing
 * [AutoRefreshEffect] rather than introducing a second polling framework, runs
 * only while the screen is STARTED, and stops once the Trip is terminal.
 */
internal val CreatedTripConvergenceInterval: Duration = 5.seconds

/**
 * Vietnamese label for the canonical created-Trip state. Unknown values fall
 * through verbatim so an unrecognised server state is never re-labelled as
 * something the client believes instead.
 */
internal fun riderCreatedTripStateLabel(state: String): String = when (state.uppercase()) {
    "MATCHING" -> "Đang tìm tài xế"
    "DRIVER_RESERVED" -> "Đang giữ tài xế"
    "DRIVER_ACCEPTED" -> "Tài xế đã nhận chuyến"
    "DRIVER_ARRIVED" -> "Tài xế đã đến"
    "READY_TO_START" -> "Sẵn sàng bắt đầu"
    "IN_PROGRESS" -> "Đang di chuyển"
    "COMPLETED" -> "Đã hoàn thành"
    "CANCELLED" -> "Đã huỷ"
    "MATCH_FAILED" -> "Không tìm thấy tài xế"
    else -> state
}

/**
 * The confirmation card is a one-shot handoff, not a return destination.
 *
 * [autoOpenedTripId] is the Trip this screen already handed to the live Trip
 * destination. Returning to Booking after that handoff (including the Back
 * press after a Rider cancellation) must leave for Home instead of reviving
 * the pre-booking "Chuyến đi đã tạo" copy. A CANCELLED Trip is terminal, so it
 * can never reopen the confirmation either — even if the saved handoff id is
 * missing after process death.
 */
internal fun shouldLeaveCreatedConfirmation(
    createdTripId: String,
    autoOpenedTripId: String,
    tripState: String
): Boolean {
    if (createdTripId.isBlank()) return false
    if (autoOpenedTripId.isNotBlank() && autoOpenedTripId == createdTripId) return true
    return tripState.equals("CANCELLED", ignoreCase = true)
}

/** Shared currency formatter; never render a raw "20000 VND" pair. */
internal fun createdTripFareLabel(amountMinor: Long, currency: String): String =
    formatFareAmount(amountMinor, currency)

/** A cancelled Trip has no charge to show beside its status. */
internal fun createdTripShowsFare(tripState: String): Boolean =
    !tripState.equals("CANCELLED", ignoreCase = true)

private val ToiBookingColorScheme = LightColorScheme.copy(
    // Deep orange keeps white CTA labels above the 4.5:1 contrast gate while
    // still reading as the TỚI coral action colour.
    primary = Color(0xFFC2410C),
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = Color(0xFF7A2307),
    secondary = ToiBrand.Navy,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE7ECF6),
    onSecondaryContainer = ToiBrand.Navy,
    background = ToiBrand.Sand,
    onBackground = ToiBrand.Navy,
    surface = Color.White,
    onSurface = ToiBrand.Navy,
    surfaceVariant = ToiBrand.Sand,
    onSurfaceVariant = ToiBrand.Muted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = ToiBrand.Sand,
    surfaceContainerHigh = Color(0xFFEFE9E1),
    surfaceContainerHighest = Color(0xFFE7E0D7),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line,
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002)
)
