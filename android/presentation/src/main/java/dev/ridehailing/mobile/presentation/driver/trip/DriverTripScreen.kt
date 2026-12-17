package dev.ridehailing.mobile.presentation.driver.trip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Straight
import androidx.compose.material.icons.rounded.TurnLeft
import androidx.compose.material.icons.rounded.TurnRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupChallenge
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.chat.chatButtonLabel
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
import dev.ridehailing.mobile.presentation.designsystem.components.PAYMENT_REVIEW_DETAIL
import dev.ridehailing.mobile.presentation.designsystem.components.PAYMENT_REVIEW_TITLE
import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
import dev.ridehailing.mobile.presentation.designsystem.components.showsPaymentReviewNotice
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.driver.offer.shortTripReference
import dev.ridehailing.mobile.presentation.geocode.NominatimReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.geocode.resolvePlaceLabel
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiTripBackButton
import dev.ridehailing.mobile.presentation.toi.dialToiHotline
import dev.ridehailing.mobile.presentation.toi.ToiTripContactPill
import dev.ridehailing.mobile.presentation.toi.ToiTripHeadline
import dev.ridehailing.mobile.presentation.toi.ToiTripInfoNote
import dev.ridehailing.mobile.presentation.toi.ToiTripPaymentRow
import dev.ridehailing.mobile.presentation.toi.ToiTripProgressRail
import dev.ridehailing.mobile.presentation.toi.ToiTripRecenterButton
import dev.ridehailing.mobile.presentation.toi.ToiTripSheet
import dev.ridehailing.mobile.presentation.toi.ToiTripStatusPill
import dev.ridehailing.mobile.presentation.toi.ToiTripStops
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import dev.ridehailing.mobile.presentation.toi.rememberToiSheetState
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableStateOf

