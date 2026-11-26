package dev.ridehailing.mobile.presentation.toi

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.location.AndroidToiLocationProvider
import dev.ridehailing.mobile.presentation.toi.location.hasToiLocationPermission

@Composable
fun ToiDriverHomeScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    val tripCopy = driverHomeTripCopy(state)
    val screenHeight = LocalConfiguration.current.screenHeightDp
    val compact = screenHeight < 640
    val sheetModifier = if (compact) {
        Modifier.heightIn(max = (screenHeight * 0.52f).dp)
    } else {
        Modifier
    }
    val context = LocalContext.current
    val locationProvider = remember(context) { AndroidToiLocationProvider(context) }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (hasToiLocationPermission(context)) {
            state.startDriverLocationReporting(locationProvider)
        } else {
            state.onDriverLocationDenied()
        }
    }

    LaunchedEffect(Unit) {
        if (state.isBackend) {
            state.refreshDriverState()
            state.refreshDriverRatingSummary()
            state.refreshDriverEarnings(1)
            state.ensureBackendPolling()
        }
        if (hasToiLocationPermission(context)) {
            state.startDriverLocationReporting(locationProvider)
        } else if (!state.driverLocationPermissionRequested && !state.pickupPermissionRequested) {
            state.markDriverLocationPermissionRequested()
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }

    LaunchedEffect(state.driverOnline) {
        if (!state.driverOnline) {
            state.stopDriverLocationReporting()
        } else if (hasToiLocationPermission(context)) {
            state.startDriverLocationReporting(locationProvider)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val driverPoint = state.driverMapPoint ?: ToiDemoData.driver
            RideMap(
                pickup = driverPoint,
                dropoff = null,
                onMapTap = {},
                contentDescription = "Bản đồ TỚI dành cho tài xế",
                nearbyDrivers = ToiDemoData.nearbyCars,
                initialCenter = driverPoint,
                initialZoom = 14.2,
                modifier = Modifier.fillMaxSize()
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.95f),
                                Color.White.copy(alpha = 0.55f),
                                Color.Transparent
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ToiWordmark(markSize = 30.dp)
                    Spacer(modifier = Modifier.weight(1f))
                    Surface(
                        modifier = Modifier
                            .size(40.dp)
                            .clickable { state.navigate(ToiDemoScreen.DriverAccount) },
                        shape = CircleShape,
                        color = ToiBrand.Navy
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "M",
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color.White,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RadioButtonChecked,
                            contentDescription = null,
                            tint = if (state.driverOnline) ToiBrand.Online else ToiBrand.Muted,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (state.driverOnline) "Đang trực tuyến" else "Ngoại tuyến",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (state.driverOnline) ToiBrand.Online else ToiBrand.Muted,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Switch(
                            checked = state.driverOnline,
                            onCheckedChange = { state.toggleDriverOnline() },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = ToiBrand.Online,
                                uncheckedThumbColor = Color.White,
                                uncheckedTrackColor = ToiBrand.Line
                            )
                        )
                    }
                }
                if (state.driverLocationIsDemo) {
                    Spacer(modifier = Modifier.height(6.dp))
                    ToiInfoChip(
                        icon = Icons.Rounded.Place,
                        text = "Vị trí tài xế: demo"
                    )
                }
            }

            ToiMapControls(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp),
                onRecenter = {
                    state.showNotice("Đã căn giữa vị trí hiện tại của bạn (demo).")
                }
            )
        }

        ToiSheet(modifier = sheetModifier) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(top = 14.dp, bottom = 8.dp)
            ) {
                Text(
                    text = "Xin chào, Minh",
                    style = MaterialTheme.typography.headlineSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = "Hôm nay bạn muốn chạy ở đâu?",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
                if (state.isBackend) {
                    Text(
                        text = "Backend trực tiếp · ${state.backendStatus ?: "sẵn sàng"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Teal,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DriverMetric(
                        value = formatVnd(state.driverIncomeToday),
                        label = "Thu nhập hôm nay",
                        icon = Icons.Rounded.Payments,
                        modifier = Modifier.weight(1f)
                    )
                    DriverMetric(
                        value = state.driverTripsToday.toString(),
                        label = "Chuyến đã chạy",
                        icon = Icons.Rounded.LocalTaxi,
                        modifier = Modifier.weight(1f)
                    )
                    DriverMetric(
                        value = String.format(java.util.Locale.US, "%.1f", state.driverRating),
                        label = "Đánh giá",
                        icon = Icons.Rounded.Star,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { state.openCurrentDriverTrip() },
                    shape = RoundedCornerShape(20.dp),
                    color = ToiBrand.Navy,
                    contentColor = Color.White
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tripCopy.eyebrow,
                                style = MaterialTheme.typography.labelSmall,
                                color = ToiBrand.TealBright,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = tripCopy.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                            Text(
                                text = tripCopy.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.padding(top = 1.dp)
                            )
                        }
                        Surface(
                            modifier = Modifier.size(44.dp),
                            shape = CircleShape,
                            color = ToiBrand.TealBright
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowForward,
                                    contentDescription = "Mở chuyến hiện tại",
                                    tint = ToiBrand.Navy,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }
        ToiBottomNav(
            selected = 0,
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

private data class DriverHomeTripCopy(
    val eyebrow: String,
    val title: String,
    val subtitle: String
)

private fun driverHomeTripCopy(state: ToiDemoState): DriverHomeTripCopy {
    val distance = state.distanceKm.toString().replace('.', ',')
    if (state.isBackend) {
        return when (state.tripStage) {
            ToiTripStage.Idle -> DriverHomeTripCopy(
                eyebrow = "BACKEND",
                title = "Tìm chuyến gần bạn",
                subtitle = state.backendStatus ?: "Bạn đang ở ${state.driverPickupLabel}"
            )
            ToiTripStage.Searching -> DriverHomeTripCopy(
                eyebrow = "ĐANG KẾT NỐI",
                title = "Đang kết nối khách hàng",
                subtitle = state.backendStatus ?: "Vui lòng chờ trong giây lát"
            )
            ToiTripStage.DriverAssigned -> DriverHomeTripCopy(
                eyebrow = "ĐÓN KHÁCH",
                title = "Đón khách tại ${state.driverPickupLabel}",
                subtitle = "Chuyến backend đã nhận"
            )
            ToiTripStage.ArrivedPickup -> DriverHomeTripCopy(
                eyebrow = "ĐÃ ĐẾN ĐIỂM ĐÓN",
                title = "Đã đến ${state.driverPickupLabel}",
                subtitle = "Xác thực PIN để bắt đầu"
            )
            ToiTripStage.InTrip -> DriverHomeTripCopy(
                eyebrow = "ĐANG CHỞ KHÁCH",
                title = "Đến ${state.driverDropoffLabel}",
                subtitle = "Chuyến backend · ${state.paymentMethod}"
            )
            ToiTripStage.Completed -> DriverHomeTripCopy(
                eyebrow = "CHUYẾN VỪA HOÀN TẤT",
                title = "Sẵn sàng cho chuyến mới",
                subtitle = "Nhận chuyến tiếp theo để tiếp tục thu nhập"
            )
        }
    }
    return when (state.tripStage) {
        ToiTripStage.Idle -> DriverHomeTripCopy(
            eyebrow = "CHUYẾN MỚI",
            title = "Tìm chuyến gần bạn",
            subtitle = "Bạn đang ở ${state.pickupLabel}"
        )
        ToiTripStage.Searching -> DriverHomeTripCopy(
            eyebrow = "ĐANG TÌM CHUYẾN",
            title = "Đang kết nối khách hàng",
            subtitle = "Vui lòng chờ trong giây lát"
        )
        ToiTripStage.DriverAssigned -> DriverHomeTripCopy(
            eyebrow = "ĐÓN KHÁCH",
            title = "Đón khách tại ${state.pickupLabel}",
            subtitle = "${state.selectedService.title} · ${state.fareLabel}"
        )
        ToiTripStage.ArrivedPickup -> DriverHomeTripCopy(
            eyebrow = "ĐÃ ĐẾN ĐIỂM ĐÓN",
            title = "Đã đến ${state.pickupLabel}",
            subtitle = "Bấm để bắt đầu chuyến"
        )
        ToiTripStage.InTrip -> DriverHomeTripCopy(
            eyebrow = "ĐANG CHỞ KHÁCH",
            title = "Đến ${state.dropoffLabel}",
            subtitle = "Còn $distance km · ${state.paymentMethod}"
        )
        ToiTripStage.Completed -> DriverHomeTripCopy(
            eyebrow = "CHUYẾN VỪA HOÀN TẤT",
            title = "Sẵn sàng cho chuyến mới",
            subtitle = "Nhận chuyến tiếp theo để tiếp tục thu nhập"
        )
    }
}

@Composable
private fun DriverMetric(
    value: String,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(17.dp)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted
            )
        }
    }
}
