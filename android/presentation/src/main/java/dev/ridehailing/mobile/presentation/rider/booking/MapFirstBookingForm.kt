package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.designsystem.components.ActionBar
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.RouteStops
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.map.MapCoordinates
import dev.ridehailing.mobile.presentation.map.MapPointTarget
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.map.RideMapReadiness

/**
 * Calm Mobility map-first booking form (W14 map slice, owner-approved design).
 *
 * UX contract (v1.2 restyle):
 * - Full-bleed map first; a floating route-summary card sits over the map on
 *   regular windows. The four raw coordinate fields survive as an explicit
 *   manual fallback ("Nhập tọa độ thủ công") for when the map cannot load or
 *   the rider prefers typing.
 * - One selection target at a time ("Chọn điểm đón" / "Chọn điểm đến"); a map
 *   tap fills the active target and, when the other end is still empty, the
 *   flow advances automatically. Either point can be re-selected at any time.
 * - The selected coordinates render as "Xác nhận hành trình" via [RouteStops],
 *   so nothing depends on seeing the map or its markers.
 * - Map-unavailable is a first-class state: notice + retry + manual input stay
 *   reachable, selected points are kept, and no success is ever implied.
 * - The primary action lives in a sticky bottom [ActionBar], outside any card.
 *
 * The composable stays presentational: all state flows through
 * [RiderBookingUiState]/[RiderBookingUiAction] and the ViewModel remains the
 * only owner of the CreateRide lifecycle.
 *
 * @param mapReadinessOverride test seam only (null in production): pins the
 *   visible map-readiness state so instrumentation tests are deterministic
 *   without network. Mirrors the existing nullable-parameter test seams.
 */
@Composable
internal fun MapFirstBookingForm(
    input: RiderBookingInput,
    canSubmit: Boolean,
    onAction: (RiderBookingUiAction) -> Unit,
    modifier: Modifier = Modifier,
    mapReadinessOverride: RideMapReadiness? = null,
) {
    var selectionTarget by rememberSaveable { mutableStateOf(MapPointTarget.PICKUP) }
    var manualEntry by rememberSaveable { mutableStateOf(false) }
    var mapAttempt by rememberSaveable { mutableStateOf(0) }
    var mapVisible by rememberSaveable { mutableStateOf(true) }
    var liveReadiness by remember { mutableStateOf(RideMapReadiness.LOADING) }
    val readiness = mapReadinessOverride ?: liveReadiness

    val pickupPoint = parsePointOrNull(input.pickupLatitude, input.pickupLongitude)
    val dropoffPoint = parsePointOrNull(input.dropoffLatitude, input.dropoffLongitude)
    val pickupText = pickupPoint?.let(MapCoordinates::formatPoint) ?: "Chưa chọn"
    val dropoffText = dropoffPoint?.let(MapCoordinates::formatPoint) ?: "Chưa chọn"
    // Spoken route summary: never use the select/unselect state word, which the
    // accessibility checker treats as redundant description text.
    val pickupDescription = pickupPoint?.let(MapCoordinates::formatPoint) ?: "Chưa xác định"
    val dropoffDescription = dropoffPoint?.let(MapCoordinates::formatPoint) ?: "Chưa xác định"

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val compact = maxWidth < 360.dp || maxHeight < 420.dp
        val mapRegionCollapsed = maxHeight < 320.dp
        val mapHeight = when {
            !mapVisible -> 0.dp
            mapRegionCollapsed -> 0.dp
            readiness == RideMapReadiness.UNAVAILABLE ->
                (maxHeight * 0.36f).coerceIn(120.dp, 220.dp)
            else ->
                (maxHeight * 0.56f).coerceIn(if (compact) 110.dp else 220.dp, 420.dp)
        }
        val showFloatingSummary =
            mapVisible && !compact && maxHeight >= 640.dp &&
                readiness != RideMapReadiness.UNAVAILABLE
        val retryMapLoad = {
            mapAttempt += 1
            // Remount triggers a fresh style load; the notice only returns if
            // the retry truly fails again.
            liveReadiness = RideMapReadiness.LOADING
        }

        Column(modifier = Modifier.fillMaxSize()) {
            if (mapVisible && mapHeight > 0.dp) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(mapHeight)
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
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else {
                        MapUnavailableNotice(
                            onRetry = retryMapLoad,
                            compact = compact,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    if (showFloatingSummary) {
                        BookingSummaryCard(
                            pickupText = pickupText,
                            dropoffText = dropoffText,
                            pickupDescription = pickupDescription,
                            dropoffDescription = dropoffDescription,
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
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(
                                    horizontal = Spacing.screenHorizontal,
                                    vertical = Spacing.medium
                                )
                                .testTag("booking_route_summary"),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        horizontal = Spacing.screenHorizontal,
                        vertical = Spacing.medium
                    ),
                verticalArrangement = Arrangement.spacedBy(Spacing.medium),
            ) {
                if (mapVisible && readiness == RideMapReadiness.UNAVAILABLE && mapRegionCollapsed) {
                    MapUnavailableNotice(
                        onRetry = retryMapLoad,
                        compact = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp),
                    )
                }

                if (!showFloatingSummary) {
                    BookingSummaryCard(
                        pickupText = pickupText,
                        dropoffText = dropoffText,
                        pickupDescription = pickupDescription,
                        dropoffDescription = dropoffDescription,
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
                        modifier = Modifier.testTag("booking_route_summary"),
                    )
                }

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
                    SectionCard(
                        modifier = Modifier.testTag("booking_manual_fields"),
                    ) {
                        ManualCoordinateFields(input = input, onAction = onAction)
                    }
                }
            }

            // Sticky primary action: the top-level bottom container, never a
            // child of a card or of the scrolling content.
            ActionBar {
                PrimaryButton(
                    text = "Đặt xe",
                    onClick = { onAction(RiderBookingUiAction.SubmitRide) },
                    enabled = canSubmit,
                    modifier = Modifier.testTag("booking_submit"),
                )
            }
        }
    }
}

