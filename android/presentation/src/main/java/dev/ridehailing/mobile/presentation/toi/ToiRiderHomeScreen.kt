package dev.ridehailing.mobile.presentation.toi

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.map.RideMap

@Composable
fun ToiRiderHomeScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    val serviceIcons = listOf(
        Icons.Rounded.TwoWheeler,
        Icons.Rounded.LocalTaxi,
        Icons.Rounded.DirectionsCar
    )

    // One fetch per home entry; ToiDemoState hides it on auth/503 and never retries.
    LaunchedEffect(Unit) {
        state.refreshNearbyDrivers()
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
            RideMap(
                pickup = ToiDemoData.currentLocation,
                dropoff = null,
                onMapTap = {},
                contentDescription = "Bản đồ TỚI, vị trí hiện tại",
                nearbyDrivers = ToiDemoData.nearbyCars,
                initialCenter = dev.ridehailing.mobile.domain.map.GeoPoint(latitude = 21.0318, longitude = 105.8524),
                initialZoom = 14.2,
                modifier = Modifier.fillMaxSize()
            )

            // Soft white veil behind the top controls so text stays readable on the map.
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
                ToiTopBar(
                    onLocationClick = {
                        state.showNotice("Vị trí hiện tại: Hà Nội")
                    },
                    onAvatarClick = {
                        state.navigate(ToiDemoScreen.Account)
                    }
                )
                Spacer(modifier = Modifier.height(12.dp))
                ToiSearchBar(
                    onClick = {
                        state.navigate(ToiDemoScreen.DestinationSearch)
                    }
                )
            }

            state.nearbyAdvisory?.let { advisory ->
                ToiInfoChip(
                    icon = Icons.Rounded.DirectionsCar,
                    text = advisory,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, bottom = 16.dp)
                )
            }

            ToiMapControls(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp),
                onRecenter = {
                    state.showNotice("Đã về vị trí hiện tại")
                }
            )
        }

        ToiSheet {
            Column(modifier = Modifier.padding(top = 14.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Đi đâu hôm nay?",
                            style = MaterialTheme.typography.titleLarge,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Chọn dịch vụ phù hợp với bạn",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted
                        )
                    }
                    if (state.isBackend) {
                        ToiInfoChip(
                            icon = Icons.Rounded.Cloud,
                            text = "Backend"
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                state.navigate(ToiDemoScreen.Promotions)
                            }
                    ) {
                        ToiInfoChip(
                            icon = Icons.Rounded.LocalOffer,
                            text = "Ưu đãi"
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToiDemoCatalog.services.forEachIndexed { index, service ->
                        ToiServiceCard(
                            icon = serviceIcons[index],
                            title = service.title,
                            price = formatVnd(service.baseFare),
                            eta = service.eta,
                            selected = state.selectedServiceIndex == index,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                state.selectService(index)
                            }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                ToiPromoCard(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .clickable {
                            state.navigate(ToiDemoScreen.Promotions)
                        }
                )
                Text(
                    text = "",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        ToiBottomNav(
            selected = 0,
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
}
