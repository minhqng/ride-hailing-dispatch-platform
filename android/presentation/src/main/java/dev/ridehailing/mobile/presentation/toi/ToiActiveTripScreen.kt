package dev.ridehailing.mobile.presentation.toi

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.designsystem.components.RouteStops
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTrip

/**
 * Points handed to the active-trip map. A backend Trip is authoritative; the
 * demo pair is used only when no Trip snapshot exists, and its fallback is
 * flagged so the UI can say "Bản đồ demo". The Trip contract carries no driver
 * coordinate, so no driver marker is drawn.
 */
internal data class ToiActiveTripMapPoints(
    val pickup: GeoPoint,
    val dropoff: GeoPoint,
    val driver: GeoPoint?,
    val usesDemoFallback: Boolean,
)

internal fun toiActiveTripMapPoints(trip: ToiBackendTrip?): ToiActiveTripMapPoints {
    if (trip == null) {
        return ToiActiveTripMapPoints(
            pickup = ToiDemoData.pickup,
            dropoff = ToiDemoData.dropoff,
            driver = null,
            usesDemoFallback = true,
        )
    }
    return ToiActiveTripMapPoints(
        pickup = trip.pickup.toGeoPoint(),
        dropoff = trip.dropoff.toGeoPoint(),
        driver = null,
        usesDemoFallback = false,
    )
}

