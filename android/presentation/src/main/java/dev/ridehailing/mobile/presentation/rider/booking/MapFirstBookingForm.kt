package dev.ridehailing.mobile.presentation.rider.booking

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.ScheduledRide
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.RouteStops
import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.map.MapCoordinates
import dev.ridehailing.mobile.presentation.map.MapPointTarget
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import dev.ridehailing.mobile.presentation.rider.booking.location.hasRiderLocationPermission
import dev.ridehailing.mobile.presentation.rider.booking.search.RiderPlaceSuggestion
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.rider.ToiRecentDestinationStore
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.rememberToiSheetState

/**
 * TỚI map-first booking form.
 *
 * Visual contract:
 * - Full-bleed OpenFreeMap map behind a floating rounded white sheet.
 * - Navy/orange TỚI language: sand page, white cards, giant
 *   "Bạn muốn đi đâu?" heading, service cards, promo banner, fare breakdown
 *   and a big orange "Đặt xe" CTA.
 * - Every fare/ETA on this surface comes from the server [RiderQuoteUiState.Ready];
 *   without a quote the UI says "Tính giá sau" and never invents an amount.
 * - Promo copy is neutral unless a real promo code has been applied; a discount
 *   amount is shown only from the server pricing snapshot.
 *
 * Behaviour preserved from the production CreateRide slice:
 * - Real GPS pickup, permission handling, real OSM destination search.
 * - Map tap selection of pickup/dropoff and manual coordinate fallback.
 * - Quote loading/error/expiry/refresh, tier/payment/promo actions and the
 *   sticky submit gate are unchanged; the composable is still presentational.
 */
