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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.backend.isValidToiPickupPin
import dev.ridehailing.mobile.presentation.toi.ToiDynamicIsland
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiMapControls
import dev.ridehailing.mobile.presentation.toi.ToiPlaceRow
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.ToiTripProgress
import dev.ridehailing.mobile.presentation.toi.ToiTripStage

private val PickupRoute = listOf(
    ToiDemoData.driver,
    GeoPoint(latitude = 21.0255, longitude = 105.8502),
    GeoPoint(latitude = 21.0270, longitude = 105.8515),
    ToiDemoData.pickup
)

@Composable
fun ToiDriverPickupScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    val arrived = state.tripStage == ToiTripStage.ArrivedPickup
    var pinInput by remember { mutableStateOf("") }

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
                dropoff = null,
                onMapTap = {},
                contentDescription = "Bản đồ tài xế đang đến điểm đón",
                route = PickupRoute,
                driver = if (arrived) ToiDemoData.pickup else ToiDemoData.driver,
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
                    stage = if (arrived) ToiTripStage.ArrivedPickup else ToiTripStage.DriverAssigned,
                    eta = ToiDemoData.ETA,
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
                    state.showNotice("Đã căn giữa lộ trình đến điểm đón (demo).")
                }
            )
        }

        ToiSheet {
            Column(modifier = Modifier.padding(top = 12.dp, bottom = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (arrived) "Đã đến điểm đón" else "Đang đến điểm đón",
                            style = MaterialTheme.typography.titleLarge,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (state.isBackend) {
                                state.backendStatus ?: "Đang đồng bộ chuyến…"
                            } else if (arrived) {
                                "Khách đang ra — sẵn sàng bắt đầu chuyến"
                            } else {
                                "Cách khách 2,4 km · ${state.selectedService.title}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted
                        )
                    }
                    ToiInfoChip(
                        icon = Icons.Rounded.LocalTaxi,
                        text = state.fareLabel
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                ToiTripProgress(currentStep = if (arrived) 1 else 0)
                if (state.isBackend) {
                    Spacer(modifier = Modifier.height(10.dp))
                    BackendPickupPinCard(
                        pin = pinInput,
                        onPinChange = { value ->
                            if (value.length <= 6 && value.all { it.isDigit() }) {
                                pinInput = value
                            }
                        },
                        verified = state.pinVerified,
                        verifying = state.pinVerifying,
                        error = state.backendError,
                        onVerify = { state.verifyPin(pinInput) }
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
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
                    PickupContactAction(
                        icon = Icons.Rounded.Phone,
                        label = "Gọi khách",
                        onClick = { state.showNotice("Đang gọi khách (demo).") }
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    PickupContactAction(
                        icon = Icons.Rounded.ChatBubble,
                        label = "Nhắn khách",
                        onClick = { state.showNotice("Đã mở trò chuyện với khách (demo).") }
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                if (state.isBackend) {
                    val ready = state.backendTrip?.state == "READY_TO_START"
                    val startEnabled = state.pinVerified && ready && !state.backendBusy
                    Button(
                        onClick = { state.startDriverTrip() },
                        enabled = startEnabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ToiBrand.Teal,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocalTaxi,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (state.backendBusy) "Đang bắt đầu…" else "Bắt đầu chuyến",
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = when {
                            state.pinVerifying -> "Đang xác thực PIN với backend…"
                            !state.pinVerified -> "Xác thực PIN do khách cung cấp để mở khoá."
                            !ready -> "Chờ backend chuyển chuyến sang READY_TO_START."
                            else -> "PIN đã xác thực — sẵn sàng bắt đầu chuyến."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                } else {
                    Button(
                        onClick = {
                            if (arrived) {
                                state.startDriverTrip()
                            } else {
                                state.arrivePickup()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ToiBrand.Teal,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(
                            imageVector = if (arrived) Icons.Rounded.LocalTaxi else Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (arrived) "Bắt đầu chuyến" else "Đã đến điểm đón",
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = if (arrived) {
                            "Xác nhận khách đã lên xe trước khi bắt đầu chuyến."
                        } else {
                            "Khi tới điểm hẹn, bấm “Đã đến điểm đón” để báo khách."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun BackendPickupPinCard(
    pin: String,
    onPinChange: (String) -> Unit,
    verified: Boolean,
    verifying: Boolean,
    error: String?,
    onVerify: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Xác thực PIN điểm đón",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 6.dp)
                )
                Spacer(modifier = Modifier.weight(1f))
                if (verified) {
                    Text(
                        text = "Đã xác thực",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Online,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                text = "Hỏi khách mã 6 chữ số trên màn hình của họ.",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 2.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = onPinChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("PIN 6 chữ số") },
                singleLine = true,
                enabled = !verified && !verifying,
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onVerify,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                enabled = isValidToiPickupPin(pin) && !verified && !verifying,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.5f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ToiBrand.Teal)
            ) {
                Text(
                    text = when {
                        verifying -> "Đang xác thực…"
                        verified -> "PIN đã xác thực"
                        else -> "Xác thực PIN"
                    },
                    fontWeight = FontWeight.Bold
                )
            }
            if (error != null && !verified) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun PickupContactAction(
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