/**
 * Driver Trip execution screen (docs/05D §14, D-W10-01 through D-W10-10).
 *
 * Rules:
 * - Collects [DriverTripUiState] with lifecycle awareness.
 * - StartRide is disabled until READY_TO_START, payment authorized, and pickup verified (RHI-022).
 * - Authoritative local tracking state is rendered during IN_PROGRESS.
 * - COMPLETED displays truthful payment receipt status without synthetic operation keys (RHI-023).
 * - Pickup PIN entry is wired to the server-authoritative W12 verify endpoint; Start remains
 *   disabled until the server confirms verification.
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
    onNavigateBack: () -> Unit = {},
    onNavigateToChat: (String) -> Unit = {},
    onNavigateHome: () -> Unit = onNavigateBack
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val chatUnreadCount by viewModel.chatUnreadCount.collectAsStateWithLifecycle()
    val canStart = viewModel.canStartTrip
    val canComplete = viewModel.canCompleteTrip
    val canReportUnable = viewModel.canReportUnableToPickup
    val canMarkArrived = viewModel.canMarkArrived
    val lifecycleOwner = LocalLifecycleOwner.current

    // Voice guidance lives above the state switch so the TTS engine and its
    // once-per-maneuver memory survive Accepted → ReadyToStart → InProgress.
    val guidance = uiState.guidanceDisplay()
    var guidanceMuted by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val voiceGuidance = remember { DriverTripVoiceGuidance(context) }
    DisposableEffect(voiceGuidance) {
        onDispose { voiceGuidance.release() }
    }
    LaunchedEffect(guidance?.maneuverKey, guidance?.instruction, guidanceMuted) {
        if (guidance == null || guidanceMuted) {
            voiceGuidance.stop()
        } else {
            voiceGuidance.speak(guidance.maneuverKey, guidance.instruction)
        }
    }

    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                viewModel.onAction(DriverTripUiAction.PollChatUnread)
                delay(CHAT_UNREAD_POLL_INTERVAL_MS)
            }
        }
    }

    BackHandler(enabled = uiState is DriverTripUiState.Superseded) {
        viewModel.onAction(DriverTripUiAction.AcknowledgeSuperseded(onNavigateBack))
    }

    // A pre-accept reservation is an offer, not a Trip to execute. Driver Home
    // resumes DRIVER_RESERVED/ON_TRIP trips automatically, so this screen can
    // be opened for a Trip the Driver has not accepted yet. Hand the foreground
    // straight back: Home's offer discovery then shows the pending offer
    // instead of leaving the Driver on a dead-end Trip surface.
    LaunchedEffect(uiState is DriverTripUiState.AwaitingAcceptance) {
        if (uiState is DriverTripUiState.AwaitingAcceptance) onNavigateBack()
    }

    // The same hand-back applies when the authority has no Trip for this Driver
    // yet (a held reservation that is not accepted, or an offer just declined).
    val notAssigned = (uiState as? DriverTripUiState.Error)?.message == DRIVER_TRIP_NOT_ASSIGNED_MESSAGE
    LaunchedEffect(notAssigned) {
        if (notAssigned) onNavigateBack()
    }

    DriverTripScreenContent(
        uiState = uiState,
        canStart = canStart,
        canComplete = canComplete,
        onAction = viewModel::onAction,
        onNavigateBack = onNavigateBack,
        onNavigateHome = onNavigateHome,
        onNavigateToChat = onNavigateToChat,
        modifier = modifier,
        canReportUnable = canReportUnable,
        canMarkArrived = canMarkArrived,
        chatUnreadCount = chatUnreadCount,
        onChatOpened = { viewModel.onAction(DriverTripUiAction.ClearChatUnread) },
        guidanceMuted = guidanceMuted,
        onToggleGuidanceMuted = { guidanceMuted = !guidanceMuted }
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
    canComplete: Boolean = true,
    canMarkArrived: Boolean = false,
    onNavigateToChat: (String) -> Unit = {},
    chatUnreadCount: Int = 0,
    onChatOpened: () -> Unit = {},
    onNavigateHome: () -> Unit = onNavigateBack,
    guidanceMuted: Boolean = false,
    onToggleGuidanceMuted: () -> Unit = {}
) {
    val guidance = uiState.guidanceDisplay()
    val primaryAction = DriverTripPresentation.primaryAction(
        state = uiState,
        canStart = canStart,
        canComplete = canComplete,
        canMarkArrived = canMarkArrived
    )
    val showUnable = uiState is DriverTripUiState.Accepted ||
        uiState is DriverTripUiState.ReadyToStart

    MaterialTheme(colorScheme = ToiTripColorScheme) {
        AppScaffold(
            modifier = modifier.imePadding(),
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (primaryAction != null) {
                    TripActionBar(
                        primaryText = primaryAction.text,
                        primaryEnabled = primaryAction.enabled,
                        onPrimaryClick = {
                            when (primaryAction.kind) {
                                DriverTripPresentation.PrimaryKind.ARRIVE ->
                                    onAction(DriverTripUiAction.ConfirmArrival)
                                DriverTripPresentation.PrimaryKind.START ->
                                    onAction(DriverTripUiAction.StartRide)
                                DriverTripPresentation.PrimaryKind.COMPLETE ->
                                    onAction(DriverTripUiAction.CompleteRide)
                                DriverTripPresentation.PrimaryKind.WAIT -> Unit
                            }
                        },
                        secondaryText = if (showUnable) "Không thể đón khách" else null,
                        secondaryEnabled = canReportUnable,
                        onSecondaryClick = if (showUnable) {
                            { onAction(DriverTripUiAction.RequestUnableToPickup) }
                        } else {
                            null
                        }
                    )
                } else if (uiState is DriverTripUiState.Completed) {
                    // Completed-trip legal next actions are always reachable:
                    // the go-offline exit keeps its exact behavior, and the
                    // secondary affordance is navigation-only — it never
                    // changes availability or any other server state.
                    TripActionBar(
                        primaryText = "Tắt nhận chuyến & kết thúc",
                        primaryEnabled = true,
                        onPrimaryClick = {
                            onAction(DriverTripUiAction.DriverGoOffline(onNavigateBack))
                        },
                        secondaryText = "Về màn hình chính",
                        onSecondaryClick = onNavigateHome,
                        primaryTestTag = "driver_trip_completed_go_offline_button",
                        secondaryTestTag = "driver_trip_completed_home_button"
                    )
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
                        message = "Đang bắt đầu chuyến…",
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.Completing -> {
                    ToiTripLoadingState(
                        message = "Đang hoàn thành chuyến…",
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.ReportingUnableToPickup -> {
                    ToiTripLoadingState(
                        message = "Đang báo không thể đón…",
                        modifier = Modifier.padding(contentPadding)
                    )
                }
                is DriverTripUiState.AwaitingAcceptance -> {
                    AwaitingAcceptanceContent(
                        onRefresh = { onAction(DriverTripUiAction.Refresh) },
                        onNavigateBack = onNavigateBack,
                        modifier = Modifier.statusBarsPadding().padding(contentPadding)
                    )
                }
                is DriverTripUiState.Accepted -> {
                    val copy = DriverTripPresentation.copy(uiState)
                    if (copy != null) {
                        ActiveTripLayout(
                            trip = uiState.trip,
                            copy = copy,
                            pickupVerification = uiState.pickupVerificationState,
                            pickupPin = uiState.pickupPin,
                            onPinChanged = { onAction(DriverTripUiAction.PinChanged(it)) },
                            onPinSubmit = { onAction(DriverTripUiAction.PinSubmit) },
                            hasArrived = uiState.hasArrived,
                            routePoints = uiState.routePoints,
                            routeState = uiState.routeState,
                            guidance = guidance,
                            guidanceMuted = guidanceMuted,
                            onToggleGuidanceMuted = onToggleGuidanceMuted,
                            onRetryRoute = { onAction(DriverTripUiAction.RetryRoute) },
                            onChatClick = {
                                onChatOpened()
                                onNavigateToChat(uiState.trip.tripId)
                            },
                            chatUnreadCount = chatUnreadCount,
                            onNavigateBack = onNavigateBack,
                            modifier = Modifier.padding(contentPadding)
                        )
                    }
                    if (uiState.showUnableConfirmation) {
                        UnableToPickupConfirmationDialog(
                            onConfirm = { onAction(DriverTripUiAction.ConfirmUnableToPickup) },
                            onDismiss = { onAction(DriverTripUiAction.DismissUnableToPickupConfirmation) }
                        )
                    }
                }
                is DriverTripUiState.ReadyToStart -> {
                    val copy = DriverTripPresentation.copy(uiState)
                    if (copy != null) {
                        ActiveTripLayout(
                            trip = uiState.trip,
                            copy = copy,
                            pickupVerification = uiState.pickupVerificationState,
                            pickupPin = uiState.pickupPin,
                            onPinChanged = { onAction(DriverTripUiAction.PinChanged(it)) },
                            onPinSubmit = { onAction(DriverTripUiAction.PinSubmit) },
                            hasArrived = uiState.hasArrived,
                            canMarkArrived = uiState.canMarkArrived,
                            onConfirmArrival = { onAction(DriverTripUiAction.ConfirmArrival) },
                            routePoints = uiState.routePoints,
                            routeState = uiState.routeState,
                            guidance = guidance,
                            guidanceMuted = guidanceMuted,
                            onToggleGuidanceMuted = onToggleGuidanceMuted,
                            onRetryRoute = { onAction(DriverTripUiAction.RetryRoute) },
                            onChatClick = {
                                onChatOpened()
                                onNavigateToChat(uiState.trip.tripId)
                            },
                            chatUnreadCount = chatUnreadCount,
                            onNavigateBack = onNavigateBack,
                            modifier = Modifier.padding(contentPadding)
                        )
                    }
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
                            "Theo dõi: Đang khởi động",
                            StatusStyle.WARNING,
                            "Đang khởi động dịch vụ vị trí nền…"
                        )
                        is TrackingState.Stopping -> Triple(
                            "Theo dõi: Đang dừng",
                            StatusStyle.WARNING,
                            "Đang dừng dịch vụ vị trí nền…"
                        )
                        is TrackingState.RecoveryRequired -> Triple(
                            "Theo dõi: Cần khôi phục",
                            StatusStyle.ERROR,
                            "Cần khôi phục dịch vụ vị trí nền: ${tracking.reason}"
                        )
                        is TrackingState.Error -> Triple(
                            "Theo dõi: Lỗi",
                            StatusStyle.ERROR,
                            "Lỗi dịch vụ vị trí nền: ${tracking.message}"
                        )
                        is TrackingState.Stopped -> Triple(
                            "Theo dõi: Đã tắt",
                            StatusStyle.WARNING,
                            "Theo dõi vị trí đang tắt. Vị trí tài xế không được tải lên."
                        )
                    }

                    val copy = DriverTripPresentation.copy(uiState)
                    if (copy != null) {
                        ActiveTripLayout(
                            trip = uiState.trip,
                            copy = copy,
                            pickupVerification = null,
                            trackingLabel = trackingLabel,
                            trackingNotice = trackingNotice,
                            routePoints = uiState.routePoints,
                            routeState = uiState.routeState,
                            guidance = guidance,
                            guidanceMuted = guidanceMuted,
                            onToggleGuidanceMuted = onToggleGuidanceMuted,
                            onRetryRoute = { onAction(DriverTripUiAction.RetryRoute) },
                            onChatClick = {
                                onChatOpened()
                                onNavigateToChat(uiState.trip.tripId)
                            },
                            chatUnreadCount = chatUnreadCount,
                            onNavigateBack = onNavigateBack,
                            modifier = Modifier.padding(contentPadding)
                        )
                    }
                }
                is DriverTripUiState.Completed -> {
                    CompletedTripContent(
                        uiState = uiState,
                        onAction = onAction,
                        modifier = Modifier.statusBarsPadding().padding(contentPadding)
                    )
                }
                is DriverTripUiState.Superseded -> {
                    SupersededTripContent(
                        uiState = uiState,
                        onAcknowledge = {
                            onAction(DriverTripUiAction.AcknowledgeSuperseded(onNavigateBack))
                        },
                        modifier = Modifier.statusBarsPadding().padding(contentPadding)
                    )
                }
                is DriverTripUiState.Conflict -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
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
                        // Reconciliation can legitimately keep returning the
                        // same authoritative state (for example a matching Trip
                        // that is not this Driver's). The Driver must always be
                        // able to return to the dashboard instead of being
                        // trapped here.
                        SecondaryButton(
                            text = "Quay lại bảng điều khiển",
                            onClick = onNavigateBack,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.screenHorizontal)
                                .padding(bottom = Spacing.large)
                                .testTag("driver_trip_conflict_back_button")
                        )
                    }
                }
                is DriverTripUiState.UnknownOutcome -> {
                    UnknownOutcomeContent(
                        uiState = uiState,
                        onReconcile = { onAction(DriverTripUiAction.ReconcileUnknown) },
                        modifier = Modifier.statusBarsPadding().padding(contentPadding)
                    )
                }
                is DriverTripUiState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(contentPadding)
                    ) {
                        ToiTripBrandBar(
                            modifier = Modifier
                                .padding(horizontal = Spacing.screenHorizontal)
                                .padding(top = Spacing.large)
                        )
                        ErrorState(
                            message = uiState.lastKnownTrip?.let {
                                "${uiState.message}\nMã chuyến đã xác nhận: ${shortTripReference(it.tripId)}."
                            } ?: uiState.message,
                            // A refusal the Driver cannot fix by trying again (an
                            // unavailable capability, a closed window) must not offer
                            // Retry: re-reading the same Trip cannot change the answer.
                            onRetryClick = if (uiState.canRetry) {
                                { onAction(DriverTripUiAction.Refresh) }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                        SecondaryButton(
                            text = "Quay lại bảng điều khiển",
                            onClick = onNavigateBack,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.screenHorizontal)
                                .padding(bottom = Spacing.large)
                                .testTag("driver_trip_error_back_button")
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
    onSecondaryClick: (() -> Unit)? = null,
    primaryTestTag: String = "driver_trip_primary_button",
    secondaryTestTag: String = "driver_trip_unable_button"
) {
    // Keep the sticky actions readable on tablets.
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 20.dp
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(
                        start = Spacing.screenHorizontal,
                        end = Spacing.screenHorizontal,
                        top = 12.dp,
                        bottom = 16.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                PrimaryButton(
                    text = primaryText,
                    onClick = onPrimaryClick,
                    enabled = primaryEnabled,
                    modifier = Modifier.testTag(primaryTestTag)
                )
                if (secondaryText != null && onSecondaryClick != null) {
                    SecondaryButton(
                        text = secondaryText,
                        onClick = onSecondaryClick,
                        enabled = secondaryEnabled,
                        modifier = Modifier.testTag(secondaryTestTag)
                    )
                }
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
    copy: DriverTripPresentation.Copy,
    pickupVerification: PickupVerificationState?,
    modifier: Modifier = Modifier,
    pickupPin: DriverTripUiState.PickupPinUiState = DriverTripUiState.PickupPinUiState(),
    onPinChanged: (String) -> Unit = {},
    onPinSubmit: () -> Unit = {},
    hasArrived: Boolean = false,
    canMarkArrived: Boolean = false,
    onConfirmArrival: () -> Unit = {},
    trackingLabel: String? = null,
    trackingNotice: String? = null,
    routePoints: List<GeoPoint> = emptyList(),
    routeState: DriverTripUiState.DriverTripRouteState = DriverTripUiState.DriverTripRouteState.Idle,
    guidance: DriverGuidanceDisplay? = null,
    guidanceMuted: Boolean = false,
    onToggleGuidanceMuted: () -> Unit = {},
    onRetryRoute: () -> Unit = {},
    onChatClick: (() -> Unit)? = null,
    chatUnreadCount: Int = 0,
    onNavigateBack: () -> Unit = {}
) {
    var recenterSignal by remember(trip.tripId) { mutableIntStateOf(0) }
    val sheetState = rememberToiSheetState()

    // The canonical Trip carries coordinates, not address strings. Resolve the
    // authoritative endpoints exactly like the offer sheet does: the snapshot
    // label wins, otherwise the real reverse-geocoded address, otherwise an
    // explicit "updating" row. A stop row must never render blank.
    val reverseGeocoder = remember { NominatimReverseGeocoder() }
    var pickupAddressState by remember(trip.pickup, trip.pickupLabel) {
        mutableStateOf<PlaceLabelUiState>(
            if (trip.pickupLabel.isNullOrBlank()) PlaceLabelUiState.Loading
            else PlaceLabelUiState.Unavailable
        )
    }
    var dropoffAddressState by remember(trip.dropoff, trip.dropoffLabel) {
        mutableStateOf<PlaceLabelUiState>(
            if (trip.dropoffLabel.isNullOrBlank()) PlaceLabelUiState.Loading
            else PlaceLabelUiState.Unavailable
        )
    }
    LaunchedEffect(trip.pickup, trip.dropoff, trip.pickupLabel, trip.dropoffLabel) {
        val needsPickup = trip.pickupLabel.isNullOrBlank() ||
            trip.pickupLabel?.trim()
                ?.equals(DriverTripPresentation.PICKUP_FALLBACK, ignoreCase = true) == true
        val needsDropoff = trip.dropoffLabel.isNullOrBlank() ||
            trip.dropoffLabel?.trim()
                ?.equals(DriverTripPresentation.DROPOFF_FALLBACK, ignoreCase = true) == true
        pickupAddressState = if (needsPickup) PlaceLabelUiState.Loading else PlaceLabelUiState.Unavailable
        dropoffAddressState = if (needsDropoff) PlaceLabelUiState.Loading else PlaceLabelUiState.Unavailable
        // Sequential on purpose: the public geocoder is rate-limited.
        if (needsPickup) {
            pickupAddressState = resolvePlaceLabel(reverseGeocoder, trip.pickup)
        }
        if (needsDropoff) {
            dropoffAddressState = resolvePlaceLabel(reverseGeocoder, trip.dropoff)
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val pinRequired = pickupVerification?.toPresentation()?.isVerified == false
        // Keep the confirmation controls and map overlays from competing with
        // the PIN entry when the numeric keyboard is open.
        val mapHeight = when {
            imeVisible -> 0.dp
            pinRequired -> (maxHeight - 310.dp).coerceIn(0.dp, maxHeight * 0.48f)
            else -> (maxHeight * 0.56f).coerceAtLeast(190.dp).coerceAtMost(maxHeight * 0.72f)
        }
        // The sheet only moves when there is a map to reveal and no PIN entry in
        // progress: collapsing mid-verification would hide the keypad, and an
        // open keyboard already owns the vertical space.
        val sheetMovable = !imeVisible && mapHeight > 0.dp && !pinRequired
        val sheetMaxHeight = (maxHeight - mapHeight.coerceAtMost(maxHeight - 260.dp))
            .coerceAtLeast(260.dp)
        LaunchedEffect(trip.tripId) { sheetState.snapTo(1f) }
        val mapCenter = GeoPoint(
            latitude = (trip.pickup.latitude + trip.dropoff.latitude) / 2.0,
            longitude = (trip.pickup.longitude + trip.dropoff.longitude) / 2.0,
        )
        val recenterTarget = if (copy.progressStep >= 2) trip.dropoff else trip.pickup

        Column(modifier = Modifier.fillMaxSize()) {
            if (mapHeight > 0.dp) Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                RideMap(
                    pickup = trip.pickup,
                    dropoff = trip.dropoff,
                    onMapTap = {},
                    contentDescription = "Bản đồ chuyến đi hiện tại của tài xế.",
                    route = routePoints,
                    initialCenter = mapCenter,
                    initialZoom = 12.8,
                    recenterTarget = recenterTarget,
                    recenterSignal = recenterSignal,
                    recenterZoom = 15.0,
                    attributionBottomPadding = 10.dp,
                    modifier = Modifier.fillMaxSize()
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.88f),
                                    Color.White.copy(alpha = 0.28f),
                                    Color.Transparent
                                )
                            )
                        )
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    ToiTripBackButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.align(Alignment.TopStart)
                    )
                    ToiTripStatusPill(
                        status = copy.pillStatus,
                        detail = copy.pillDetail,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 52.dp)
                    )
                }

                when (routeState) {
                    DriverTripUiState.DriverTripRouteState.Loading -> DriverMapRouteChip(
                        text = "Đang tải lộ trình…",
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 14.dp, bottom = 14.dp)
                    )
                    DriverTripUiState.DriverTripRouteState.Unavailable -> DriverMapRouteChip(
                        text = "Chưa tải được lộ trình — chỉ hiển thị điểm đón/đến. Chạm để thử lại.",
                        onClick = onRetryRoute,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 14.dp, bottom = 14.dp)
                    )
                    DriverTripUiState.DriverTripRouteState.Idle,
                    DriverTripUiState.DriverTripRouteState.Loaded -> Unit
                }

                ToiTripRecenterButton(
                    onClick = { recenterSignal++ },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 14.dp, bottom = 14.dp)
                )
            }

            if (guidance != null) {
                DriverGuidanceBanner(
                    guidance = guidance,
                    muted = guidanceMuted,
                    onToggleMute = onToggleGuidanceMuted,
                    modifier = Modifier
                        .then(if (mapHeight == 0.dp) Modifier.statusBarsPadding() else Modifier)
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }

            ToiTripSheet(
                state = sheetState,
                peekHeight = if (pinRequired) PIN_SHEET_PEEK_HEIGHT else SHEET_PEEK_HEIGHT,
                maxHeight = sheetMaxHeight,
                modifier = if (mapHeight == 0.dp) Modifier.statusBarsPadding() else Modifier,
                dragEnabled = sheetMovable,
                showHandle = sheetMovable,
                // Narrowed so copy-only transitions (e.g. the PIN-verified
                // subtitle change) do not yank the sheet's scroll to the top;
                // only a new trip or a progress-step change resets it.
                resetKey = trip.tripId to copy.progressStep
            ) {
                ToiTripHeadline(headline = copy.headline, subtitle = copy.subtitle)

                if (pickupVerification != null) {
                    PickupVerificationCard(
                        state = pickupVerification,
                        pin = pickupPin,
                        onPinChanged = onPinChanged,
                        onPinSubmit = onPinSubmit
                    )
                }

                DriverCustomerCard(
                    trip = trip,
                    onChatClick = onChatClick,
                    chatUnreadCount = chatUnreadCount
                )

                ToiTripProgressRail(currentStep = copy.progressStep)

                if (trackingLabel != null) {
                    TrackingNoteCard(
                        label = trackingLabel,
                        notice = trackingNotice.orEmpty()
                    )
                }

                ToiTripStops(
                    pickupValue = DriverTripPresentation.pickupAddress(trip, pickupAddressState),
                    dropoffValue = DriverTripPresentation.dropoffAddress(trip, dropoffAddressState)
                )

                ToiTripPaymentRow(
                    methodLabel = DriverTripPresentation.paymentLabel(trip),
                    fareLabel = DriverTripPresentation.fareLabel(trip)
                )

                if (!hasArrived) {
                    // The documented Arrive command stays reachable in the
                    // pre-start state even when payment already authorized the
                    // trip: without it the sheet would claim an arrival the
                    // server never recorded, and the durable `arrived_at` effect
                    // would have no legal user path.
                    SecondaryButton(
                        text = "Đã đến điểm đón",
                        onClick = onConfirmArrival,
                        enabled = canMarkArrived,
                        modifier = Modifier.testTag("driver_trip_mark_arrived_button"),
                    )
                    ToiTripInfoNote(
                        text = "Chỉ xác nhận khi bạn đã tới điểm hẹn. Hệ thống ghi nhận giờ đến."
                    )
                }
                ToiTripInfoNote(
                    text = "Không thể đón khách nếu không liên lạc được với khách."
                )
            }
        }
    }
}

/**
 * Compact turn-by-turn banner above the bottom sheet. It renders only from a
 * loaded real route with a live fix; no route means no banner and no speech.
 */