@Composable
internal fun MapFirstBookingForm(
    input: RiderBookingInput,
    canSubmit: Boolean,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
    pickupLocation: RiderPickupLocationUiState = RiderPickupLocationUiState(),
    destinationQuery: String = "",
    destinationSearch: RiderDestinationSearchUiState = RiderDestinationSearchUiState.Idle,
    quoteState: RiderQuoteUiState = RiderQuoteUiState.Idle,
    stopQuery: String = "",
    stopSearch: RiderDestinationSearchUiState = RiderDestinationSearchUiState.Idle,
    scheduledTiming: RiderScheduledTiming = RiderScheduledTiming.NOW,
    scheduledConfirmation: ScheduledRide? = null,
    scheduleError: String? = null,
    isScheduling: Boolean = false,
    mapReadinessOverride: RideMapReadiness? = null,
) {
    var selectionTarget by rememberSaveable { mutableStateOf(MapPointTarget.PICKUP) }
    var manualEntry by rememberSaveable { mutableStateOf(false) }
    var stopSearchOpen by rememberSaveable { mutableStateOf(false) }
    var mapAttempt by rememberSaveable { mutableStateOf(0) }
    var mapVisible by rememberSaveable { mutableStateOf(true) }
    // Continuous sheet: the handle drags the sheet between its peek and its
    // content height; the discrete flag below only keeps the map-attribution
    // padding and the inline-notice choice stable.
    val sheetState = rememberToiSheetState()
    val sheetCollapsed by remember { derivedStateOf { sheetState.isCollapsed } }
    val sheetScrollState = rememberScrollState()
    var liveReadiness by remember { mutableStateOf(RideMapReadiness.LOADING) }
    val readiness = mapReadinessOverride ?: liveReadiness

    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            hasRiderLocationPermission(context)
        if (granted) {
            onAction(RiderBookingUiAction.RefreshPickupLocation)
        } else {
            onAction(RiderBookingUiAction.PickupLocationPermissionDenied)
        }
    }
    val requestDeviceLocation = {
        if (hasRiderLocationPermission(context)) {
            onAction(RiderBookingUiAction.RefreshPickupLocation)
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    val pickupPoint = parsePointOrNull(input.pickupLatitude, input.pickupLongitude)
    val dropoffPoint = parsePointOrNull(input.dropoffLatitude, input.dropoffLongitude)
    val stopPoint = parsePointOrNull(input.stopLatitude, input.stopLongitude)
    // Labels are the primary summary. A point without a resolved label keeps
    // a human description; raw coordinates live only in the explicit
    // "Tọa độ" disclosure on the route card.
    val pickupText = pickupSummary(input.pickupLabel, pickupPoint) ?: "Chưa có vị trí"
    val dropoffText = dropoffSummary(input.dropoffLabel, dropoffPoint) ?: "Chưa chọn"
    val stopText = input.stopLabel?.takeIf { it.isNotBlank() }
        ?: stopPoint?.let { "Điểm dừng đã chọn" }

    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val sheetExpanded = !sheetCollapsed || !mapVisible || imeVisible
    BoxWithConstraints(
        modifier = modifier.fillMaxSize().background(ToiBrand.Sand).imePadding()
    ) {
        val sheetFraction = when {
            imeVisible -> 1f
            maxHeight < 420.dp -> 0.78f
            maxHeight < 620.dp -> 0.74f
            else -> 0.70f
        }
        val showMapChrome = mapVisible && !imeVisible && maxHeight >= 420.dp
        val useInlineMapNotice = maxHeight < 820.dp
        val mapAttributionPadding = if (sheetExpanded) maxHeight * sheetFraction else 48.dp
        val retryMapLoad = {
            mapAttempt += 1
            // Remount triggers a fresh style load; the notice only returns if
            // the retry truly fails again.
            liveReadiness = RideMapReadiness.LOADING
        }

        if (mapVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("booking_map_region")
            ) {
                if (readiness != RideMapReadiness.UNAVAILABLE) {
                    key(mapAttempt) {
                        RideMap(
                            pickup = pickupPoint,
                            dropoff = dropoffPoint,
                            onMapTap = { point ->
                                onAction(
                                    RiderBookingUiAction.MapPointSelected(
                                        selectionTarget,
                                        point
                                    )
                                )
                                // Hand the other end the next tap while the
                                // trip is incomplete.
                                if (selectionTarget == MapPointTarget.PICKUP &&
                                    input.dropoffLatitude.isBlank()
                                ) {
                                    selectionTarget = MapPointTarget.DROPOFF
                                } else if (selectionTarget == MapPointTarget.DROPOFF &&
                                    input.pickupLatitude.isBlank()
                                ) {
                                    selectionTarget = MapPointTarget.PICKUP
                                }
                            },
                            contentDescription =
                                "Bản đồ chọn điểm đón và điểm đến. Chạm để chọn ${
                                    if (selectionTarget == MapPointTarget.PICKUP) {
                                        "điểm đón"
                                    } else {
                                        "điểm đến"
                                    }
                                }.",
                            onReadinessChange = { liveReadiness = it },
                            initialCenter = pickupPoint,
                            initialZoom = 14.5,
                            attributionBottomPadding = mapAttributionPadding,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        // Soft white veil keeps the floating top controls readable on the map.
        if (showMapChrome) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.92f),
                                Color.White.copy(alpha = 0.45f),
                                Color.Transparent
                            )
                        )
                    )
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BookingWordmarkChip()
                Spacer(modifier = Modifier.weight(1f))
                PickupStatusChip(
                    pickupLocation = pickupLocation,
                    onClick = requestDeviceLocation
                )
            }
        }

        if (showMapChrome &&
            readiness == RideMapReadiness.UNAVAILABLE &&
            !useInlineMapNotice
        ) {
            MapUnavailableFloatingCard(
                onRetry = retryMapLoad,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 68.dp)
            )
        }

        ToiSheet(
            state = sheetState,
            peekHeight = 150.dp,
            maxHeight = maxHeight * sheetFraction,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                // Centered ≤600dp column keeps the sheet readable on tablets.
                .widthIn(max = 600.dp),
            dragEnabled = mapVisible && !imeVisible,
            showHandle = mapVisible && !imeVisible,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp),
            scrollableBody = false,
        ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(sheetScrollState)
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "Bạn muốn đi đâu?",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Black,
                        color = ToiBrand.Navy,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = "Đặt xe nhanh, tài xế đón trong vài phút.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ToiBrand.Muted
                    )

                    if (mapVisible &&
                        readiness == RideMapReadiness.UNAVAILABLE &&
                        useInlineMapNotice
                    ) {
                        MapUnavailableInlineCard(onRetry = retryMapLoad)
                    }

                    DestinationSearchCard(
                        input = input,
                        query = destinationQuery,
                        searchState = destinationSearch,
                        onAction = onAction,
                    )

                    StopSearchCard(
                        input = input,
                        query = stopQuery,
                        searchState = stopSearch,
                        searchOpen = stopSearchOpen,
                        onOpenSearch = { stopSearchOpen = true },
                        onCloseSearch = { stopSearchOpen = false },
                        onAction = onAction,
                    )

                    RouteSummaryCard(
                        pickupText = pickupText,
                        dropoffText = dropoffText,
                        stopText = stopText,
                        pickupPoint = pickupPoint,
                        stopPoint = stopPoint,
                        dropoffPoint = dropoffPoint,
                        mapVisible = mapVisible,
                        onChangePickup = {
                            selectionTarget = MapPointTarget.PICKUP
                            manualEntry = false
                        },
                        onChangeDropoff = {
                            selectionTarget = MapPointTarget.DROPOFF
                            manualEntry = false
                        },
                        onToggleMap = { mapVisible = !mapVisible },
                    )

                    PickupLocationCard(
                        input = input,
                        pickupLocation = pickupLocation,
                        onRequestLocation = requestDeviceLocation,
                    )

                    ServiceTierCard(
                        input = input,
                        quoteState = quoteState,
                        onAction = onAction,
                    )

                    PromoCard(
                        input = input,
                        quoteState = quoteState,
                        onAction = onAction,
                    )

                    QuoteCard(
                        quoteState = quoteState,
                        onAction = onAction,
                    )

                    PaymentCard(input = input, onAction = onAction)

                    ScheduleTimingCard(
                        timing = scheduledTiming,
                        errorMessage = scheduleError,
                        isScheduling = isScheduling,
                        onAction = onAction,
                    )

                    BookingSelectionCard(
                        selectionTarget = selectionTarget,
                        pickupSelected = pickupPoint != null,
                        dropoffSelected = dropoffPoint != null,
                        canSubmit = canSubmit,
                        readiness = readiness,
                        mapVisible = mapVisible,
                        manualEntry = manualEntry,
                        onSelectTarget = { selectionTarget = it },
                        onToggleManualEntry = { manualEntry = !manualEntry },
                    )

                    if (manualEntry) {
                        ManualEntryCard(input = input, onAction = onAction)
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.White,
                    shadowElevation = 14.dp
                ) {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        val quoteLocked =
                            canSubmit && quoteState is RiderQuoteUiState.Ready &&
                                !quoteState.stale
                        Text(
                            text = when {
                                isScheduling -> "Đang gửi yêu cầu lên lịch…"
                                scheduledTiming.isScheduled -> "Chuyến sẽ được lên lịch"
                                quoteLocked -> "Giá đã khóa · Sẵn sàng đặt xe"
                                canSubmit -> "Sẵn sàng đặt xe"
                                else -> "Chọn điểm đón và điểm đến để tiếp tục"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = ToiBrand.Muted,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        PrimaryButton(
                            text = if (scheduledTiming.isScheduled) {
                                "Lên lịch chuyến"
                            } else {
                                "Đặt xe"
                            },
                            onClick = { onAction(RiderBookingUiAction.SubmitRide) },
                            enabled = canSubmit && !isScheduling,
                            modifier = Modifier.testTag("booking_submit"),
                        )
                    }
                }
        }

        if (scheduledConfirmation != null) {
            ScheduledRideConfirmationDialog(
                ride = scheduledConfirmation,
                errorMessage = scheduleError,
                isCancelling = isScheduling,
                onCancel = {
                    onAction(
                        RiderBookingUiAction.CancelScheduledRide(
                            scheduledConfirmation.scheduledRideId
                        )
                    )
                },
                onDismiss = {
                    onAction(RiderBookingUiAction.DismissScheduledConfirmation)
                },
            )
        }
    }
}

/**
 * Server-confirmed scheduled ride. The time is the 201 body value, never the
 * locally requested slot; cancellation calls the server and stays inline.
 */
