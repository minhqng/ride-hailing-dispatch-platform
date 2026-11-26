package dev.ridehailing.mobile.presentation.toi.rider

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.components.RouteStops
import dev.ridehailing.mobile.presentation.toi.ToiBottomNav
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.ToiTripRecord
import dev.ridehailing.mobile.presentation.toi.formatVnd

@Composable
fun ToiTripHistoryScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var filter by rememberSaveable { mutableStateOf(0) }
    var selectedTrip by remember { mutableStateOf<ToiTripRecord?>(null) }

    LaunchedEffect(state.isBackend) {
        if (state.isBackend) state.refreshHistory()
    }

    val trips = when (filter) {
        0 -> state.history.toList()
        1 -> state.history.filter { it.completed }
        else -> state.history.filter { !it.completed }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier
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
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Chuyến đi của bạn",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${state.history.size} chuyến",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HistoryFilterTab(
                text = "Tất cả",
                selected = filter == 0,
                modifier = Modifier.weight(1f),
                onClick = { filter = 0 }
            )
            HistoryFilterTab(
                text = "Đã hoàn thành",
                selected = filter == 1,
                modifier = Modifier.weight(1f),
                onClick = { filter = 1 }
            )
            HistoryFilterTab(
                text = "Đã huỷ",
                selected = filter == 2,
                modifier = Modifier.weight(1f),
                onClick = { filter = 2 }
            )
        }

        Spacer(modifier = Modifier.size(12.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                bottom = 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (trips.isEmpty()) {
                item {
                    EmptyTrips(isCancelledFilter = filter == 2)
                }
            } else {
                items(trips, key = { it.id }) { trip ->
                    TripHistoryCard(
                        trip = trip,
                        onClick = { selectedTrip = trip }
                    )
                }
            }
        }

        ToiBottomNav(
            selected = 1,
            onCenterAction = { state.riderPrimaryAction() },
            onSelect = { index ->
                when (index) {
                    0 -> state.navigate(ToiDemoScreen.RiderHome)
                    1 -> state.navigate(ToiDemoScreen.TripHistory)
                    2 -> state.navigate(ToiDemoScreen.Promotions)
                    else -> state.navigate(ToiDemoScreen.Account)
                }
            }
        )
    }

    selectedTrip?.let { trip ->
        TripDetailDialog(
            trip = trip,
            onDismiss = { selectedTrip = null }
        )
    }
}

@Composable
private fun HistoryFilterTab(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) ToiBrand.Navy else Color.White,
        border = if (selected) null else BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) Color.White else ToiBrand.Navy,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 9.dp)
        )
    }
}

@Composable
private fun TripHistoryCard(
    trip: ToiTripRecord,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ToiStatusPill(
                    text = if (trip.completed) "Hoàn thành" else "Đã huỷ",
                    icon = if (trip.completed) Icons.Rounded.Check else Icons.Rounded.Close,
                    tint = if (trip.completed) ToiBrand.Teal else ToiBrand.Muted
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = trip.whenLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
            }

            Spacer(modifier = Modifier.size(10.dp))

            RouteStops(
                pickupLabel = "Điểm đón",
                pickupValue = trip.pickup,
                dropoffLabel = "Điểm đến",
                dropoffValue = trip.dropoff
            )

            Spacer(modifier = Modifier.size(8.dp))
            HorizontalDivider(color = ToiBrand.Line)
            Spacer(modifier = Modifier.size(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                ToiInfoChip(
                    icon = when (trip.serviceTitle) {
                        "Xe máy" -> Icons.Rounded.TwoWheeler
                        "Xe lớn" -> Icons.Rounded.DirectionsCar
                        else -> Icons.Rounded.LocalTaxi
                    },
                    text = trip.serviceTitle
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = trip.driverName,
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = formatVnd(trip.fare),
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
            }

            if (trip.rating > 0 || trip.tip > 0) {
                Spacer(modifier = Modifier.size(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (trip.rating > 0) {
                        ToiInfoChip(
                            icon = Icons.Rounded.Star,
                            text = "${trip.rating}/5"
                        )
                    }
                    if (trip.tip > 0) {
                        ToiInfoChip(
                            icon = Icons.Rounded.Payments,
                            text = "Tip +${formatVnd(trip.tip)}"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyTrips(isCancelledFilter: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 56.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .background(ToiBrand.Mint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.ReceiptLong,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(26.dp)
            )
        }
        Text(
            text = if (isCancelledFilter) "Chưa có chuyến nào bị huỷ" else "Chưa có chuyến nào",
            style = MaterialTheme.typography.titleSmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp)
        )
        Text(
            text = "Các chuyến đã huỷ sẽ xuất hiện ở đây.",
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun TripDetailDialog(
    trip: ToiTripRecord,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Chi tiết chuyến đi",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                RouteStops(
                    pickupLabel = "Điểm đón",
                    pickupValue = trip.pickup,
                    dropoffLabel = "Điểm đến",
                    dropoffValue = trip.dropoff
                )
                Spacer(modifier = Modifier.size(12.dp))
                DetailLine(label = "Dịch vụ", value = trip.serviceTitle)
                DetailLine(label = "Thanh toán", value = trip.paymentMethod)
                DetailLine(label = "Tài xế", value = trip.driverName)
                DetailLine(label = "Thời gian", value = trip.whenLabel)
                DetailLine(
                    label = "Trạng thái",
                    value = if (trip.completed) "Hoàn thành" else "Đã huỷ"
                )
                if (trip.rating > 0) {
                    DetailLine(label = "Đánh giá", value = "${trip.rating}/5 ★")
                }
                if (trip.discount > 0) {
                    DetailLine(label = "Ưu đãi", value = "-${formatVnd(trip.discount)}")
                }
                if (trip.tip > 0) {
                    DetailLine(label = "Tip", value = "+${formatVnd(trip.tip)}")
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = ToiBrand.Line
                )
                DetailLine(
                    label = "Tổng cộng",
                    value = formatVnd(trip.fare + trip.tip),
                    emphasize = true
                )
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

@Composable
private fun DetailLine(
    label: String,
    value: String,
    emphasize: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = value,
            style = if (emphasize) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.bodySmall
            },
            color = ToiBrand.Navy,
            fontWeight = if (emphasize) FontWeight.Bold else FontWeight.Medium
        )
    }
}
