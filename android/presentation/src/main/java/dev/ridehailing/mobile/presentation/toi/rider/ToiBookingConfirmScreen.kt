package dev.ridehailing.mobile.presentation.toi.rider

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.components.RouteStops
import dev.ridehailing.mobile.presentation.map.RideMap
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoCatalog
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiQuoteState
import dev.ridehailing.mobile.presentation.toi.ToiRouteState
import dev.ridehailing.mobile.presentation.toi.ToiServiceCard
import dev.ridehailing.mobile.presentation.toi.ToiSheet
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.formatVnd
import kotlin.math.roundToInt
import androidx.compose.runtime.saveable.rememberSaveable

@Composable
fun ToiBookingConfirmScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var showPaymentDialog by remember { mutableStateOf(false) }
    var promoExpanded by rememberSaveable { mutableStateOf(false) }
    var promoInput by rememberSaveable { mutableStateOf(state.appliedPromoCode.orEmpty()) }
    val serviceIcons = listOf(
        Icons.Rounded.TwoWheeler,
        Icons.Rounded.LocalTaxi,
        Icons.Rounded.DirectionsCar
    )
    val distanceLabel = if (state.routeState == ToiRouteState.Ready) {
        "${(state.routeDistanceKm * 10).roundToInt() / 10.0} km"
    } else {
        "${state.distanceKm} km"
    }
    // Only a server quote may price the booking; otherwise show the tier base.
    val bookingFareLabel = state.quoteFareLabel ?: formatVnd(state.selectedService.baseFare)

    LaunchedEffect(state.pickup, state.dropoff) {
        state.refreshRoute()
    }

    // Reverse-geocode the selected dropoff through the cache. On failure the
    // existing human label stays; the UI never falls back to lat/lon.
    LaunchedEffect(state.dropoff) {
        state.refreshDropoffLabel()
    }

    // Non-blocking advisory quote; a failure simply leaves the local fare.
    LaunchedEffect(state.pickup, state.dropoff, state.selectedServiceIndex) {
        state.refreshQuote()
    }

    // Give the sheet more room on short screens so the fixed CTA and the
    // payment row stay reachable while the content above remains scrollable.
    val compact = LocalConfiguration.current.screenHeightDp < 640
    val sheetCollapsed = rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
            .navigationBarsPadding()
            .imePadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(if (compact) 0.30f else 0.38f)
        ) {
            RideMap(
                pickup = state.pickup,
                dropoff = state.dropoff,
                onMapTap = {},
                contentDescription = "Bản đồ xác nhận chuyến đi TỚI",
                route = state.route,
                initialCenter = state.pickup,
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
                    text = "Xác nhận",
                    icon = Icons.Rounded.LocalTaxi,
                    tint = ToiBrand.Teal
                )
                Spacer(modifier = Modifier.weight(1f))
                if (state.routeState == ToiRouteState.Loading) {
                    ToiInfoChip(
                        icon = Icons.Rounded.Schedule,
                        text = "Đang tính đường..."
                    )
                } else {
                    ToiInfoChip(
                        icon = Icons.Rounded.Place,
                        text = distanceLabel
                    )
                }
            }
        }

        ToiSheet(
            modifier = if (sheetCollapsed.value) Modifier else Modifier.weight(if (compact) 0.70f else 0.62f),
            collapsedState = sheetCollapsed
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Chuyến đi của bạn",
                                style = MaterialTheme.typography.titleLarge,
                                color = ToiBrand.Navy,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Chọn dịch vụ và xác nhận đặt xe",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Muted
                            )
                            if (state.isBackend) {
                                Spacer(modifier = Modifier.height(6.dp))
                                ToiInfoChip(
                                    icon = Icons.Rounded.Cloud,
                                    text = if (state.isPickupDemo) {
                                        "Backend · vị trí demo"
                                    } else {
                                        "Backend · GPS hiện tại"
                                    }
                                )
                            }
                        }
                        Text(
                            text = "Sửa điểm đến",
                            style = MaterialTheme.typography.labelLarge,
                            color = ToiBrand.Teal,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    state.navigate(ToiDemoScreen.DestinationSearch)
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ToiDemoCatalog.services.forEachIndexed { index, service ->
                            ToiServiceCard(
                                icon = serviceIcons[index],
                                title = service.title,
                                price = formatVnd(service.baseFare),
                                eta = service.eta,
                                selected = state.selectedServiceIndex == index,
                                modifier = Modifier.weight(1f),
                                onClick = { state.selectService(index) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = "Lộ trình",
                        style = MaterialTheme.typography.labelMedium,
                        color = ToiBrand.Muted,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    RouteStops(
                        pickupLabel = "Điểm đón",
                        pickupValue = state.pickupLabel,
                        dropoffLabel = "Điểm đến",
                        dropoffValue = state.dropoffLabel
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    PaymentRow(
                        paymentMethod = state.paymentMethod,
                        onClick = { showPaymentDialog = true }
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    PromoCodeSection(
                        expanded = promoExpanded,
                        appliedCode = state.appliedPromoCode,
                        input = promoInput,
                        error = state.promoError,
                        checking = state.appliedPromoCode != null &&
                            state.quoteState == ToiQuoteState.Loading,
                        onToggle = { promoExpanded = !promoExpanded },
                        onInputChange = { value ->
                            promoInput = value
                            if (value.isBlank()) state.clearPromoCode()
                        },
                        onApply = { state.applyPromoCode(promoInput) },
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    val quoteFare = state.quoteFareLabel
                    val quoteDistance = state.quoteDistanceLabel
                    val quoteEta = state.quoteEtaLabel
                    if (quoteFare != null && quoteDistance != null && quoteEta != null) {
                        QuoteAdvisoryCard(
                            fareLabel = quoteFare,
                            distanceLabel = quoteDistance,
                            etaLabel = quoteEta
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    FareSummary(
                        serviceTitle = state.selectedService.title,
                        baseFare = state.selectedService.baseFare,
                        fareLabel = bookingFareLabel,
                        promoDiscountLabel = state.promoDiscountLabel,
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                }

                HorizontalDivider(
                    modifier = Modifier.padding(bottom = 8.dp),
                    color = ToiBrand.Line
                )

                Button(
                    onClick = { state.confirmBooking() },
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
                        text = "Đặt xe · $bookingFareLabel",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
            }
        }
    }

    if (showPaymentDialog) {
        PaymentMethodDialog(
            current = state.paymentMethod,
            onSelect = { method ->
                state.setPayment(method)
                showPaymentDialog = false
                state.showNotice("Đã chọn thanh toán: $method")
            },
            onDismiss = { showPaymentDialog = false }
        )
    }
}

@Composable
private fun PaymentRow(
    paymentMethod: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Payments,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp)
            ) {
                Text(
                    text = "Phương thức thanh toán",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
                Text(
                    text = paymentMethod,
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = ToiBrand.Muted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun PromoCodeSection(
    expanded: Boolean,
    appliedCode: String?,
    input: String,
    error: String?,
    checking: Boolean,
    onToggle: () -> Unit,
    onInputChange: (String) -> Unit,
    onApply: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(16.dp),
        color = if (appliedCode != null) ToiBrand.Mint.copy(alpha = 0.55f) else Color.White,
        border = BorderStroke(
            width = 1.dp,
            color = if (appliedCode != null) ToiBrand.Teal.copy(alpha = 0.45f) else ToiBrand.Line
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.LocalOffer,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(20.dp)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp)
                ) {
                    Text(
                        text = "Mã ưu đãi",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted
                    )
                    Text(
                        text = when {
                            error != null -> "Kiểm tra lại mã ưu đãi"
                            appliedCode != null -> "Đã áp dụng: $appliedCode"
                            else -> "Nhập mã để nhận ưu đãi"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                }
                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowDown
                    } else {
                        Icons.Rounded.KeyboardArrowRight
                    },
                    contentDescription = null,
                    tint = ToiBrand.Muted,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (expanded) {
                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = onInputChange,
                        placeholder = {
                            Text(
                                text = "TOI20 hoặc XEMAY15",
                                color = ToiBrand.Muted
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ToiBrand.Teal,
                            unfocusedBorderColor = ToiBrand.Line,
                            focusedContainerColor = Color.White,
                            unfocusedContainerColor = Color.White,
                            cursorColor = ToiBrand.Teal
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    TextButton(
                        onClick = onApply,
                        enabled = input.isNotBlank() && !checking
                    ) {
                        Text(
                            text = "Áp dụng",
                            color = if (input.isNotBlank() && !checking) {
                                ToiBrand.Teal
                            } else {
                                ToiBrand.Muted
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                if (checking) {
                    Text(
                        text = "Đang kiểm tra mã…",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun QuoteAdvisoryCard(
    fareLabel: String,
    distanceLabel: String,
    etaLabel: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ToiBrand.Mint.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.30f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Payments,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp)
            ) {
                Text(
                    text = "Giá tham khảo",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
                Text(
                    text = "$distanceLabel · $etaLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Navy
                )
            }
            Text(
                text = fareLabel,
                style = MaterialTheme.typography.titleMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.ExtraBold
            )
        }
    }
}

@Composable
private fun FareSummary(
    serviceTitle: String,
    baseFare: Long,
    fareLabel: String,
    promoDiscountLabel: String?
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Sand
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Cước phí $serviceTitle",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = formatVnd(baseFare),
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Navy
                )
            }
            if (promoDiscountLabel != null) {
                Text(
                    text = promoDiscountLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = ToiBrand.Line
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Tổng tạm tính",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = fareLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    }
}

@Composable
private fun PaymentMethodDialog(
    current: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Phương thức thanh toán",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                ToiDemoCatalog.paymentMethods.forEach { method ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(method) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = method == current,
                            onClick = { onSelect(method) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = ToiBrand.Teal
                            )
                        )
                        Text(
                            text = method,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ToiBrand.Navy,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Đóng",
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}