@Composable
private fun ScheduledRideConfirmationDialog(
    ride: ScheduledRide,
    errorMessage: String?,
    isCancelling: Boolean,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isCancelling) onDismiss() },
        title = {
            Text("Đã lên lịch lúc ${formatScheduledClock(ride.scheduledAt)}")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Chuyến đi của bạn đã được ghi nhận với trạng thái " +
                        "${scheduledStatusLabel(ride.status)}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Navy,
                )
                Text(
                    text = "Mã lịch: ${ride.scheduledRideId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                )
                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onCancel,
                enabled = !isCancelling,
                modifier = Modifier.testTag("booking_scheduled_cancel"),
            ) {
                Text(if (isCancelling) "Đang huỷ…" else "Huỷ lịch")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isCancelling,
            ) {
                Text("Đóng")
            }
        },
    )
}

internal fun scheduledStatusLabel(status: String): String = when (status.uppercase()) {
    "PENDING" -> "Đã lên lịch"
    "DISPATCHED" -> "Đang điều phối"
    "CANCELLED" -> "Đã huỷ"
    else -> status
}

private val scheduledClockFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

internal fun formatScheduledClock(scheduledAt: java.time.Instant): String =
    scheduledClockFormatter.format(scheduledAt)

/** TỚI floating GPS chip over the map; tap re-reads a real device fix. */
@Composable
private fun PickupStatusChip(
    pickupLocation: RiderPickupLocationUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = when (pickupLocation.status) {
        RiderPickupLocationStatus.LOCATING -> "Đang lấy GPS…"
        RiderPickupLocationStatus.PERMISSION_REQUIRED -> "Cần quyền vị trí"
        RiderPickupLocationStatus.UNAVAILABLE -> "Chưa có GPS"
        RiderPickupLocationStatus.READY -> "GPS hiện tại"
        RiderPickupLocationStatus.IDLE -> "GPS hiện tại"
    }
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(24.dp),
        color = Color.White.copy(alpha = 0.96f),
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = null,
                    tint = ToiBrand.Navy,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }
}

