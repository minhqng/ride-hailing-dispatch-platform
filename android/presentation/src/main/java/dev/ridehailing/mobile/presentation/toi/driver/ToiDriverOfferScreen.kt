package dev.ridehailing.mobile.presentation.toi.driver

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiMapControls
import dev.ridehailing.mobile.presentation.toi.ToiPlaceRow
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import kotlinx.coroutines.delay

private val OfferRoute = listOf(
    ToiDemoData.driver,
    GeoPoint(latitude = 21.0255, longitude = 105.8502),
    GeoPoint(latitude = 21.0270, longitude = 105.8515),
    ToiDemoData.pickup
)

@Composable
fun ToiDriverOfferScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var secondsLeft by rememberSaveable { mutableStateOf(15) }

    LaunchedEffect(Unit) {
        if (state.isBackend) {
            state.refreshBackendOffer()
            state.ensureBackendPolling()
        } else {
            while (secondsLeft > 0) {
                delay(1_000L)
                secondsLeft = (secondsLeft - 1).coerceAtLeast(0)
            }
        }
    }

    LaunchedEffect(state.isBackend, state.backendOffer?.expiresAt) {
        if (!state.isBackend) return@LaunchedEffect
        while (true) {
            secondsLeft = state.backendOfferSecondsRemaining()
            if (secondsLeft <= 0) break
            delay(1_000L)
        }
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
                pickup = ToiDemoData.pickup,
                dropoff = null,
                onMapTap = {},
                contentDescription = "Bản đồ chuyến mới đang mời tài xế",
                route = OfferRoute,
                driver = ToiDemoData.driver,
                initialCenter = ToiDemoData.pickup,
                initialZoom = 14.4,
                modifier = Modifier.fillMaxSize()
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.94f),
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
                ToiStatusPill(
                    text = "Chuyến mới",
                    icon = Icons.Rounded.DirectionsCar,
                    tint = ToiBrand.Teal
                )
            }

            ToiMapControls(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp),
                onRecenter = {
                    state.showNotice("Đã căn giữa lộ trình đến điểm đón (demo).")
                }
            )
        }

        ToiSheet {
            Column(modifier = Modifier.padding(top = 12.dp, bottom = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Chuyến mới",
                            style = MaterialTheme.typography.titleLarge,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (state.isBackend) {
                                "${state.driverServiceTitle} · Chuyến thật từ backend"
                            } else {
                                "${state.selectedService.title} · ${offerDistanceLabel(state.distanceKm)} km"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted
                        )
                        if (state.isBackend) {
                            Text(
                                text = state.backendStatus ?: "Đang tải chuyến mới…",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.backendError != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    ToiBrand.Muted
                                }
                            )
                        }
                    }
                    ToiStatusPill(
                        text = if (state.isBackend) {
                            when {
                                state.backendOffer == null -> "Đang tải"
                                secondsLeft > 0 -> "Còn ${secondsLeft}s"
                                else -> "Hết hạn"
                            }
                        } else if (secondsLeft > 0) {
                            "Còn ${secondsLeft}s"
                        } else {
                            "Hết thời gian"
                        },
                        icon = Icons.Rounded.Schedule,
                        tint = if (secondsLeft > 0) ToiBrand.Amber else ToiBrand.Muted
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Thu nhập ước tính",
                            style = MaterialTheme.typography.labelMedium,
                            color = ToiBrand.Muted
                        )
                        Text(
                            text = state.fareLabel,
                            style = MaterialTheme.typography.headlineMedium,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    ToiInfoChip(
                        icon = Icons.Rounded.DirectionsCar,
                        text = "Cách 2,4 km"
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    ToiInfoChip(
                        icon = Icons.Rounded.Schedule,
                        text = ToiDemoData.ETA
                    )
                }

                if (secondsLeft > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(ToiBrand.Line)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(secondsLeft / 15f)
                                .fillMaxHeight()
                                .background(ToiBrand.AmberBright, CircleShape)
                        )
                    }
                } else if (!state.isBackend) {
                    Text(
                        text = "Hết thời gian — bạn vẫn có thể nhận chuyến này trong bản demo.",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }

                if (state.isBackend && state.backendError != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Backend: ${state.backendError}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { state.refreshBackendOffer() }) {
                            Text(
                                text = "Thử lại",
                                color = ToiBrand.Teal,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = ToiBrand.Sand
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)) {
                        ToiPlaceRow(
                            icon = Icons.Rounded.MyLocation,
                            title = "Điểm đón",
                            subtitle = state.driverPickupLabel,
                            onClick = {
                                state.showNotice("Điểm đón: ${state.driverPickupLabel}")
                            }
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(ToiBrand.Line)
                        )
                        ToiPlaceRow(
                            icon = Icons.Rounded.Place,
                            title = "Điểm trả",
                            subtitle = state.driverDropoffLabel,
                            onClick = {
                                state.showNotice("Điểm trả: ${state.driverDropoffLabel}")
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(ToiBrand.Navy, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "K",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 10.dp)
                    ) {
                        Text(
                            text = "Khách TỚI",
                            style = MaterialTheme.typography.titleSmall,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Thanh toán · ${state.driverPaymentLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted
                        )
                    }
                    OfferContactAction(
                        icon = Icons.Rounded.Phone,
                        label = "Gọi khách",
                        onClick = { state.showNotice("Đang gọi khách (demo).") }
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    OfferContactAction(
                        icon = Icons.Rounded.ChatBubble,
                        label = "Nhắn khách",
                        onClick = { state.showNotice("Đã mở trò chuyện với khách (demo).") }
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { state.declineOffer() },
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, ToiBrand.Line),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ToiBrand.Navy)
                    ) {
                        Text(text = "Bỏ qua", fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = { state.acceptOffer() },
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        enabled = !state.backendBusy && (
                            !state.isBackend || (
                                state.backendOffer != null &&
                                    state.backendOffer?.state != "EXPIRED" &&
                                    secondsLeft > 0
                                )
                            ),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ToiBrand.Teal,
                            contentColor = Color.White
                        )
                    ) {
                        Text(
                            text = if (state.isBackend && state.backendBusy) "Đang nhận…" else "Nhận chuyến",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

private fun offerDistanceLabel(distanceKm: Double): String =
    distanceKm.toString().replace('.', ',')

@Composable
private fun OfferContactAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .size(42.dp)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = ToiBrand.Mint,
        border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.25f))
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}