@Composable
private fun DriverGuidanceBanner(
    guidance: DriverGuidanceDisplay,
    muted: Boolean,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("driver_trip_guidance_banner"),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Navy,
        contentColor = Color.White,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = when (guidance.direction) {
                    ManeuverDirection.LEFT -> Icons.Rounded.TurnLeft
                    ManeuverDirection.RIGHT -> Icons.Rounded.TurnRight
                    ManeuverDirection.STRAIGHT -> Icons.Rounded.Straight
                },
                contentDescription = null,
                tint = ToiBrand.AmberBright,
                modifier = Modifier.size(26.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = guidance.instruction,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2
                )
                Text(
                    text = "Còn ${formatGuidanceDistance(guidance.remainingDistanceMeters)} · " +
                        guidanceEtaLabel(guidance.etaMinutes),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1
                )
            }
            IconButton(
                onClick = onToggleMute,
                modifier = Modifier.testTag("driver_trip_guidance_mute")
            ) {
                Icon(
                    imageVector = if (muted) {
                        Icons.AutoMirrored.Rounded.VolumeOff
                    } else {
                        Icons.AutoMirrored.Rounded.VolumeUp
                    },
                    contentDescription = if (muted) {
                        "Bật hướng dẫn bằng giọng nói"
                    } else {
                        "Tắt hướng dẫn bằng giọng nói"
                    },
                    tint = Color.White
                )
            }
        }
    }
}

