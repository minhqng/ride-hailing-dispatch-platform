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
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiBottomNav
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.formatVnd
import dev.ridehailing.mobile.presentation.toi.toiEarningsBars

private val IncomePeriods = listOf("Hôm nay", "Tuần này", "Tháng này")

@Composable
fun ToiDriverIncomeScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var period by rememberSaveable { mutableStateOf(0) }
    val periodLabel = IncomePeriods[period]
    val windowDays = when (period) {
        0 -> 1
        1 -> 7
        else -> 30
    }
    LaunchedEffect(period, state.isBackend) {
        if (state.isBackend) state.refreshDriverEarnings(windowDays)
    }
    val backendSummary = state.earningsSummary?.takeIf { state.earningsDays == windowDays }
    val total = backendSummary?.totalMinor ?: when (period) {
        1 -> state.driverIncomeToday + 6_450_000L
        2 -> state.driverIncomeToday + 24_800_000L
        else -> state.driverIncomeToday
    }
    val trips = backendSummary?.completedTrips ?: when (period) {
        1 -> state.driverTripsToday + 60
        2 -> state.driverTripsToday + 274
        else -> state.driverTripsToday
    }
    val backendBars = state.earningsDaily
        ?.takeIf { state.earningsDays == windowDays }
        ?.days
        ?.let { toiEarningsBars(it) }
        ?.takeIf { it.isNotEmpty() }
    val chartTitle = when {
        backendBars != null -> "Thu nhập theo ngày"
        period == 1 -> "Thu nhập theo ngày"
        period == 2 -> "Thu nhập theo tuần"
        else -> "Thu nhập theo khung giờ"
    }
    val bars = backendBars ?: when (period) {
        1 -> listOf(
            "T2" to 0.55f,
            "T3" to 0.70f,
            "T4" to 0.48f,
            "T5" to 0.82f,
            "T6" to 0.95f,
            "T7" to 1.00f,
            "CN" to 0.60f
        )
        2 -> listOf(
            "Tuần 1" to 0.62f,
            "Tuần 2" to 0.78f,
            "Tuần 3" to 0.90f,
            "Tuần 4" to 1.00f
        )
        else -> listOf(
            "6h" to 0.20f,
            "9h" to 0.45f,
            "12h" to 0.75f,
            "15h" to 0.50f,
            "18h" to 1.00f,
            "21h" to 0.65f
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        IncomeHeader(onBack = { state.back() })
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IncomePeriods.forEachIndexed { index, label ->
                IncomePeriodPill(
                    label = label,
                    selected = period == index,
                    onClick = { period = index }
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(ToiBrand.Navy, ToiBrand.NavySoft)
                        )
                    )
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Thu nhập ${periodLabel.lowercase()}",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = 0.7f)
                            )
                            Text(
                                text = formatVnd(total),
                                style = MaterialTheme.typography.headlineLarge,
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "$trips chuyến đã hoàn thành",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.75f)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .background(Color.White.copy(alpha = 0.12f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.TrendingUp,
                                contentDescription = null,
                                tint = ToiBrand.TealBright,
                                modifier = Modifier.size(23.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(
                        onClick = {
                            state.showNotice(
                                "Đã gửi yêu cầu rút ${formatVnd(total)} về tài khoản nhận tiền (demo)."
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ToiBrand.TealBright,
                            contentColor = ToiBrand.Navy
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccountBalanceWallet,
                            contentDescription = null,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                        Text(text = "Rút tiền", fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            if (total == 0L && trips == 0) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, ToiBrand.Line)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .background(ToiBrand.Mint, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Payments,
                                contentDescription = null,
                                tint = ToiBrand.Teal,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Text(
                            text = "Chưa có thu nhập trong kỳ này",
                            style = MaterialTheme.typography.titleSmall,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 10.dp)
                        )
                        Text(
                            text = "Hoàn thành chuyến để bắt đầu theo dõi thu nhập.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            } else {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = chartTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = ToiBrand.Navy,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Đơn vị: nghìn đồng",
                                style = MaterialTheme.typography.labelSmall,
                                color = ToiBrand.Muted
                            )
                        }
                        ToiInfoChip(
                            icon = Icons.Rounded.TrendingUp,
                            text = "+12%"
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(124.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        bars.forEach { bar ->
                            val isPeak = bar.second == 1.00f
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Bottom
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth(),
                                    contentAlignment = Alignment.BottomCenter
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(0.52f)
                                            .height((96f * bar.second).dp)
                                            .clip(
                                                RoundedCornerShape(
                                                    topStart = 8.dp,
                                                    topEnd = 8.dp
                                                )
                                            )
                                            .background(
                                                if (isPeak) ToiBrand.Teal
                                                else ToiBrand.Teal.copy(alpha = 0.32f)
                                            )
                                    )
                                }
                                Text(
                                    text = bar.first,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isPeak) ToiBrand.Teal else ToiBrand.Muted,
                                    fontWeight = if (isPeak) FontWeight.Bold else FontWeight.Medium
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IncomeStatTile(
                    icon = Icons.Rounded.LocalTaxi,
                    value = trips.toString(),
                    label = "Số chuyến",
                    modifier = Modifier.weight(1f)
                )
                IncomeStatTile(
                    icon = Icons.Rounded.Payments,
                    value = formatVnd(total / trips.coerceAtLeast(1)),
                    label = "Trung bình/chuyến",
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            }
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .background(ToiBrand.Mint, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccountBalanceWallet,
                            contentDescription = null,
                            tint = ToiBrand.Teal,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 10.dp)
                    ) {
                        Text(
                            text = "Tài khoản nhận tiền",
                            style = MaterialTheme.typography.titleSmall,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Ví TỚI · •••• 1234",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ToiStatusPill(
                        text = "Đã liên kết",
                        icon = Icons.Rounded.AccountBalanceWallet,
                        tint = ToiBrand.Teal
                    )
                }
            }
        }
        ToiBottomNav(
            selected = 2,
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
}

@Composable
private fun IncomeHeader(onBack: () -> Unit) {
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
                    text = "Thu nhập",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Theo dõi thu nhập và rút tiền",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
            ToiInfoChip(
                icon = Icons.Rounded.TrendingUp,
                text = "4.9★"
            )
        }
    }
}

@Composable
private fun IncomePeriodPill(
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
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun IncomeStatTile(
    icon: ImageVector,
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
