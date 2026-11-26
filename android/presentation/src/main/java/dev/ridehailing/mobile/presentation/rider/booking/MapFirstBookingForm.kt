package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.map.MapCoordinates
import dev.ridehailing.mobile.presentation.map.MapPointTarget
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.map.RideMapReadiness

/**
 * Calm Mobility map-first booking form (W14 map slice, owner-approved design).
 *
 * UX contract:
 * - Real OpenFreeMap map first; the four raw coordinate fields survive as an
 *   explicit manual fallback ("Nhập tọa độ thủ công") for when the map cannot
 *   load or the rider prefers typing.
 * - One selection target at a time ("Điểm đón" / "Điểm đến"); a map tap fills
 *   the active target and, when the other end is still empty, the flow advances
 *   automatically. Either point can be re-selected at any time.
 * - The selected coordinates render as a text summary ("Xác nhận hành trình"),
 *   so nothing depends on seeing the map or its markers.
 * - Map-unavailable is a first-class state: notice + retry + manual input stay
 *   reachable, selected points are kept, and no success is ever implied.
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

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val mapHeight = (maxHeight / 2).coerceIn(120.dp, 340.dp)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(Spacing.large),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium),
        ) {
            Text(
                text = "Đi đâu hôm nay?",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "Chọn điểm đón và điểm đến trên bản đồ.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SelectionTargets(
                selectionTarget = selectionTarget,
                pickupSelected = pickupPoint != null,
                dropoffSelected = dropoffPoint != null,
                onSelectTarget = { selectionTarget = it },
            )

            Text(
                text = when (readiness) {
                    RideMapReadiness.UNAVAILABLE ->
                        "Bản đồ chưa tải được. Bạn vẫn có thể chọn lại sau hoặc nhập tọa độ thủ công."
                    else ->
                        "Chạm bản đồ để chọn ${if (selectionTarget == MapPointTarget.PICKUP) "điểm đón" else "điểm đến"}."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
                TextButton(onClick = { mapVisible = !mapVisible }) {
                    Text(if (mapVisible) "Ẩn bản đồ" else "Hiện bản đồ")
                }
                TextButton(onClick = { manualEntry = !manualEntry }) {
                    Text(if (manualEntry) "Ẩn nhập tọa độ" else "Nhập tọa độ thủ công")
                }
                if (readiness != RideMapReadiness.UNAVAILABLE) {
                    TextButton(onClick = {
                        mapAttempt += 1
                        liveReadiness = RideMapReadiness.LOADING
                    }) { Text("Tải lại bản đồ") }
                }
            }
            Text(
                text = when (readiness) {
                    RideMapReadiness.LOADING -> "Đang tải kiểu bản đồ. Bạn vẫn có thể nhập tọa độ thủ công."
                    RideMapReadiness.READY -> "Kiểu bản đồ đã sẵn sàng; các ô bản đồ có thể vẫn đang tải."
                    RideMapReadiness.UNAVAILABLE -> "Không tải được bản đồ. Nhập tọa độ thủ công hoặc thử lại."
                },
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
            )
            if (mapVisible) {
                if (readiness != RideMapReadiness.UNAVAILABLE) {
                    key(mapAttempt) {
                        RideMap(
                            pickup = pickupPoint,
                            dropoff = dropoffPoint,
                            onMapTap = { point ->
                                onAction(RiderBookingUiAction.MapPointSelected(selectionTarget, point))
                                // Hand the other end the next tap while the trip is incomplete.
                                if (selectionTarget == MapPointTarget.PICKUP && input.dropoffLatitude.isBlank()) {
                                    selectionTarget = MapPointTarget.DROPOFF
                                } else if (selectionTarget == MapPointTarget.DROPOFF && input.pickupLatitude.isBlank()) {
                                    selectionTarget = MapPointTarget.PICKUP
                                }
                            },
                            contentDescription =
                                "Bản đồ chọn điểm đón và điểm đến. Chạm để chọn ${
                                    if (selectionTarget == MapPointTarget.PICKUP) "điểm đón" else "điểm đến"
                                }.",
                            onReadinessChange = { liveReadiness = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(mapHeight),
                        )
                    }
                } else {
                    MapUnavailableNotice(
                        onRetry = {
                            mapAttempt += 1
                            // Remount triggers a fresh style load; the notice only
                            // returns if the retry truly fails again.
                            liveReadiness = RideMapReadiness.LOADING
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp),
                    )
                }
            }

            JourneySummary(
                pickup = pickupPoint,
                dropoff = dropoffPoint,
                onChangePickup = {
                    selectionTarget = MapPointTarget.PICKUP
                    manualEntry = false
                },
                onChangeDropoff = {
                    selectionTarget = MapPointTarget.DROPOFF
                    manualEntry = false
                },
            )

            PrimaryButton(
                text = "Đặt xe",
                onClick = { onAction(RiderBookingUiAction.SubmitRide) },
                enabled = canSubmit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            )

            if (manualEntry || readiness == RideMapReadiness.UNAVAILABLE) {
                ManualCoordinateFields(input = input, onAction = onAction)
            }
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
                    text = if (pickupSelected) "Điểm đón — đã chọn" else "Điểm đón",
                    style = MaterialTheme.typography.labelLarge,
                )
            },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics {
                    contentDescription =
                        "Chọn lại điểm đón trên bản đồ. " +
                            if (pickupSelected) "Điểm đón đã được chọn." else "Điểm đón chưa chọn."
                },
            colors = FilterChipDefaults.filterChipColors(),
        )
        FilterChip(
            selected = selectionTarget == MapPointTarget.DROPOFF,
            onClick = { onSelectTarget(MapPointTarget.DROPOFF) },
            label = {
                Text(
                    text = if (dropoffSelected) "Điểm đến — đã chọn" else "Điểm đến",
                    style = MaterialTheme.typography.labelLarge,
                )
            },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics {
                    contentDescription =
                        "Chọn lại điểm đến trên bản đồ. " +
                            if (dropoffSelected) "Điểm đến đã được chọn." else "Điểm đến chưa chọn."
                },
            colors = FilterChipDefaults.filterChipColors(),
        )
    }
}

/**
 * "Xác nhận hành trình" summary: the platform-independent source of truth the
 * rider reviews before pressing "Đặt xe". Visible text always carries the full
 * coordinate pair; screen readers receive the same sentence.
 */
