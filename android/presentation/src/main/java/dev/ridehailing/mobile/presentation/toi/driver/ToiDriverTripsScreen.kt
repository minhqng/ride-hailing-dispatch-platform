package dev.ridehailing.mobile.presentation.toi.driver

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiBottomNav
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.ToiTripRecord
import dev.ridehailing.mobile.presentation.toi.formatVnd

private val TripFilters = listOf("Tất cả", "Hôm nay", "Hoàn thành")

@Composable
fun ToiDriverTripsScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var filter by rememberSaveable { mutableStateOf(TripFilters.first()) }
    var selectedTripId by remember { mutableStateOf<Long?>(null) }

    val filteredTrips = state.history.filter { record ->
        when (filter) {
            "Hôm nay" -> record.whenLabel.contains("Hôm nay") ||
                record.whenLabel.contains("Vừa xong")
            "Hoàn thành" -> record.completed
            else -> true
        }
    }
    val selectedTrip = selectedTripId?.let { id ->
        state.history.firstOrNull { it.id == id }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        TripsHeader(
            tripCount = state.history.size,
            onBack = { state.back() }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TripFilters.forEach { label ->
                TripsFilterPill(
                    label = label,
                    selected = filter == label,
                    onClick = { filter = label }
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
        ) {
            if (filteredTrips.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 48.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .background(ToiBrand.Mint, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocalTaxi,
                            contentDescription = null,
                            tint = ToiBrand.Teal,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Text(
                        text = "Chưa có chuyến nào trong mục này",
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                    Text(
                        text = "Thử chọn bộ lọc khác để xem lịch sử chuyến.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    TextButton(
                        onClick = { filter = TripFilters.first() },
                        colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Teal)
                    ) {
                        Text(text = "Xem tất cả", fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                filteredTrips.forEach { record ->
                    TripsHistoryCard(
                        record = record,
                        onClick = { selectedTripId = record.id }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }
        }
        ToiBottomNav(
            selected = 1,
            onCenterAction = { state.driverPrimaryAction() },
            driver = true,
            onSelect = { index ->
                when (index) {
                    1 -> state.navigate(ToiDemoScreen.DriverTrips)
                    2 -> state.navigate(ToiDemoScreen.DriverIncome)
                    3 -> state.navigate(ToiDemoScreen.DriverAccount)
                    else -> state.navigate(ToiDemoScreen.DriverHome)
                }
            }
        )
    }

    if (selectedTrip != null) {
        AlertDialog(
            onDismissRequest = { selectedTripId = null },
            shape = RoundedCornerShape(24.dp),
            containerColor = Color.White,
            title = {
                Text(
                    text = "Chi tiết chuyến",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    ToiStatusPill(
                        text = if (selectedTrip.completed) "Hoàn thành" else "Đã huỷ",
                        icon = Icons.Rounded.LocalTaxi,
                        tint = if (selectedTrip.completed) ToiBrand.Teal else ToiBrand.Muted
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    TripsDetailRow(label = "Dịch vụ", value = selectedTrip.serviceTitle)
                    TripsDetailRow(label = "Điểm đón", value = selectedTrip.pickup)
                    TripsDetailRow(label = "Điểm trả", value = selectedTrip.dropoff)
                    TripsDetailRow(label = "Thời gian", value = selectedTrip.whenLabel)
                    TripsDetailRow(label = "Tài xế", value = selectedTrip.driverName)
                    TripsDetailRow(label = "Cước phí", value = formatVnd(selectedTrip.fare))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { selectedTripId = null },
                    colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Teal)
                ) {
                    Text(text = "Đóng", fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun TripsHeader(
    tripCount: Int,
    onBack: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        shadowElevation = 2.dp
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
                    .size(42.dp)
                    .clickable(onClick = onBack),
                shape = CircleShape,
                color = ToiBrand.Sand
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowBack,
                        contentDescription = "Quay lại",
                        tint = ToiBrand.Navy,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = "Chuyến đi",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Lịch sử chuyến của bạn",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
            ToiStatusPill(
                text = "$tripCount chuyến",
                icon = Icons.Rounded.LocalTaxi,
                tint = ToiBrand.Teal
            )
        }
    }
}

@Composable
private fun TripsFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = if (selected) ToiBrand.Navy else Color.White,
        border = if (selected) null else BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) Color.White else ToiBrand.Navy,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun TripsHistoryCard(
    record: ToiTripRecord,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocalTaxi,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = record.dropoff,
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${record.serviceTitle} · ${record.pickup}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = record.whenLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(
                modifier = Modifier.padding(start = 8.dp),
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = formatVnd(record.fare),
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    text = if (record.completed) "Hoàn thành" else "Đã huỷ",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (record.completed) ToiBrand.Online else ToiBrand.Muted,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = ToiBrand.Muted,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(20.dp)
            )
        }
    }
}

@Composable
private fun TripsDetailRow(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            modifier = Modifier.width(86.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = ToiBrand.Navy,
            modifier = Modifier.weight(1f)
        )
    }
}
