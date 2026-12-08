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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiDynamicIsland
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiMapControls
import dev.ridehailing.mobile.presentation.toi.ToiPlaceRow
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.ToiTripStage

@Composable
fun ToiDriverInTripScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    val route = state.route.ifEmpty { ToiDemoData.route }
    val routeMidpoint = route.getOrNull(route.size / 2) ?: ToiDemoData.driver

    LaunchedEffect(Unit) {
        if (state.isBackend) state.ensureBackendPolling()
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
                dropoff = ToiDemoData.dropoff,
                onMapTap = {},
                contentDescription = "Bản đồ tài xế đang chở khách đến điểm trả",
                route = route,
                driver = routeMidpoint,
                initialCenter = routeMidpoint,
                initialZoom = 13.2,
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
                    stage = ToiTripStage.InTrip,
                    eta = "12 phút",
                    pickup = state.driverPickupLabel,
                    dropoff = state.driverDropoffLabel,
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }

            ToiMapControls(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp),
                onRecenter = {
                    state.showNotice("Đã căn giữa lộ trình đến điểm trả (demo).")
                }
            )
        }

        ToiSheet {
            Column(modifier = Modifier.padding(top = 12.dp, bottom = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ToiStatusPill(
                        text = "Đang chở khách",
                        icon = Icons.Rounded.DirectionsCar,
                        tint = ToiBrand.Teal
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    ToiInfoChip(
                        icon = Icons.Rounded.Schedule,
                        text = "Còn ${inTripDistanceLabel(state.distanceKm)} km"
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                InTripSectionLabel(text = "Điểm đến")
                Text(
                    text = state.driverDropoffLabel,
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.isBackend) {
                    Text(
                        text = state.backendStatus ?: "Đang đồng bộ chuyến…",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                InTripSectionLabel(text = "Lộ trình")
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
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, ToiBrand.Line)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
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
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = state.fareLabel,
                                style = MaterialTheme.typography.titleLarge,
                                color = ToiBrand.Navy,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Thanh toán · ${state.driverPaymentLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        InTripContactAction(
                            icon = Icons.Rounded.Phone,
                            label = "Gọi khách",
                            onClick = { state.showNotice("Đang gọi khách (demo).") }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        InTripContactAction(
                            icon = Icons.Rounded.ChatBubble,
                            label = "Nhắn khách",
                            onClick = { state.showNotice("Đã mở trò chuyện với khách (demo).") }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                val backendReady = !state.isBackend || state.backendTrip?.state == "IN_PROGRESS"
                Button(
                    onClick = { state.completeDriverTrip() },
                    enabled = backendReady && !state.backendBusy,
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
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (state.isBackend && state.backendBusy) {
                            "Đang hoàn thành…"
                        } else {
                            "Hoàn thành chuyến"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = if (state.isBackend && !backendReady) {
                        "Chờ backend chuyển chuyến sang IN_PROGRESS."
                    } else {
                        "Hoàn thành sau khi khách xuống xe tại điểm trả."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

private fun inTripDistanceLabel(distanceKm: Double): String =
    distanceKm.toString().replace('.', ',')

@Composable
private fun InTripSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = ToiBrand.Muted,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(bottom = 4.dp)
    )
}

@Composable
private fun InTripContactAction(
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