@Composable
fun ToiActiveTripScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var showPaymentDialog by remember { mutableStateOf(false) }
    var showCancelDialog by remember { mutableStateOf(false) }
    val mapPoints = toiActiveTripMapPoints(state.backendTrip)

    LaunchedEffect(Unit) {
        if (state.isBackend) state.ensureBackendPolling()
    }

    LaunchedEffect(mapPoints.pickup, mapPoints.dropoff) {
        val routeMatchesPoints = state.route.firstOrNull() == mapPoints.pickup &&
            state.route.lastOrNull() == mapPoints.dropoff
        if (!routeMatchesPoints ||
            state.routeState == ToiRouteState.Idle ||
            state.routeState == ToiRouteState.Fallback
        ) {
            state.refreshRoute()
        }
    }

    val stage = state.tripStage
    val headline = when (stage) {
        ToiTripStage.ArrivedPickup -> "Tài xế đã đến"
        ToiTripStage.InTrip -> "Đang di chuyển"
        ToiTripStage.Completed -> "Chuyến đã hoàn tất"
        else -> "Tài xế đang đến"
    }
    val subtitle = when (stage) {
        ToiTripStage.ArrivedPickup -> "Tài xế đang chờ bạn tại điểm hẹn"
        ToiTripStage.InTrip -> "Bạn đang trên đường tới điểm đến"
        ToiTripStage.Completed -> "Cảm ơn bạn đã đi cùng TỚI"
        else -> "Tài xế đã nhận chuyến và đang di chuyển tới bạn"
    }
    val statusText = when (stage) {
        ToiTripStage.ArrivedPickup -> "Đã đến"
        ToiTripStage.InTrip -> "Đang chở khách"
        ToiTripStage.Completed -> "Hoàn tất"
        else -> "Đang đến"
    }
    val statusIcon = when (stage) {
        ToiTripStage.ArrivedPickup -> Icons.Rounded.Place
        ToiTripStage.InTrip -> Icons.Rounded.DirectionsCar
        else -> Icons.Rounded.LocalTaxi
    }
    val etaLabel = when (stage) {
        ToiTripStage.ArrivedPickup -> "Đang chờ"
        ToiTripStage.InTrip -> "12 phút"
        else -> ToiDemoData.ETA
    }
    val progressStep = when (stage) {
        ToiTripStage.DriverAssigned -> 0
        ToiTripStage.ArrivedPickup -> 1
        ToiTripStage.InTrip -> 2
        ToiTripStage.Completed -> 3
        else -> 0
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
            .navigationBarsPadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            RideMap(
                pickup = mapPoints.pickup,
                dropoff = mapPoints.dropoff,
                onMapTap = {},
                contentDescription = "Bản đồ hành trình TỚI",
                route = state.route,
                driver = mapPoints.driver,
                initialCenter = mapPoints.pickup,
                initialZoom = 12.2,
                modifier = Modifier.fillMaxSize()
            )

            if (mapPoints.usesDemoFallback) {
                ToiInfoChip(
                    icon = Icons.Rounded.Place,
                    text = "Bản đồ demo",
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, bottom = 16.dp)
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(130.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.92f),
                                Color.Transparent
                            )
                        )
                    )
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .size(44.dp)
                        .clickable { state.back() },
                    shape = CircleShape,
                    color = Color.White,
                    shadowElevation = 5.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowBack,
                            contentDescription = "Quay lại",
                            tint = ToiBrand.Navy,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
                ToiDynamicIsland(
                    stage = stage,
                    eta = etaLabel,
                    pickup = state.pickupLabel,
                    dropoff = state.dropoffLabel,
                    modifier = Modifier.align(Alignment.TopCenter),
                    driverLine = if (state.isBackend) "Chuyến thật · backend" else "Nguyễn Minh · 29A-123.45"
                )
            }

            ToiMapControls(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp),
                onRecenter = {
                    state.showNotice("Đã căn giữa điểm đón hiện tại.")
                }
            )
        }

        ToiSheet {
            Column(modifier = Modifier.padding(top = 14.dp, bottom = 10.dp)) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )

                Spacer(modifier = Modifier.height(12.dp))

                val backendDriverId = state.backendTrip?.assignedDriverId
                ToiDriverCard(
                    name = if (state.isBackend) {
                        backendDriverId?.takeIf { it.isNotBlank() } ?: "Tài xế TỚI"
                    } else {
                        ToiDemoData.DRIVER_NAME
                    },
                    initials = if (state.isBackend) "TX" else ToiDemoData.DRIVER_INITIALS,
                    rating = if (state.isBackend) "—" else ToiDemoData.DRIVER_RATING,
                    car = if (state.isBackend) "Chuyến backend" else ToiDemoData.CAR,
                    plate = if (state.isBackend) "—" else ToiDemoData.PLATE,
                    onCall = {
                        val name = if (state.isBackend) "tài xế" else ToiDemoData.DRIVER_NAME
                        state.showNotice("Đang gọi $name…")
                    },
                    onChat = {
                        state.showNotice("Đã mở trò chuyện với tài xế.")
                    }
                )

                Spacer(modifier = Modifier.height(14.dp))

                ToiTripProgress(currentStep = progressStep)

                if (state.isBackend &&
                    state.tripStage != ToiTripStage.InTrip &&
                    state.tripStage != ToiTripStage.Completed
                ) {
                    Spacer(modifier = Modifier.height(12.dp))
                    BackendPickupPinCard(pin = state.pickupPin)
                }

                Spacer(modifier = Modifier.height(12.dp))

                RouteStops(
                    pickupLabel = "Điểm đón",
                    pickupValue = state.pickupLabel,
                    dropoffLabel = "Điểm đến",
                    dropoffValue = state.dropoffLabel
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Thanh toán",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { showPaymentDialog = true }
                    ) {
                        ToiInfoChip(
                            icon = Icons.Rounded.Payments,
                            text = state.paymentMethod
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = state.fareLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { showCancelDialog = true },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Text(
                            text = "Huỷ chuyến",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    if (!state.isBackend) {
                        TextButton(
                            onClick = { state.endRiderTrip() },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = ToiBrand.Teal
                            )
                        ) {
                            Text(
                                text = "Kết thúc chuyến (demo)",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                if (state.isBackend) {
                    Text(
                        text = "Chuyến backend tự hoàn tất khi tài xế kết thúc.",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted
                    )
                }

                Text(
                    text = "",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
            }
        }
    }

    if (showPaymentDialog) {
        TripPaymentDialog(
            current = state.paymentMethod,
            onSelect = { method ->
                state.setPayment(method)
                showPaymentDialog = false
                state.showNotice("Đã chọn thanh toán: $method")
            },
            onDismiss = { showPaymentDialog = false }
        )
    }

    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            title = {
                Text(
                    text = "Huỷ chuyến đi?",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = if (stage == ToiTripStage.InTrip) {
                        "Bạn đang trên đường tới điểm đến. Bạn chắc chắn muốn huỷ chuyến?"
                    } else {
                        "Tài xế đang trên đường tới điểm hẹn. Bạn chắc chắn muốn huỷ chuyến?"
                    }
                )
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) {
                    Text(
                        text = "Giữ chuyến",
                        color = ToiBrand.Teal,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelDialog = false
                        state.cancelTrip()
                    }
                ) {
                    Text(
                        text = "Huỷ chuyến",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        )
    }
}

@Composable
private fun BackendPickupPinCard(pin: String?) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Mint,
        border = androidx.compose.foundation.BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.28f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(ToiBrand.Teal.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(21.dp)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp)
            ) {
                Text(
                    text = "Mã PIN điểm đón",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
                Text(
                    text = pin ?: "Đang lấy PIN…",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = if (pin != null) {
                        "Đọc mã này cho tài xế khi lên xe."
                    } else {
                        "Backend sẽ cấp mã khi chuyến sẵn sàng."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
            }
        }
    }
}

@Composable
private fun TripPaymentDialog(
    current: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Phương thức thanh toán",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                ToiDemoCatalog.paymentMethods.forEach { method ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(method) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = method == current,
                            onClick = { onSelect(method) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = ToiBrand.Teal
                            )
                        )
                        Text(
                            text = method,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ToiBrand.Navy,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Đóng",
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}
