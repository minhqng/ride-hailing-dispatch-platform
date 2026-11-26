package dev.ridehailing.mobile.presentation.toi.rider

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Place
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.components.RouteStops
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiRouteState
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.ToiTripStage
import kotlinx.coroutines.delay

@Composable
fun ToiMatchingScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var foundDriver by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (state.isBackend) {
            state.ensureBackendPolling()
        } else {
            delay(2200)
            foundDriver = true
            delay(900)
            state.assignDriver()
        }
    }

    LaunchedEffect(state.isBackend, state.tripStage) {
        if (!state.isBackend) return@LaunchedEffect
        if (state.tripStage != ToiTripStage.Searching && state.tripStage != ToiTripStage.Idle) {
            foundDriver = true
            delay(900)
            state.navigate(ToiDemoScreen.ActiveTrip)
        }
    }

    LaunchedEffect(state.pickupLabel, state.dropoffLabel) {
        if (state.routeState == ToiRouteState.Idle || state.routeState == ToiRouteState.Fallback) {
            state.refreshRoute()
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "matchingPulse")
    val pulse by pulseTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "matchingDotPulse"
    )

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
                contentDescription = "Bản đồ đang tìm tài xế TỚI",
                route = state.route,
                nearbyDrivers = ToiDemoData.nearbyCars,
                initialCenter = dev.ridehailing.mobile.domain.map.GeoPoint(
                    latitude = 21.0300,
                    longitude = 105.8326
                ),
                initialZoom = 12.2,
                modifier = Modifier.fillMaxSize()
            )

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
                    text = if (foundDriver) "Đã tìm thấy" else "Đang tìm tài xế",
                    icon = Icons.Rounded.LocalTaxi,
                    tint = if (foundDriver) ToiBrand.Online else ToiBrand.Teal
                )
            }
        }

        ToiSheet {
            Column(modifier = Modifier.padding(top = 16.dp, bottom = 10.dp)) {
                AnimatedContent(
                    targetState = foundDriver,
                    transitionSpec = {
                        fadeIn(tween(240)) togetherWith fadeOut(tween(140))
                    },
                    label = "matchingHeader",
                ) { found ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .background(
                                    if (found) ToiBrand.Online.copy(alpha = 0.14f) else ToiBrand.Mint,
                                    CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (found) Icons.Rounded.Check else Icons.Rounded.LocalTaxi,
                                contentDescription = null,
                                tint = if (found) ToiBrand.Online else ToiBrand.Teal,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (found) "Đã tìm thấy tài xế" else "Đang tìm tài xế",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = ToiBrand.Navy,
                                    fontWeight = FontWeight.Bold
                                )
                                if (!found) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    PulsingDots(pulse = pulse)
                                }
                            }
                            Text(
                                text = if (found) {
                                    if (state.isBackend) {
                                        "Tài xế đã nhận chuyến · đang kết nối"
                                    } else {
                                        "Nguyễn Minh · 29A-123.45 đang đến"
                                    }
                                } else {
                                    if (state.isBackend) {
                                        state.backendStatus ?: "Đang kết nối backend…"
                                    } else {
                                        "Kết nối bạn với tài xế gần nhất trong vài giây"
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (found) ToiBrand.Online else ToiBrand.Muted
                            )
                        }
                    }
                }

                if (state.isBackend && state.backendError != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Backend: ${state.backendError}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { state.retryBackend() }) {
                            Text(
                                text = "Thử lại",
                                color = ToiBrand.Teal,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                RouteStops(
                    pickupLabel = "Điểm đón",
                    pickupValue = state.pickupLabel,
                    dropoffLabel = "Điểm đến",
                    dropoffValue = state.dropoffLabel
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    ToiInfoChip(
                        icon = Icons.Rounded.Place,
                        text = "${state.distanceKm} km"
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    ToiInfoChip(
                        icon = Icons.Rounded.Payments,
                        text = state.paymentMethod
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = state.fareLabel,
                        style = MaterialTheme.typography.titleMedium,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.ExtraBold
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                OutlinedButton(
                    onClick = { state.cancelTrip() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text(
                        text = "Huỷ chuyến",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun PulsingDots(pulse: Float) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val alpha = when (index) {
                0 -> pulse
                1 -> (pulse * 0.75f).coerceAtLeast(0.22f)
                else -> (pulse * 0.5f).coerceAtLeast(0.18f)
            }
            Box(
                modifier = Modifier
                    .padding(start = 3.dp)
                    .size(7.dp)
                    .background(
                        color = ToiBrand.Teal.copy(alpha = alpha),
                        shape = CircleShape
                    )
            )
        }
    }
}
