package dev.ridehailing.mobile.presentation.toi.rider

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import dev.ridehailing.mobile.presentation.toi.formatVnd

@Composable
fun ToiTripCompleteScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var rating by rememberSaveable { mutableStateOf(5) }
    var tipIndex by rememberSaveable { mutableStateOf(-1) }
    val tipOptions = remember { listOf(5_000L, 10_000L, 20_000L) }
    val selectedTip = if (tipIndex in tipOptions.indices) tipOptions[tipIndex] else 0L

    LaunchedEffect(state.isBackend, state.backendTripId, state.backendTrip?.state) {
        if (state.isBackend) state.refreshReceipt()
    }

    val receiptLoaded = state.canShowReceipt
    val displayFare = state.receiptTotalLabel ?: state.fareLabel
    val displayTotal = if (receiptLoaded) {
        // The receipt total already includes any persisted tip.
        val extraTip = if (state.isCurrentTripRated) 0L else selectedTip
        (state.receiptTotalAmount ?: state.fareAmount) + extraTip
    } else {
        state.fareAmount + selectedTip
    }
    val ratingLabel = when {
        rating >= 5 -> "Tuyệt vời! Cảm ơn bạn."
        rating == 4 -> "Rất tốt"
        rating == 3 -> "Ổn"
        rating == 2 -> "Cần cải thiện"
        else -> "Rất tiếc vì trải nghiệm này"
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
                    .clickable { state.switchToRider() },
                shape = CircleShape,
                color = Color.White,
                shadowElevation = 5.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowBack,
                        contentDescription = "Về trang chủ",
                        tint = ToiBrand.Navy,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.size(10.dp))
            Text(
                text = "Chuyến đi hoàn tất",
                style = MaterialTheme.typography.titleMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.weight(1f))
            ToiWordmark(markSize = 26.dp)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(34.dp)
                )
            }
            Text(
                text = "Cảm ơn bạn đã đi cùng TỚI",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp)
            )
            Text(
                text = "Chuyến đi đã hoàn tất",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
            Text(
                text = displayFare,
                style = MaterialTheme.typography.displaySmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ToiWordmark(markSize = 26.dp)
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = "Biên lai",
                            style = MaterialTheme.typography.labelMedium,
                            color = ToiBrand.Muted
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = ToiBrand.Line
                    )
                    ReceiptLine(
                        label = "Dịch vụ",
                        value = state.receiptServiceTitle ?: state.selectedService.title
                    )
                    ReceiptLine(
                        label = "Thanh toán",
                        value = state.receiptPaymentLabel ?: state.paymentMethod
                    )
                    ReceiptLine(
                        label = "Tài xế",
                        value = if (state.isBackend) "Tài xế TỚI" else ToiDemoData.DRIVER_NAME
                    )
                    ReceiptLine(
                        label = "Khoảng cách",
                        value = String.format(
                            java.util.Locale.US,
                            "%.1f km",
                            state.receiptDistanceKm ?: state.distanceKm
                        )
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    RouteStops(
                        pickupLabel = "Điểm đón",
                        pickupValue = state.pickupLabel,
                        dropoffLabel = "Điểm đến",
                        dropoffValue = state.dropoffLabel
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = ToiBrand.Line
                    )

                    if (state.promoApplied) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Ưu đãi 20%",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Teal
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = "Đã áp dụng",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Teal,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    if (selectedTip > 0L) {
                        ReceiptLine(
                            label = "Tip cho tài xế",
                            value = "+${formatVnd(selectedTip)}"
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Tổng cộng",
                            style = MaterialTheme.typography.titleSmall,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = formatVnd(displayTotal),
                            style = MaterialTheme.typography.titleLarge,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (state.canRateTrip) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, ToiBrand.Line)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Đánh giá tài xế",
                            style = MaterialTheme.typography.titleMedium,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        if (state.isCurrentTripRated) {
                            Text(
                                text = "Bạn đã đánh giá chuyến này.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Teal,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        } else {
                            Text(
                                text = "Bạn thấy chuyến đi thế nào?",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Muted,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                            Row(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                repeat(5) { index ->
                                    IconButton(
                                        onClick = { rating = index + 1 },
                                        modifier = Modifier.size(42.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Star,
                                            contentDescription = "Đánh giá ${index + 1} sao",
                                            tint = if (index < rating) ToiBrand.Amber else ToiBrand.Line,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = ratingLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (rating >= 4) ToiBrand.Teal else ToiBrand.Muted,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Tip cho tài xế",
                            style = MaterialTheme.typography.titleSmall,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (selectedTip > 0L) {
                            Text(
                                text = "+${formatVnd(selectedTip)}",
                                style = MaterialTheme.typography.labelLarge,
                                color = ToiBrand.Teal,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Text(
                        text = "Tuỳ chọn, gửi trực tiếp cho tài xế",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    Row(
                        modifier = Modifier.padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        tipOptions.forEachIndexed { index, amount ->
                            val selected = tipIndex == index
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        tipIndex = if (selected) -1 else index
                                    },
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) ToiBrand.Mint else Color.White,
                                border = BorderStroke(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) ToiBrand.Teal else ToiBrand.Line
                                )
                            ) {
                                Text(
                                    text = formatVnd(amount),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) ToiBrand.Teal else ToiBrand.Navy,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 9.dp)
                                )
                            }
                        }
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
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Button(
                    onClick = {
                        state.submitTripFeedback(rating = rating, tip = selectedTip)
                        state.switchToRider()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ToiBrand.Teal,
                        contentColor = Color.White
                    )
                ) {
                    Text(
                        text = "Hoàn tất",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = { state.navigate(ToiDemoScreen.TripHistory) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, ToiBrand.Teal),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = ToiBrand.Teal
                    )
                ) {
                    Text(
                        text = "Xem lại chuyến",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun ReceiptLine(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.padding(vertical = 2.dp),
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
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Medium
        )
    }
}