@Composable
private fun JourneySummary(
    pickup: GeoPoint?,
    dropoff: GeoPoint?,
    onChangePickup: () -> Unit,
    onChangeDropoff: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.small),
        ) {
            Text(
                text = "Xác nhận hành trình",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            JourneyPointRow(
                label = "A · Điểm đón",
                point = pickup,
                changeLabel = "Đổi điểm đón",
                onChange = onChangePickup,
            )
            JourneyPointRow(
                label = "B · Điểm đến",
                point = dropoff,
                changeLabel = "Đổi điểm đến",
                onChange = onChangeDropoff,
            )
        }
    }
}

@Composable
private fun JourneyPointRow(
    label: String,
    point: GeoPoint?,
    changeLabel: String,
    onChange: () -> Unit,
) {
    val coordinateText = point?.let { MapCoordinates.formatPoint(it) }
        ?: "Chưa chọn — chạm bản đồ"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "$label: $coordinateText"
            },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = coordinateText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        TextButton(
            onClick = onChange,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = changeLabel },
        ) {
            Text(
                text = "Đổi",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Map-unavailable notice: explicit text + retry; never a silent blank map. */
@Composable
private fun MapUnavailableNotice(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.large),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Bản đồ tạm thời không khả dụng",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "Kiểm tra kết nối mạng rồi thử lại. Bạn vẫn có thể nhập tọa độ thủ công bên dưới.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.small),
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier
                    .padding(top = Spacing.medium)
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
            label = { Text("Pickup Latitude") },
            placeholder = { Text("10.772") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = input.pickupLongitude,
            onValueChange = { onAction(RiderBookingUiAction.PickupLongitudeChanged(it)) },
            label = { Text("Pickup Longitude") },
            placeholder = { Text("106.698") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = input.dropoffLatitude,
            onValueChange = { onAction(RiderBookingUiAction.DropoffLatitudeChanged(it)) },
            label = { Text("Dropoff Latitude") },
            placeholder = { Text("10.818") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = input.dropoffLongitude,
            onValueChange = { onAction(RiderBookingUiAction.DropoffLongitudeChanged(it)) },
            label = { Text("Dropoff Longitude") },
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
