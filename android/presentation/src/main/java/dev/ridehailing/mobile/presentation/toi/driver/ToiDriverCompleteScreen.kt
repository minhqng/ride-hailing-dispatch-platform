package dev.ridehailing.mobile.presentation.toi.driver

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.formatVnd

@Composable
fun ToiDriverCompleteScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    val tip = state.lastTip
    val total = state.fareAmount + tip
    val shownRating = state.lastRating.takeIf { it > 0 } ?: 5

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(ToiBrand.Navy, ToiBrand.NavySoft)
                    )
                )
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier
                        .size(42.dp)
                        .clickable { state.back() },
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.12f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowBack,
                            contentDescription = "Quay lại",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                ToiStatusPill(
                    text = "Đã hoàn thành",
                    icon = Icons.Rounded.Check,
                    tint = ToiBrand.TealBright
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Chuyến đã hoàn thành",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f)
            )
            Text(
                text = formatVnd(total),
                style = MaterialTheme.typography.displaySmall,
                color = Color.White,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "Thực nhận · Đã cộng vào thu nhập hôm nay",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.75f)
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Biên lai chuyến",
                            style = MaterialTheme.typography.titleMedium,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        ToiStatusPill(
                            text = "Đã thanh toán",
                            icon = Icons.Rounded.Check,
                            tint = ToiBrand.Teal
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    ReceiptLine(label = "Cước phí", value = state.fareLabel)
                    ReceiptLine(label = "Tip từ khách", value = formatVnd(tip))
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(ToiBrand.Line)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = ToiBrand.Sand
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            ReceiptLine(
                                label = "Tổng nhận",
                                value = formatVnd(total),
                                emphasized = true
                            )
                            ReceiptLine(label = "Thanh toán", value = state.paymentMethod)
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    ReceiptStopRow(
                        icon = Icons.Rounded.MyLocation,
                        label = "Điểm đón",
                        value = state.pickupLabel
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ReceiptStopRow(
                        icon = Icons.Rounded.Place,
                        label = "Điểm trả",
                        value = state.dropoffLabel
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ReceiptLine(
                        label = "Quãng đường",
                        value = "${state.distanceKm.toString().replace('.', ',')} km"
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Khách đã đánh giá $shownRating sao",
                            style = MaterialTheme.typography.titleSmall,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        Row(modifier = Modifier.padding(top = 4.dp)) {
                            repeat(shownRating) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = ToiBrand.Amber,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                        Text(
                            text = "Cảm ơn bạn đã hoàn thành chuyến an toàn.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .background(ToiBrand.Mint, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = ToiBrand.Teal,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color.White,
            shadowElevation = 12.dp
        ) {
            Column(
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                OutlinedButton(
                    onClick = { state.navigate(ToiDemoScreen.DriverIncome) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, ToiBrand.Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ToiBrand.Navy)
                ) {
                    Text(text = "Xem thu nhập", fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = { state.switchToDriver() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ToiBrand.Teal,
                        contentColor = Color.White
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(text = "Nhận tiền", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun ReceiptLine(
    label: String,
    value: String,
    emphasized: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = if (emphasized) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.bodySmall
            },
            color = if (emphasized) ToiBrand.Navy else ToiBrand.Muted,
            fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = if (emphasized) {
                MaterialTheme.typography.titleMedium
            } else {
                MaterialTheme.typography.titleSmall
            },
            color = ToiBrand.Navy,
            fontWeight = if (emphasized) FontWeight.ExtraBold else FontWeight.Bold
        )
    }
}

@Composable
private fun ReceiptStopRow(
    icon: ImageVector,
    label: String,
    value: String
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = ToiBrand.Teal,
            modifier = Modifier.size(17.dp)
        )
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy
            )
        }
    }
}