/**
 * Honest route availability chip. A failed read keeps the marker-only map and
 * offers an explicit retry instead of inventing a straight line.
 */
@Composable
private fun DriverMapRouteChip(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Surface(
        modifier = modifier
            .padding(end = 64.dp)
            .clickable(enabled = onClick != null) { onClick?.invoke() },
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.94f),
        contentColor = ToiBrand.Navy,
        shadowElevation = 3.dp
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .testTag("driver_trip_route_status")
        )
    }
}

/**
 * Customer card. TỚI does not expose passenger identity or phone to the
 * Driver, so the card shows only the brand label plus real fare/payment and
 * the existing chat entry. The call action dials the TỚI hotline instead of
 * exposing a passenger number.
 */
@Composable
private fun DriverCustomerCard(
    trip: DriverTripUiState.ActiveDriverTripInfo,
    onChatClick: (() -> Unit)?,
    chatUnreadCount: Int,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .background(ToiBrand.Navy, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(25.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                ) {
                    Text(
                        text = "Khách TỚI",
                        style = MaterialTheme.typography.titleMedium,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${DriverTripPresentation.fareLabel(trip)} · " +
                            DriverTripPresentation.paymentLabel(trip),
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ToiTripContactPill(
                    icon = Icons.Rounded.Phone,
                    text = "Gọi tổng đài TỚI",
                    enabled = true,
                    onClick = { dialToiHotline(context) },
                    modifier = Modifier.weight(1f)
                )
                ToiTripContactPill(
                    icon = Icons.Rounded.ChatBubble,
                    text = if (chatUnreadCount > 0) "Nhắn tin ($chatUnreadCount)" else "Nhắn tin",
                    enabled = onChatClick != null,
                    onClick = { onChatClick?.invoke() },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun TrackingNoteCard(
    label: String,
    notice: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ToiBrand.Sand
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            if (notice.isNotBlank()) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }
    }
}

@Composable
private fun PickupVerificationCard(
    state: PickupVerificationState,
    pin: DriverTripUiState.PickupPinUiState,
    onPinChanged: (String) -> Unit,
    onPinSubmit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val verification = state.toPresentation()
    val focusManager = LocalFocusManager.current
    val style = when (verification.status) {
        PickupVerificationUiStatus.VERIFIED -> StatusStyle.SUCCESS
        PickupVerificationUiStatus.WRONG,
        PickupVerificationUiStatus.LOCKED,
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
    val failedState = state as? PickupVerificationState.Failed
    val lockedState = state as? PickupVerificationState.Locked
    val pinErrorText = when (val error = pin.error) {
        is DriverTripUiState.PickupPinError.Invalid -> buildString {
            append("Mã PIN không đúng.")
            (error.attemptsRemaining ?: pin.attemptsRemaining)?.let {
                append(" Còn $it lần thử.")
            }
        }
        DriverTripUiState.PickupPinError.Expired ->
            "Mã PIN đã hết hạn. Đang làm mới mã PIN…"
        DriverTripUiState.PickupPinError.Revoked ->
            "Hãy làm mới chuyến để nhận mã PIN mới."
        is DriverTripUiState.PickupPinError.Locked ->
            error.retryAfterSeconds?.let { "Thử lại sau $it giây." }
                ?: "Vui lòng thử lại sau."
        is DriverTripUiState.PickupPinError.StaleAssignment -> error.message
        is DriverTripUiState.PickupPinError.Failed -> error.message
        null -> when {
            failedState?.remainingAttempts != null ->
                "Còn ${failedState.remainingAttempts} lần thử."
            lockedState?.retryAfterSeconds != null ->
                "Thử lại sau ${lockedState.retryAfterSeconds} giây."
            else -> null
        }
    }
    val pinSupportingText = when (verification.status) {
        PickupVerificationUiStatus.SUBMITTING -> "Đang gửi mã PIN…"
        PickupVerificationUiStatus.EDITING,
        PickupVerificationUiStatus.WRONG -> "Nhập đủ ${PickupChallenge.PIN_DIGITS} chữ số để gửi."
        else -> "Mã PIN mới sẽ khả dụng sau khi chuyến được làm mới."
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = if (verification.isVerified) ToiBrand.Mint else ToiBrand.Sand,
        border = BorderStroke(
            width = 1.dp,
            color = if (verification.isVerified) {
                ToiBrand.Teal.copy(alpha = 0.28f)
            } else {
                ToiBrand.Line
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(
                            color = if (verification.isVerified) ToiBrand.Teal else Color.White,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = if (verification.isVerified) Color.White else ToiBrand.Teal,
                        modifier = Modifier.size(20.dp)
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
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Mã PIN do hành khách cung cấp cho chuyến này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }
            StatusChip(
                label = chipLabel,
                style = style,
                modifier = Modifier.testTag("pickup_verification_status")
            )
            Text(
                text = verification.supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.testTag("pickup_verification_message")
            )
            if (!verification.isVerified) {
                PickupPinEntry(
                    expectedLength = PickupChallenge.PIN_DIGITS,
                    onSubmit = { onPinSubmit() },
                    resetKey = state,
                    enabled = verification.acceptsPinEntry && !pin.isSubmitting,
                    errorMessage = pinErrorText,
                    supportingText = pinSupportingText,
                    value = pin.digits,
                    onValueChange = { digits ->
                        // The last digit triggers verification and removes the field.
                        // Release focus first so a trailing Enter cannot activate
                        // the next focusable control (the hotline).
                        if (digits.length == PickupChallenge.PIN_DIGITS) {
                            focusManager.clearFocus(force = true)
                        }
                        onPinChanged(digits)
                    },
                    isSubmitting = pin.isSubmitting
                )
            }
        }
    }
}

@Composable
private fun CompletedTripContent(
    uiState: DriverTripUiState.Completed,
    onAction: (DriverTripUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val (payLabel, payStyle) = when (uiState.paymentState) {
        is PaymentReceiptState.Captured -> "Thanh toán: Đã thanh toán (mô phỏng)" to StatusStyle.SUCCESS
        is PaymentReceiptState.OnlinePaid -> "Thanh toán: Đã thanh toán online" to StatusStyle.SUCCESS
        is PaymentReceiptState.CashPendingCollection -> "Thanh toán: Chờ thu tiền mặt" to StatusStyle.NEUTRAL
        is PaymentReceiptState.CashCollected -> "Thanh toán: Đã thu tiền mặt" to StatusStyle.SUCCESS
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
            // Truthful copy: the driver is still receiving new trips; the
            // legal next actions (go offline, or return to Home and stay
            // online) are always reachable in the sticky bar below.
            subtitle = "Bạn có thể quay về màn hình chính."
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
                // Prepaid sandbox trip: cash was never due, so the driver gets
                // a read-only acknowledgement instead of the cash card.
                if (uiState.trip.onlinePaid) {
                    StatusChip(
                        label = "Khách đã trả online",
                        style = StatusStyle.SUCCESS,
                        modifier = Modifier.testTag("driver_online_paid_chip")
                    )
                }
                // Additional, subordinate payment-review state. The money chip
                // above keeps whatever the server reported as the money truth.
                if (showsPaymentReviewNotice(uiState.trip.paymentReviewRequired)) {
                    StatusChip(
                        label = PAYMENT_REVIEW_TITLE,
                        style = StatusStyle.WARNING,
                        modifier = Modifier.testTag("driver_payment_review_chip")
                    )
                }
            }
        }
        if (showsPaymentReviewNotice(uiState.trip.paymentReviewRequired)) {
            Text(
                text = PAYMENT_REVIEW_DETAIL,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard(title = "Tổng kết chuyến") {
            InfoRow(label = "Mã chuyến", value = shortTripReference(uiState.trip.tripId))
            InfoRow(
                label = "Cước hành khách (gộp)",
                value = formatFareAmount(uiState.trip.fareAmountMinor, uiState.trip.fareCurrency)
            )
            Text(
                text = "Xem thu nhập ước tính sau thuế và hoa hồng trong tab Thu nhập.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        uiState.cashCollection?.let { cashState ->
            CashCollectionCard(
                trip = uiState.trip,
                cashState = cashState,
                onRequestConfirm = { onAction(DriverTripUiAction.RequestCashCollectionConfirm) },
                onConfirm = { onAction(DriverTripUiAction.ConfirmCashCollection) },
                onDismiss = { onAction(DriverTripUiAction.DismissCashCollectionConfirm) },
                onRetry = { onAction(DriverTripUiAction.RequestCashCollectionConfirm) },
                onRefresh = { onAction(DriverTripUiAction.Refresh) }
            )
        }

        Spacer(modifier = Modifier.height(Spacing.small))
    }
}

/**
 * Shows the frozen fare and asks for a deliberate driver confirmation.
 *
 * UX rules: the authoritative amount is displayed before the driver acts;
 * the confirm action is deliberate (dialog); duplicate clicks are ignored
 * while [DriverTripUiState.CashCollectionUiState.Submitting] is in flight;
 * failures show the typed message with a retry that re-sends the SAME
 * idempotent operation; a durable attestation renders as "tài xế xác nhận",
 * never as a system capture.
 */
@Composable
private fun CashCollectionCard(
    trip: DriverTripUiState.ActiveDriverTripInfo,
    cashState: DriverTripUiState.CashCollectionUiState,
    onRequestConfirm: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit
) {
    SectionCard(title = "Thu tiền mặt") {
        if (cashState is DriverTripUiState.CashCollectionUiState.Confirmed) {
            cashState.collectedAmountMinor?.let { amount ->
                InfoRow(label = "Số tiền tài xế xác nhận đã thu", value = formatFareAmount(amount, trip.fareCurrency))
            }
        } else {
            InfoRow(label = "Số tiền cần thu", value = formatFareAmount(trip.fareAmountMinor, trip.fareCurrency))
            Text(
                text = "Số tiền cần thu chỉ gồm cước chuyến đi. Khách có thể gửi tip ngoài ứng dụng.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        when (cashState) {
            is DriverTripUiState.CashCollectionUiState.Idle -> {
                PrimaryButton(
                    text = "Đã thu tiền mặt",
                    onClick = onRequestConfirm,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("driver_cash_collect_request_button")
                )
            }
            is DriverTripUiState.CashCollectionUiState.AwaitingConfirmation -> {
                CashCollectionConfirmationDialog(
                    amountText = formatFareAmount(trip.fareAmountMinor, trip.fareCurrency),
                    onConfirm = onConfirm,
                    onDismiss = onDismiss
                )
                PrimaryButton(
                    text = "Đã thu tiền mặt",
                    onClick = onRequestConfirm,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            is DriverTripUiState.CashCollectionUiState.Submitting -> {
                PrimaryButton(
                    text = "Đang ghi nhận xác nhận…",
                    onClick = onRequestConfirm,
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("driver_cash_collect_submitting_button")
                )
            }
            is DriverTripUiState.CashCollectionUiState.Confirmed -> {
                StatusChip(
                    label = "Đã thu tiền mặt",
                    style = StatusStyle.SUCCESS,
                    modifier = Modifier.testTag("driver_cash_collect_confirmed_chip")
                )
                Text(
                    text = "Máy chủ đã ghi nhận xác nhận của tài xế.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            is DriverTripUiState.CashCollectionUiState.Failed -> {
                Text(
                    text = cashState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("driver_cash_collect_error_text")
                )
                SecondaryButton(
                    text = if (cashState.canRetry) "Thử lại" else "Làm mới chuyến đi",
                    onClick = if (cashState.canRetry) onRetry else onRefresh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("driver_cash_collect_retry_button")
                )
            }
        }
    }
}

/** Deliberate confirmation: the authoritative amount is restated before acting. */
@Composable
private fun CashCollectionConfirmationDialog(
    amountText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Xác nhận đã thu tiền mặt?") },
        text = {
            Text(
                "Bạn xác nhận đã thu từ hành khách số tiền $amountText đúng bằng cước " +
                    "của chuyến này? Xác nhận chỉ được ghi một lần và không thể thay đổi."
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("driver_cash_collect_confirm_button")
            ) {
                Text("Xác nhận đã thu")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("driver_cash_collect_dismiss_button")
            ) {
                Text("Chưa")
            }
        }
    )
}

/**
 * Rendered for a pre-accept reservation while the screen hands control back to
 * offer discovery. It is deliberately not a conflict: the Driver has not
 * accepted this Trip yet, so there is nothing to execute and nothing to fix.
 * The manual controls exist for previews and for hosts whose back callback is
 * a no-op, and Refresh still performs a real canonical Trip re-read.
 */
@Composable
private fun AwaitingAcceptanceContent(
    onRefresh: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxSize()
    ) {
        ToiTripBrandBar(
            modifier = Modifier
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(top = Spacing.large)
        )
        ConflictStateView(
            title = "Chuyến đang chờ nhận",
            message = "Ưu đãi chuyến này đang chờ bạn xác nhận. Quay lại Bảng điều khiển để nhận chuyến.",
            refreshButtonText = "Đối soát trạng thái",
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
        SecondaryButton(
            text = "Quay lại bảng điều khiển",
            onClick = onNavigateBack,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(bottom = Spacing.large)
                .testTag("driver_trip_awaiting_offer_back_button")
        )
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
                label = "Chuyến đã đóng",
                style = StatusStyle.WARNING,
                modifier = Modifier.testTag("driver_trip_superseded_chip")
            )
            Text(
                text = if (uiState.recovering) "Chuyến đang xử lý lại" else "Chuyến đã kết thúc",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Text(
                text = supersededReasonText(uiState.reason),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            InfoRow(label = "Mã chuyến", value = shortTripReference(uiState.trip.tripId))
            InfoRow(
                label = "Trạng thái",
                value = if (uiState.recovering) "Đang xử lý lại"
                else DriverTripPresentation.tripStateLabel(uiState.trip.state)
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
                        .background(ToiBrand.AmberBright, CircleShape)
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

/**
 * Displays the exact screen copy for the known replacement reason while leaving
 * every other server/state message untouched.
 */
private fun supersededReasonText(reason: String): String = when (reason) {
    "Another driver has been assigned to this trip." -> "Tài xế khác đã nhận chuyến này."
    "Another driver has started this trip." -> "Tài xế khác đã bắt đầu chuyến này."
    "Another driver completed this trip." -> "Tài xế khác đã hoàn thành chuyến này."
    "Ride entered recovery. You are no longer assigned to this trip." ->
        "Chuyến đã được điều phối lại cho tài xế khác. Bạn không còn phụ trách chuyến này."
    else -> reason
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
    primary = ToiBrand.Teal,
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = ToiBrand.Navy,
    secondary = ToiBrand.Teal,
    onSecondary = Color.White,
    secondaryContainer = ToiBrand.Mint,
    onSecondaryContainer = ToiBrand.Navy,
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

private const val CHAT_UNREAD_POLL_INTERVAL_MS = 5_000L

/** Collapsed trip sheet height: handle plus one readable status row. */
private val SHEET_PEEK_HEIGHT = 132.dp

/** Collapsed height while the PIN is still unverified (keypad stays visible). */
private val PIN_SHEET_PEEK_HEIGHT = 260.dp