/** Floating header + route summary shown over the map on regular windows. */
@Composable
private fun BookingSummaryCard(
    pickupText: String,
    dropoffText: String,
    pickupDescription: String,
    dropoffDescription: String,
    mapVisible: Boolean,
    onChangePickup: () -> Unit,
    onChangeDropoff: () -> Unit,
    onToggleMap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        modifier = modifier,
        contentPadding = PaddingValues(Spacing.cardPadding),
        contentSpacing = Spacing.small,
    ) {
        ScreenHeader(
            title = "Đi đâu hôm nay?"
        )
        Text(
            text = "Xác nhận hành trình",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        RouteStops(
            pickupLabel = "Điểm đón",
            pickupValue = pickupText,
            dropoffLabel = "Điểm đến",
            dropoffValue = dropoffText,
            modifier = Modifier.semantics {
                contentDescription =
                    "Điểm đón: $pickupDescription. Điểm đến: $dropoffDescription."
            }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
            TextButton(
                onClick = onChangePickup,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = "Đổi điểm đón" }
            ) {
                Text(text = "Đổi điểm đón", style = MaterialTheme.typography.labelLarge)
            }
            TextButton(
                onClick = onChangeDropoff,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = "Đổi điểm đến" }
            ) {
                Text(text = "Đổi điểm đến", style = MaterialTheme.typography.labelLarge)
            }
        }
        TextButton(
            onClick = onToggleMap,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("booking_map_toggle")
        ) {
            Text(
                text = if (mapVisible) "Ẩn bản đồ" else "Hiện bản đồ",
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

/** Bottom-sheet style card for target selection, fare summary and manual entry. */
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

    SectionCard(
        title = "Chọn điểm",
        subtitle = "Chọn mục tiêu rồi chạm bản đồ, hoặc nhập tọa độ thủ công.",
        contentSpacing = Spacing.small,
    ) {
        SelectionTargets(
            selectionTarget = selectionTarget,
            pickupSelected = pickupSelected,
            dropoffSelected = dropoffSelected,
            onSelectTarget = onSelectTarget,
        )
        StatusChip(
            label = if (canSubmit) "Sẵn sàng đặt xe" else "Chưa đủ thông tin chuyến đi",
            style = if (canSubmit) StatusStyle.SUCCESS else StatusStyle.NEUTRAL,
        )
        Text(
            text = helperText,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        InfoRow(label = "Giá cước", value = "Chưa xác định")
        TextButton(
            onClick = onToggleManualEntry,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("booking_manual_entry_toggle")
        ) {
            Text(
                text = if (manualEntry) "Ẩn nhập tọa độ" else "Nhập tọa độ thủ công",
                style = MaterialTheme.typography.labelLarge,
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
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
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
                .semantics {
                    contentDescription = "Chọn lại điểm đón trên bản đồ"
                },
            colors = FilterChipDefaults.filterChipColors(),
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
                .semantics {
                    contentDescription = "Chọn lại điểm đến trên bản đồ"
                },
            colors = FilterChipDefaults.filterChipColors(),
        )
    }
}

/**
 * Map-unavailable notice: explicit text + retry; never a silent blank map.
 * The compact variant is used in short windows where the full explanation
 * cannot fit inside the map region.
 */
@Composable
private fun MapUnavailableNotice(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (compact) Spacing.medium else Spacing.large),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Bản đồ tạm thời không khả dụng",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            if (!compact) {
                Text(
                    text = "Kiểm tra kết nối mạng rồi thử lại. Bạn vẫn có thể nhập tọa độ thủ công bên dưới.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = Spacing.small),
                )
            }
            TextButton(
                onClick = onRetry,
                modifier = Modifier
                    .padding(top = if (compact) Spacing.extraSmall else Spacing.medium)
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Text(text = "Thử lại", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * Manual coordinate fallback. Uses the SAME canonical actions as before the
 * map slice; nothing here forks a second source of truth.
 */
@Composable
internal fun ManualCoordinateFields(
    input: RiderBookingInput,
    onAction: (RiderBookingUiAction) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.medium)) {
        Text(
            text = "Tọa độ thủ công",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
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