/** Large real OSM search styled as a TỚI floating card. */
@Composable
private fun DestinationSearchCard(
    input: RiderBookingInput,
    query: String,
    searchState: RiderDestinationSearchUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val recentStore = remember(context) { ToiRecentDestinationStore(context) }
    var recentDestinations by remember { mutableStateOf(recentStore.load()) }
    BookingCard(
        modifier = modifier.testTag("booking_destination_search"),
        contentSpacing = 10.dp
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { onAction(RiderBookingUiAction.DestinationQueryChanged(it)) },
            placeholder = {
                Text(
                    text = "Nhập điểm đến của bạn",
                    color = ToiBrand.Muted,
                    style = MaterialTheme.typography.titleSmall,
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = ToiBrand.Coral,
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { onAction(RiderBookingUiAction.DestinationQueryChanged("")) }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Xoá nội dung tìm kiếm",
                            tint = ToiBrand.Muted,
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ToiBrand.Coral,
                unfocusedBorderColor = ToiBrand.Line,
                focusedContainerColor = Color.White,
                unfocusedContainerColor = Color.White,
                cursorColor = ToiBrand.Coral,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("booking_destination_query"),
        )
        if (input.dropoffLabel != null) {
            Text(
                text = "Đã chọn: ${input.dropoffLabel}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (query.isBlank() && recentDestinations.isNotEmpty()) {
            Text(
                text = "GẦN ĐÂY",
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Muted,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                recentDestinations.forEach { destination ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            recentDestinations = recentStore.record(
                                label = destination.label,
                                latitude = destination.latitude,
                                longitude = destination.longitude,
                            )
                            onAction(
                                RiderBookingUiAction.DestinationSelected(
                                    RiderPlaceSuggestion(
                                        displayName = destination.label,
                                        latitude = destination.latitude,
                                        longitude = destination.longitude,
                                    )
                                )
                            )
                        },
                        label = {
                            Text(
                                text = destination.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        modifier = Modifier.widthIn(max = 240.dp),
                    )
                }
            }
        }
        when (searchState) {
            RiderDestinationSearchUiState.Idle -> Unit
            RiderDestinationSearchUiState.Searching -> CheckingStatusIndicator(
                statusText = "Đang tìm địa điểm…",
                modifier = Modifier.fillMaxWidth(),
            )
            RiderDestinationSearchUiState.Empty -> SearchMessage(
                text = "Không tìm thấy địa điểm phù hợp.",
                color = ToiBrand.Muted,
                onRetry = { onAction(RiderBookingUiAction.RetryDestinationSearch) },
            )
            is RiderDestinationSearchUiState.Failed -> SearchMessage(
                text = searchState.message,
                color = MaterialTheme.colorScheme.error,
                onRetry = { onAction(RiderBookingUiAction.RetryDestinationSearch) },
            )
            is RiderDestinationSearchUiState.Results -> {
                Text(
                    text = "KẾT QUẢ TỪ OPENSTREETMAP",
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                    fontWeight = FontWeight.Bold,
                    color = ToiBrand.Muted,
                )
                searchState.places.forEach { place ->
                    DestinationResultRow(
                        place = place,
                        onClick = {
                            recentDestinations = recentStore.record(
                                label = place.label,
                                latitude = place.latitude,
                                longitude = place.longitude,
                            )
                            onAction(RiderBookingUiAction.DestinationSelected(place))
                        },
                    )
                }
            }
        }
    }
}

/**
 * Optional single intermediate stop, placed under the destination. It reuses
 * the exact destination search UI and real OSM seam; the selection is only
 * committed by the ViewModel when a real place is chosen.
 */
@Composable
private fun StopSearchCard(
    input: RiderBookingInput,
    query: String,
    searchState: RiderDestinationSearchUiState,
    searchOpen: Boolean,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasStop = input.stopLabel != null || input.hasStop
    BookingCard(
        modifier = modifier.testTag("booking_stop_search"),
        title = "Điểm dừng",
        subtitle = "Tối đa một điểm dừng trên lộ trình.",
        contentSpacing = 8.dp,
    ) {
        when {
            hasStop -> {
                Text(
                    text = "Đã chọn: ${input.stopLabel ?: "Điểm dừng"}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = ToiBrand.Navy,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                TextButton(
                    onClick = {
                        onCloseSearch()
                        onAction(RiderBookingUiAction.RemoveStop)
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("booking_stop_remove"),
                ) {
                    Text("Xoá điểm dừng")
                }
            }
            !searchOpen -> {
                TextButton(
                    onClick = onOpenSearch,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("booking_stop_add"),
                ) {
                    Text(
                        text = "+ Thêm điểm dừng",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            else -> {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        onAction(RiderBookingUiAction.StopQueryChanged(it))
                    },
                    placeholder = {
                        Text(
                            text = "Tìm điểm dừng",
                            color = ToiBrand.Muted,
                            style = MaterialTheme.typography.titleSmall,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = ToiBrand.Coral,
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    onAction(RiderBookingUiAction.StopQueryChanged(""))
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Xoá nội dung tìm điểm dừng",
                                    tint = ToiBrand.Muted,
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ToiBrand.Coral,
                        unfocusedBorderColor = ToiBrand.Line,
                        focusedContainerColor = Color.White,
                        unfocusedContainerColor = Color.White,
                        cursorColor = ToiBrand.Coral,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("booking_stop_query"),
                )
                when (searchState) {
                    RiderDestinationSearchUiState.Idle -> Unit
                    RiderDestinationSearchUiState.Searching -> CheckingStatusIndicator(
                        statusText = "Đang tìm điểm dừng…",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RiderDestinationSearchUiState.Empty -> SearchMessage(
                        text = "Không tìm thấy địa điểm phù hợp.",
                        color = ToiBrand.Muted,
                        onRetry = { onAction(RiderBookingUiAction.RetryStopSearch) },
                    )
                    is RiderDestinationSearchUiState.Failed -> SearchMessage(
                        text = searchState.message,
                        color = MaterialTheme.colorScheme.error,
                        onRetry = { onAction(RiderBookingUiAction.RetryStopSearch) },
                    )
                    is RiderDestinationSearchUiState.Results -> {
                        searchState.places.forEach { place ->
                            DestinationResultRow(
                                place = place,
                                onClick = {
                                    onCloseSearch()
                                    onAction(RiderBookingUiAction.StopSelected(place))
                                },
                            )
                        }
                    }
                }
                TextButton(
                    onClick = onCloseSearch,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Để sau")
                }
            }
        }
    }
}

@Composable
private fun SearchMessage(
    text: String,
    color: Color,
    onRetry: () -> Unit,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    TextButton(
        onClick = onRetry,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
    ) {
        Text("Thử lại")
    }
}

@Composable
private fun DestinationResultRow(
    place: RiderPlaceSuggestion,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(ToiBrand.Mint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Place,
                contentDescription = null,
                tint = ToiBrand.Navy,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp)
        ) {
            Text(
                text = place.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy,
            )
            if (place.displayName != place.label) {
                Text(
                    text = place.displayName,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    maxLines = 2,
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.ArrowForward,
            contentDescription = null,
            tint = ToiBrand.Muted,
            modifier = Modifier.size(18.dp)
        )
    }
}

/** Clear pickup/dropoff rows; raw coordinates sit behind an explicit disclosure. */
@Composable
private fun RouteSummaryCard(
    pickupText: String,
    dropoffText: String,
    stopText: String?,
    pickupPoint: GeoPoint?,
    stopPoint: GeoPoint?,
    dropoffPoint: GeoPoint?,
    mapVisible: Boolean,
    onChangePickup: () -> Unit,
    onChangeDropoff: () -> Unit,
    onToggleMap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCoordinates by rememberSaveable { mutableStateOf(false) }
    BookingCard(modifier = modifier.testTag("booking_route_summary")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Lộ trình",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy,
            )
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = onToggleMap,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("booking_map_toggle")
            ) {
                Text(
                    text = if (mapVisible) "Ẩn bản đồ" else "Hiện bản đồ",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Text(
            text = "Xác nhận hành trình",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = ToiBrand.Muted,
            modifier = Modifier.semantics { heading() }
        )
        RouteStops(
            pickupLabel = "Điểm đón",
            pickupValue = pickupText,
            stopLabel = "Điểm dừng",
            stopValue = stopText,
            dropoffLabel = "Điểm đến",
            dropoffValue = dropoffText,
            modifier = Modifier.semantics {
                contentDescription = buildString {
                    append("Điểm đón: $pickupText. ")
                    if (stopText != null) append("Điểm dừng: $stopText. ")
                    append("Điểm đến: $dropoffText.")
                }
            }
        )
        if (pickupPoint != null || dropoffPoint != null || stopPoint != null) {
            TextButton(
                onClick = { showCoordinates = !showCoordinates },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("booking_coordinates_toggle")
            ) {
                Text(
                    text = if (showCoordinates) "Ẩn tọa độ" else "Tọa độ",
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Muted,
                )
            }
            if (showCoordinates) {
                pickupPoint?.let {
                    InfoRow(
                        label = "Tọa độ điểm đón",
                        value = MapCoordinates.formatPoint(it),
                    )
                }
                stopPoint?.let {
                    InfoRow(
                        label = "Tọa độ điểm dừng",
                        value = MapCoordinates.formatPoint(it),
                    )
                }
                dropoffPoint?.let {
                    InfoRow(
                        label = "Tọa độ điểm đến",
                        value = MapCoordinates.formatPoint(it),
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
            TextButton(
                onClick = onChangePickup,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = "Đổi điểm đón" }
            ) {
                Text(
                    text = "Đổi điểm đón",
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Navy
                )
            }
            TextButton(
                onClick = onChangeDropoff,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = "Đổi điểm đến" }
            ) {
                Text(
                    text = "Đổi điểm đến",
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Navy
                )
            }
        }
    }
}

/**
 * Truthful pickup card: real GPS, permission and provider failures stay
 * explicit and actionable; no default coordinate is ever substituted.
 */
@Composable
private fun PickupLocationCard(
    input: RiderBookingInput,
    pickupLocation: RiderPickupLocationUiState,
    onRequestLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val readyText = pickupSummary(
        input.pickupLabel,
        parsePointOrNull(input.pickupLatitude, input.pickupLongitude)
    )

    BookingCard(
        modifier = modifier.testTag("booking_pickup_location"),
        title = "Vị trí của bạn",
        subtitle = "Điểm đón lấy từ GPS thiết bị.",
        contentSpacing = 8.dp,
    ) {
        when (pickupLocation.status) {
            RiderPickupLocationStatus.LOCATING -> CheckingStatusIndicator(
                statusText = "Đang xác định vị trí của bạn…",
                modifier = Modifier.fillMaxWidth(),
            )
            RiderPickupLocationStatus.PERMISSION_REQUIRED -> {
                Text(
                    text = "Cần quyền vị trí để xác định điểm đón.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Navy,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                TextButton(
                    onClick = onRequestLocation,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Bật GPS/quyền vị trí")
                }
            }
            RiderPickupLocationStatus.UNAVAILABLE -> {
                Text(
                    text = "Chưa có vị trí",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Text(
                    text = pickupLocation.message ?: "Bật GPS và thử lại.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                )
                TextButton(
                    onClick = onRequestLocation,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Thử lại")
                }
            }
            RiderPickupLocationStatus.READY -> {
                Text(
                    text = readyText ?: "Đã xác định vị trí.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Navy,
                )
                TextButton(
                    onClick = onRequestLocation,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Cập nhật vị trí")
                }
            }
            RiderPickupLocationStatus.IDLE -> {
                if (readyText != null) {
                    Text(
                        text = readyText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ToiBrand.Navy,
                    )
                    TextButton(
                        onClick = onRequestLocation,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Cập nhật vị trí")
                    }
                } else {
                    Text(
                        text = "Chưa có vị trí",
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                    )
                    TextButton(
                        onClick = onRequestLocation,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Bật GPS/quyền vị trí")
                    }
                }
            }
        }
    }
}

/**
 * TỚI service cards. The selected tier shows the real server quote price and
 * ETA; every unquoted tier says "Tính giá sau" instead of estimating locally.
 */
@Composable
private fun ServiceTierCard(
    input: RiderBookingInput,
    quoteState: RiderQuoteUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val readyQuote = (quoteState as? RiderQuoteUiState.Ready)?.quote
    val serviceIcons = listOf(
        Icons.Rounded.TwoWheeler,
        Icons.Rounded.LocalTaxi,
        Icons.Rounded.DirectionsCar
    )

    Column(modifier = modifier) {
        Text(
            text = "Chọn dịch vụ",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = ToiBrand.Navy,
        )
        Text(
            text = "Giá và thời gian đón do máy chủ trả về.",
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
        )
        Row(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RiderBookingInput.serviceTiers.forEachIndexed { index, tier ->
                val selected = input.serviceTier == tier
                val price = if (selected && readyQuote != null) {
                    formatQuoteMoney(readyQuote.fareAmountMinor, readyQuote.currency)
                } else {
                    "Tính giá sau"
                }
                val eta = if (selected && readyQuote != null) {
                    "~${readyQuote.etaMinutes} phút"
                } else {
                    "Chạm để chọn"
                }
                BookingServiceCard(
                    icon = serviceIcons[index % serviceIcons.size],
                    title = serviceTierLabel(tier),
                    price = price,
                    eta = eta,
                    selected = selected,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("booking_tier_$tier"),
                    onClick = { onAction(RiderBookingUiAction.ServiceTierChanged(tier)) }
                )
            }
        }
    }
}

/** Navy promo banner + real promo input; discounts only from server pricing. */
@Composable
private fun PromoCard(
    input: RiderBookingInput,
    quoteState: RiderQuoteUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val appliedCode = input.appliedPromoCode
    val readyQuote = (quoteState as? RiderQuoteUiState.Ready)?.quote
    val promoRejected = (quoteState as? RiderQuoteUiState.Failed)?.code == "PROMO_INVALID"
    val realDiscount = readyQuote
        ?.pricing
        ?.promoDiscountMinor
        ?: 0L

    BookingCard(
        modifier = modifier.testTag("booking_promo"),
        contentSpacing = 10.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    brush = Brush.linearGradient(
                        colors = listOf(ToiBrand.Navy, ToiBrand.NavySoft)
                    ),
                    shape = RoundedCornerShape(18.dp)
                )
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ƯU ĐÃI",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
                        color = Color.White.copy(alpha = 0.82f),
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (appliedCode != null) {
                            "Đã áp dụng: $appliedCode"
                        } else {
                            "Nhập mã để nhận ưu đãi"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Text(
                        text = when {
                            promoRejected ->
                                "Mã không hợp lệ. Xóa mã hoặc thử mã khác."
                            appliedCode != null && realDiscount > 0L && readyQuote != null ->
                                "Giảm ${formatQuoteMoney(realDiscount, readyQuote.currency)} cho chuyến này"
                            appliedCode != null -> "Mã được máy chủ kiểm tra khi tính giá."
                            else -> "Ưu đãi được máy chủ xác thực theo từng chuyến."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(
                            color = MaterialTheme.colorScheme.primary,
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalOffer,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
        }
        OutlinedTextField(
            value = input.promoCodeInput,
            onValueChange = { onAction(RiderBookingUiAction.PromoCodeChanged(it)) },
            label = { Text("Mã ưu đãi") },
            placeholder = { Text("Nhập mã ưu đãi") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ToiBrand.Coral,
                unfocusedBorderColor = ToiBrand.Line,
                cursorColor = ToiBrand.Coral,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("booking_promo_input"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
            TextButton(
                onClick = {
                    onAction(RiderBookingUiAction.ApplyPromo(input.promoCodeInput))
                },
                enabled = input.promoCodeInput.isNotBlank(),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("booking_promo_apply"),
            ) {
                Text("Áp dụng")
            }
            if (appliedCode != null) {
                TextButton(
                    onClick = { onAction(RiderBookingUiAction.ClearPromo) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("booking_promo_remove"),
                ) {
                    Text("Xóa mã")
                }
            }
        }
        if (quoteState is RiderQuoteUiState.Failed && appliedCode != null) {
            Text(
                text = quoteState.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("booking_promo_error"),
            )
        }
    }
}

/**
 * Server quote surface. A fare is rendered only from
 * [RiderQuoteUiState.Ready]; loading, rejection and expiry never show a
 * locally estimated amount.
 */
@Composable
private fun QuoteCard(
    quoteState: RiderQuoteUiState,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    BookingCard(
        modifier = modifier.testTag("booking_quote_card"),
        title = "Chi tiết giá",
        subtitle = "Giá do máy chủ khóa trong thời gian ngắn.",
        contentSpacing = 8.dp,
    ) {
        when (quoteState) {
            RiderQuoteUiState.Idle -> {
                Text(
                    text = "Tính giá sau",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    color = ToiBrand.Navy,
                )
                Text(
                    text = "Nhập điểm đón và điểm đến để nhận giá thật từ máy chủ.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Muted,
                )
            }
            RiderQuoteUiState.Loading -> CheckingStatusIndicator(
                statusText = "Đang lấy giá từ máy chủ…",
                modifier = Modifier.fillMaxWidth(),
            )
            is RiderQuoteUiState.Failed -> {
                Text(
                    text = quoteState.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("booking_quote_error"),
                )
                quoteState.code?.let { code ->
                    Text(
                        text = "Mã lỗi: $code",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                quoteState.previousQuote?.let { previous ->
                    Text(
                        text = "Giá trước đó: " +
                            formatQuoteMoney(previous.fareAmountMinor, previous.currency) +
                            " · không còn hiệu lực",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.testTag("booking_quote_previous"),
                    )
                }
                TextButton(
                    onClick = { onAction(RiderBookingUiAction.RefreshQuote) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("booking_quote_retry"),
                ) {
                    Text("Thử lại giá")
                }
            }
            is RiderQuoteUiState.Ready -> {
                val quote = quoteState.quote
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatQuoteMoney(quote.fareAmountMinor, quote.currency),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("booking_quote_total"),
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    ToiPill(
                        text = if (quoteState.stale) "Giá hết hạn" else "Giá đã khóa",
                        positive = !quoteState.stale,
                    )
                }
                val promoDiscountMinor = quote.pricing.promoDiscountMinor
                if (promoDiscountMinor > 0L) {
                    Text(
                        text = "Giảm giá (${quote.promoCode ?: "ưu đãi"}): " +
                            "-${formatQuoteMoney(promoDiscountMinor, quote.currency)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("booking_promo_discount"),
                    )
                }
                Text(
                    text = "${formatQuoteDistance(quote.distanceKm)} · khoảng ${quote.etaMinutes} phút",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = ToiBrand.Navy,
                )
                Text(
                    text = "Giá có hiệu lực đến ${formatQuoteExpiry(quote.expiresAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                )
                if (quoteState.stale) {
                    Text(
                        text = "Giá đã hết hạn. Cập nhật giá để tiếp tục đặt xe.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                val promoCode = quote.promoCode
                if (promoCode != null) {
                    Text(
                        text = "Mã đã áp dụng: $promoCode",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = ToiBrand.Navy,
                    )
                }
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("booking_quote_breakdown_toggle"),
                ) {
                    Text(if (expanded) "Ẩn chi tiết giá" else "Chi tiết giá")
                }
                if (expanded) {
                    val pricing = quote.pricing
                    InfoRow(
                        label = "Cước cơ bản",
                        value = formatQuoteMoney(pricing.baseMinor, pricing.currency),
                    )
                    InfoRow(
                        label = "Quãng đường",
                        value = formatQuoteMoney(pricing.distanceMinor, pricing.currency),
                    )
                    InfoRow(
                        label = "Thời gian",
                        value = formatQuoteMoney(pricing.timeMinor, pricing.currency),
                    )
                    InfoRow(
                        label = "Phí đặt xe",
                        value = formatQuoteMoney(pricing.bookingMinor, pricing.currency),
                    )
                    InfoRow(
                        label = "Surge",
                        value = formatQuoteMoney(pricing.surgeMinor, pricing.currency),
                    )
                    if (pricing.promoDiscountMinor > 0) {
                        InfoRow(
                            label = "Giảm giá khuyến mãi",
                            value = "-${formatQuoteMoney(pricing.promoDiscountMinor, pricing.currency)}",
                            valueColor = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (pricing.membershipDiscountMinor > 0) {
                        pricing.membershipTier?.let { tier ->
                            InfoRow(
                                label = "Hạng thành viên",
                                value = tier,
                                valueColor = MaterialTheme.colorScheme.primary,
                            )
                        }
                        InfoRow(
                            label = "Giảm hạng thành viên",
                            value = "-${formatQuoteMoney(pricing.membershipDiscountMinor, pricing.currency)}",
                            valueColor = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (pricing.minFareAdjustmentMinor > 0) {
                        InfoRow(
                            label = "Điều chỉnh cước tối thiểu",
                            value = "+${formatQuoteMoney(pricing.minFareAdjustmentMinor, pricing.currency)}",
                        )
                    }
                    InfoRow(
                        label = if (pricing.taxMode.equals("INCLUDED", ignoreCase = true)) {
                            "VAT (đã bao gồm)"
                        } else {
                            "VAT"
                        },
                        value = formatQuoteMoney(pricing.taxMinor, pricing.currency),
                    )
                    HorizontalDivider(color = ToiBrand.Line)
                    InfoRow(
                        label = "Tổng",
                        value = formatQuoteMoney(pricing.totalMinor, pricing.currency),
                        valueColor = MaterialTheme.colorScheme.primary,
                    )
                }
                TextButton(
                    onClick = { onAction(RiderBookingUiAction.RefreshQuote) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("booking_quote_refresh"),
                ) {
                    Text("Cập nhật giá")
                }
            }
        }
    }
}

/**
 * Rider-controlled commercial options. The pilot enables CASH only; CARD and
 * WALLET stay visible but disabled, and the label states why. No payment is
 * ever simulated locally.
 */
@Composable
private fun PaymentCard(
    input: RiderBookingInput,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    BookingCard(
        modifier = modifier.testTag("booking_options"),
        title = "Thanh toán",
        subtitle = "Bản thử nghiệm hỗ trợ tiền mặt.",
        contentSpacing = 8.dp,
    ) {
        FlowRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
            RiderBookingInput.paymentMethods.forEach { method ->
                val enabled = method == RiderBookingInput.CASH
                FilterChip(
                    selected = input.paymentMethod == method,
                    onClick = { onAction(RiderBookingUiAction.PaymentMethodChanged(method)) },
                    enabled = enabled,
                    label = {
                        Text(
                            text = paymentMethodLabel(method),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("booking_payment_$method")
                        .semantics {
                            if (!enabled) {
                                contentDescription =
                                    "${paymentMethodLabel(method)}. Chưa hỗ trợ trong bản thử nghiệm."
                            }
                        },
                )
            }
        }
        Text(
            text = "Chưa hỗ trợ trong bản thử nghiệm.",
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
        )
    }
}

/**
 * Compact "Bây giờ / 15 phút / 30 phút / 60 phút" selector. Choosing a future
 * window switches the CTA to the scheduled endpoint; the immediate path is
 * untouched when "Bây giờ" stays selected.
 */
@Composable
private fun ScheduleTimingCard(
    timing: RiderScheduledTiming,
    errorMessage: String?,
    isScheduling: Boolean,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    BookingCard(
        modifier = modifier.testTag("booking_schedule"),
        title = "Thời gian",
        subtitle = "Đặt ngay hoặc lên lịch trước.",
        contentSpacing = 8.dp,
    ) {
        FlowRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.small),
        ) {
            RiderScheduledTiming.entries.forEach { option ->
                FilterChip(
                    selected = timing == option,
                    onClick = {
                        onAction(RiderBookingUiAction.ScheduledTimingChanged(option))
                    },
                    enabled = !isScheduling,
                    label = {
                        Text(
                            text = option.label,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("booking_schedule_${option.name}"),
                )
            }
        }
        Text(
            text = if (timing.isScheduled) {
                "Chuyến sẽ được máy chủ xác nhận sau khi bạn lên lịch."
            } else {
                "Chuyến được gửi đi ngay như hiện tại."
            },
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
        )
        if (errorMessage != null) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("booking_schedule_error"),
            )
        }
    }
}

/** Compact target selector, readiness state and manual-entry fallback. */
@Composable
private fun BookingSelectionCard(
    selectionTarget: MapPointTarget,
    pickupSelected: Boolean,
    dropoffSelected: Boolean,
    canSubmit: Boolean,
    readiness: RideMapReadiness,
    mapVisible: Boolean,
    manualEntry: Boolean,
    onSelectTarget: (MapPointTarget) -> Unit,
    onToggleManualEntry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val helperText = when {
        !mapVisible ->
            "Bản đồ đang ẩn. Hiện bản đồ để chọn điểm đón và điểm đến."
        readiness == RideMapReadiness.UNAVAILABLE ->
            "Bản đồ chưa sẵn sàng. Nhập tọa độ thủ công bên dưới hoặc thử lại."
        selectionTarget == MapPointTarget.PICKUP ->
            "Chạm bản đồ để chọn điểm đón."
        else ->
            "Chạm bản đồ để chọn điểm đến."
    }

    BookingCard(
        modifier = modifier,
        title = "Chọn điểm trên bản đồ",
        subtitle = "Chọn mục tiêu rồi chạm bản đồ, hoặc nhập tọa độ thủ công.",
        contentSpacing = 8.dp,
    ) {
        SelectionTargets(
            selectionTarget = selectionTarget,
            pickupSelected = pickupSelected,
            dropoffSelected = dropoffSelected,
            onSelectTarget = onSelectTarget,
        )
        ToiPill(
            text = if (canSubmit) "Sẵn sàng đặt xe" else "Chưa đủ thông tin chuyến đi",
            positive = canSubmit,
        )
        Text(
            text = helperText,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
        )
        TextButton(
            onClick = onToggleManualEntry,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("booking_manual_entry_toggle")
        ) {
            Text(
                text = if (manualEntry) "Ẩn nhập tọa độ" else "Nhập tọa độ thủ công",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** The two selection targets; state is text + chip selection, never color alone. */
@Composable
private fun SelectionTargets(
    selectionTarget: MapPointTarget,
    pickupSelected: Boolean,
    dropoffSelected: Boolean,
    onSelectTarget: (MapPointTarget) -> Unit,
) {
    val colors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = ToiBrand.Mint,
        selectedLabelColor = ToiBrand.Navy,
        containerColor = Color.White,
        labelColor = ToiBrand.Navy,
    )
    FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.small)
    ) {
        FilterChip(
            selected = selectionTarget == MapPointTarget.PICKUP,
            onClick = { onSelectTarget(MapPointTarget.PICKUP) },
            label = {
                Text(
                    text = if (pickupSelected) "Chọn điểm đón — đã chọn" else "Chọn điểm đón",
                    style = MaterialTheme.typography.labelLarge,
                )
            },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "Chọn lại điểm đón trên bản đồ" },
            colors = colors,
        )
        FilterChip(
            selected = selectionTarget == MapPointTarget.DROPOFF,
            onClick = { onSelectTarget(MapPointTarget.DROPOFF) },
            label = {
                Text(
                    text = if (dropoffSelected) "Chọn điểm đến — đã chọn" else "Chọn điểm đến",
                    style = MaterialTheme.typography.labelLarge,
                )
            },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "Chọn lại điểm đến trên bản đồ" },
            colors = colors,
        )
    }
}

@Composable
private fun ManualEntryCard(
    input: RiderBookingInput,
    onAction: (RiderBookingUiAction) -> Unit,
) {
    BookingCard(
        modifier = Modifier.testTag("booking_manual_fields"),
        title = "Tọa độ thủ công",
        subtitle = "Dùng khi bản đồ không khả dụng hoặc bạn muốn nhập chính xác.",
    ) {
        ManualCoordinateFields(input = input, onAction = onAction)
    }
}

/** Floor-level card recipe: white, soft radius, warm hairline. */
@Composable
private fun BookingCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    contentSpacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        contentColor = ToiBrand.Navy,
        border = BorderStroke(1.dp, ToiBrand.Line.copy(alpha = 0.85f)),
        shadowElevation = 3.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(contentSpacing)
        ) {
            if (title != null) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = ToiBrand.Navy,
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted,
                        )
                    }
                }
            }
            content()
        }
    }
}

/** Small TỚI status pill: navy on peach, or warm red on soft error. */
@Composable
private fun ToiPill(
    text: String,
    positive: Boolean,
    modifier: Modifier = Modifier,
) {
    val container = if (positive) ToiBrand.Mint else Color(0xFFFDECE6)
    val content = if (positive) ToiBrand.Navy else Color(0xFF8C2E12)
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = container,
        contentColor = content,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

/** Map-unavailable notice over the visible map band. */
@Composable
private fun MapUnavailableFloatingCard(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        contentColor = ToiBrand.Navy,
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Bản đồ tạm thời không khả dụng",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = ToiBrand.Navy,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Kiểm tra kết nối mạng rồi thử lại. Bạn vẫn có thể nhập tọa độ thủ công.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Text(
                    text = "Thử lại",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/** Map-unavailable notice for compact windows where the map band is behind the sheet. */
@Composable
private fun MapUnavailableInlineCard(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BookingCard(
        modifier = modifier,
        title = "Bản đồ tạm thời không khả dụng",
        subtitle = "Nhập tọa độ thủ công bên dưới hoặc thử lại.",
        contentSpacing = 4.dp,
    ) {
        TextButton(
            onClick = onRetry,
            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
        ) {
            Text(
                text = "Thử lại",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Floating TỚI wordmark chip used over the map. */
@Composable
private fun BookingWordmarkChip(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.96f),
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .background(ToiBrand.Navy, RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "t",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Black,
                )
            }
            Text(
                text = "tới",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.6).sp,
                color = ToiBrand.Navy,
                modifier = Modifier.padding(start = 5.dp)
            )
        }
    }
}

/** TỚI service tile: selected state carries a 2 dp orange border. */
@Composable
private fun BookingServiceCard(
    icon: ImageVector,
    title: String,
    price: String,
    eta: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.RadioButton,
            ),
        shape = RoundedCornerShape(18.dp),
        color = if (selected) ToiBrand.Mint.copy(alpha = 0.72f) else Color.White,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) ToiBrand.Coral else ToiBrand.Line
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = if (selected) ToiBrand.Coral else ToiBrand.Sand,
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) Color.White else ToiBrand.Navy,
                    modifier = Modifier.size(22.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp)
            )
            Text(
                text = price,
                style = MaterialTheme.typography.labelLarge,
                color = ToiBrand.Navy,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 2.dp)
            )
            Text(
                text = eta,
                style = MaterialTheme.typography.labelSmall,
                // Slightly stronger than Muted so small copy still clears
                // 4.5:1 on the selected peach tile.
                color = Color(0xFF555A62),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 1.dp)
            )
        }
    }
}

internal fun serviceTierLabel(tier: String): String = when (tier) {
    RiderBookingInput.MOTORBIKE -> "Xe máy"
    RiderBookingInput.CAR -> "Ô tô"
    RiderBookingInput.LARGE_CAR -> "Xe lớn"
    else -> tier
}

internal fun paymentMethodLabel(method: String): String = when (method) {
    RiderBookingInput.CASH -> "Tiền mặt"
    RiderBookingInput.CARD -> "Thẻ"
    RiderBookingInput.WALLET -> "Ví điện tử"
    else -> method
}

private val quoteExpiryFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

internal fun formatQuoteExpiry(expiresAt: java.time.Instant): String =
    quoteExpiryFormatter.format(expiresAt)

internal fun formatQuoteMoney(amountMinor: Long, currency: String): String =
    formatFareAmount(amountMinor, currency)

private fun formatQuoteDistance(distanceKm: Double): String =
    String.format(Locale.US, "%.1f km", distanceKm).replace('.', ',')

/**
 * Manual coordinate fallback. Uses the SAME canonical actions as the map and
 * search paths; nothing here forks a second source of truth.
 */
@Composable
internal fun ManualCoordinateFields(
    input: RiderBookingInput,
    onAction: (RiderBookingUiAction) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.medium)) {
        OutlinedTextField(
            value = input.pickupLatitude,
            onValueChange = { onAction(RiderBookingUiAction.PickupLatitudeChanged(it)) },
            label = { Text("Vĩ độ điểm đón") },
            placeholder = { Text("10.772") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = input.pickupLongitude,
            onValueChange = { onAction(RiderBookingUiAction.PickupLongitudeChanged(it)) },
            label = { Text("Kinh độ điểm đón") },
            placeholder = { Text("106.698") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = input.dropoffLatitude,
            onValueChange = { onAction(RiderBookingUiAction.DropoffLatitudeChanged(it)) },
            label = { Text("Vĩ độ điểm đến") },
            placeholder = { Text("10.818") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = input.dropoffLongitude,
            onValueChange = { onAction(RiderBookingUiAction.DropoffLongitudeChanged(it)) },
            label = { Text("Kinh độ điểm đến") },
            placeholder = { Text("106.652") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Shared parse gate for rendering summaries; submit-time parsing stays in the ViewModel. */
internal fun parsePointOrNull(latitude: String, longitude: String): GeoPoint? {
    val lat = latitude.toDoubleOrNull() ?: return null
    val lon = longitude.toDoubleOrNull() ?: return null
    return try {
        GeoPoint(latitude = lat, longitude = lon)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * Primary pickup summary: a real selected label when one exists, otherwise a
 * human description of the selected point. Raw coordinates are deliberately
 * excluded and only rendered behind the explicit "Tọa độ" disclosure.
 */
internal fun pickupSummary(label: String?, point: GeoPoint?): String? =
    label?.takeIf { it.isNotBlank() }
        ?: point?.let { "Vị trí đã chọn" }

/** Dropoff counterpart of [pickupSummary]; also never leaks raw coordinates. */
internal fun dropoffSummary(label: String?, point: GeoPoint?): String? =
    label?.takeIf { it.isNotBlank() }
        ?: point?.let { "Điểm đến đã chọn" }
