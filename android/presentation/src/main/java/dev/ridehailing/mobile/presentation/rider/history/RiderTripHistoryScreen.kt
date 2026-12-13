package dev.ridehailing.mobile.presentation.rider.history

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.driver.offer.shortTripReference
import dev.ridehailing.mobile.presentation.geocode.NominatimReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiInfoChip
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Read-only Rider trip history with the original TỚI visual language.
 *
 * The screen renders only canonical server facts: the list, fares, states and
 * honest payment copy come from the repository. The receipt sheet loads the
 * real receipt on demand and the rating dialog writes the single allowed
 * COMPLETED-trip rating. No Trip, receipt, discount or payment outcome is
 * invented locally.
 */
internal val RiderTripHistoryRefreshInterval: Duration = 30.seconds

@Composable
fun RiderTripHistoryScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderTripHistoryViewModel.Factory? = null,
    viewModel: RiderTripHistoryViewModel = if (viewModelFactory != null) {
        viewModel(factory = viewModelFactory)
    } else {
        viewModel()
    },
    onOpenTrip: ((String) -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val reverseGeocoder = remember { NominatimReverseGeocoder() }

    // Composition owns the real adapter; no label work happens on the main
    // thread and tests render ScreenContent without opening a socket.
    LaunchedEffect(viewModel, reverseGeocoder) {
        viewModel.attachReverseGeocoder(reverseGeocoder)
    }

    // History has no push channel. Refresh on entry/resume and every 30s while
    // this destination is visible; the ViewModel merges the first page so the
    // selected filter, loaded pages and an open receipt/rating dialog survive.
    AutoRefreshEffect(
        interval = RiderTripHistoryRefreshInterval,
        key = viewModel
    ) {
        viewModel.onAction(RiderTripHistoryUiAction.AutoRefresh)
    }

    RiderTripHistoryScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onOpenTrip = onOpenTrip,
        modifier = modifier
    )
}

@Composable
fun RiderTripHistoryScreenContent(
    uiState: RiderTripHistoryUiState,
    onAction: (RiderTripHistoryUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onOpenTrip: ((String) -> Unit)? = null
) {
    MaterialTheme(colorScheme = ToiHistoryColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
            ) {
                when (uiState) {
                    is RiderTripHistoryUiState.Loading -> HistoryLoadingPanel()
                    is RiderTripHistoryUiState.Error -> HistoryStatePanel(
                        icon = Icons.Rounded.ErrorOutline,
                        title = "Không thể tải lịch sử chuyến đi",
                        message = uiState.message,
                        actionText = "Thử lại",
                        onAction = { onAction(RiderTripHistoryUiAction.Refresh) }
                    )
                    is RiderTripHistoryUiState.Empty -> HistoryStatePanel(
                        icon = Icons.Rounded.ReceiptLong,
                        title = "Chưa có chuyến đi",
                        message = uiState.message
                            ?: "Chuyến đi đã được TỚI xác nhận sẽ xuất hiện tại đây.",
                        actionText = null,
                        onAction = {}
                    )
                    is RiderTripHistoryUiState.Content -> TripHistoryContent(
                        uiState = uiState,
                        onAction = onAction,
                        onOpenTrip = onOpenTrip
                    )
                }

                (uiState as? RiderTripHistoryUiState.Content)?.receipt?.let { receipt ->
                    RiderReceiptSheet(
                        state = receipt,
                        placeLabels = (uiState as? RiderTripHistoryUiState.Content)
                            ?.placeLabels
                            ?.get(receiptTripId(receipt)),
                        onDismiss = { onAction(RiderTripHistoryUiAction.DismissReceipt) },
                        onRetry = { tripId ->
                            if (tripId != null) {
                                onAction(RiderTripHistoryUiAction.LoadReceipt(tripId))
                            }
                        },
                        onRate = { tripId, stars, tipMinor ->
                            onAction(
                                RiderTripHistoryUiAction.SubmitRating(
                                    tripId = tripId,
                                    stars = stars,
                                    tipMinor = tipMinor
                                )
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TripHistoryContent(
    uiState: RiderTripHistoryUiState.Content,
    onAction: (RiderTripHistoryUiAction) -> Unit,
    onOpenTrip: ((String) -> Unit)?
) {
    // Presentation-only filter. It never changes the server-derived trip list.
    var filter by rememberSaveable { mutableStateOf(0) }

    val visibleTrips = when (filter) {
        1 -> uiState.trips.filter { it.state.equals("COMPLETED", ignoreCase = true) }
        2 -> uiState.trips.filter { it.state.equals("CANCELLED", ignoreCase = true) }
        else -> uiState.trips
    }

    Column(modifier = Modifier.fillMaxSize()) {
        HistoryHeader(tripCount = uiState.trips.size)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HistoryFilterChip(
                text = "Tất cả",
                selected = filter == 0,
                onClick = { filter = 0 },
                modifier = Modifier.weight(1f)
            )
            HistoryFilterChip(
                text = "Đã hoàn thành",
                selected = filter == 1,
                onClick = { filter = 1 },
                modifier = Modifier.weight(1f)
            )
            HistoryFilterChip(
                text = "Đã huỷ",
                selected = filter == 2,
                onClick = { filter = 2 },
                modifier = Modifier.weight(1f)
            )
        }

        if (uiState.notice != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 10.dp),
                shape = RoundedCornerShape(16.dp),
                color = ToiBrand.Mint
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = uiState.notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Navy,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 2.dp,
                bottom = 18.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (visibleTrips.isEmpty()) {
                item(key = "history-filter-empty") {
                    HistoryFilterEmptyCard(filter = filter)
                }
            } else {
                items(visibleTrips, key = { it.tripId }) { trip ->
                    TripHistoryCard(
                        trip = trip,
                        placeLabels = uiState.placeLabels[trip.tripId],
                        receipt = uiState.receipt,
                        onOpenTrip = onOpenTrip?.let { open -> { open(trip.tripId) } },
                        onViewReceipt = {
                            onAction(RiderTripHistoryUiAction.LoadReceipt(trip.tripId))
                        }
                    )
                }
            }

            if (uiState.nextCursor != null || uiState.isLoadingMore || uiState.paginationError != null) {
                item(key = "history-pagination") {
                    HistoryPaginationFooter(
                        isLoadingMore = uiState.isLoadingMore,
                        error = uiState.paginationError,
                        canLoadMore = uiState.nextCursor != null,
                        onLoadMore = { onAction(RiderTripHistoryUiAction.LoadMore) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryHeader(tripCount: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "HOẠT ĐỘNG",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Teal,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Lịch sử chuyến đi",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "$tripCount chuyến đã được TỚI ghi nhận",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        ToiWordmark(markSize = 24.dp)
    }
}

@Composable
private fun HistoryFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick
            ),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) ToiBrand.Navy else Color.White,
        border = if (selected) null else BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) Color.White else ToiBrand.Navy,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 9.dp)
        )
    }
}

@Composable
private fun TripHistoryCard(
    trip: TripHistoryItem,
    placeLabels: TripPlaceLabels?,
    receipt: RiderReceiptUiState?,
    onOpenTrip: (() -> Unit)?,
    onViewReceipt: () -> Unit
) {
    val showReceipt = historyReceiptAvailable(trip.state)
    val cardModifier = Modifier
        .fillMaxWidth()
        .shadow(elevation = 3.dp, shape = RoundedCornerShape(22.dp), clip = false)
        .clip(RoundedCornerShape(22.dp))
        .then(
            if (showReceipt) {
                Modifier.clickable(onClick = onViewReceipt)
            } else {
                Modifier
            }
        )

    Surface(
        modifier = cardModifier,
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        contentColor = ToiBrand.Navy,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ToiStatusPill(
                    text = historyStatusLabel(trip.state),
                    icon = historyStatusIcon(trip.state),
                    tint = historyStatusTint(trip.state)
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = historyTripWhenLabel(trip),
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    textAlign = TextAlign.End
                )
            }

            if (trip.pickup != null && trip.dropoff != null) {
                Spacer(modifier = Modifier.height(10.dp))
                HistoryRouteSummary(
                    pickup = trip.pickup,
                    dropoff = trip.dropoff,
                    pickupLabel = placeLabels?.pickup,
                    dropoffLabel = placeLabels?.dropoff
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = ToiBrand.Line)
            Spacer(modifier = Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                ToiInfoChip(
                    icon = historyServiceIcon(trip.serviceTier),
                    text = historyServiceLabel(trip.serviceTier)
                )
                trip.paymentMethod?.takeIf { it.isNotBlank() }?.let { method ->
                    Spacer(modifier = Modifier.width(6.dp))
                    ToiInfoChip(
                        icon = Icons.Rounded.Payments,
                        text = receiptPaymentMethodLabel(method)
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "Cước phí",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted
                    )
                    Text(
                        text = receiptAmountLabel(trip.fareAmountMinor, trip.fareCurrency),
                        style = MaterialTheme.typography.titleMedium,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Black
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = ToiBrand.Sand
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    val noReceiptCopy = historyNoReceiptCopy(trip.state)
                    if (noReceiptCopy != null) {
                        Text(
                            text = noReceiptCopy,
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted
                        )
                    } else {
                        if (trip.isPaymentAuthorized) {
                            Text(
                                text = "Uỷ quyền thanh toán: đã được dịch vụ chuyến đi ghi nhận.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Navy
                            )
                        }
                        val isLoadingThisReceipt =
                            receipt is RiderReceiptUiState.Loading && receipt.tripId == trip.tripId
                        Text(
                            text = when (trip.receiptState) {
                                ReceiptPresentation.OnDemand -> if (isLoadingThisReceipt) {
                                    "Đang tải hoá đơn…"
                                } else {
                                    "Nhấn để xem hoá đơn."
                                }
                                ReceiptPresentation.ReceiptUnavailable ->
                                    "Hoá đơn chưa sẵn sàng cho chuyến này."
                                ReceiptPresentation.Pending ->
                                    "Thanh toán đang chờ đến khi chuyến đi hoàn thành."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Mã chuyến: ${shortTripReference(trip.tripId)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (showReceipt) {
                    Surface(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onViewReceipt),
                        shape = CircleShape,
                        color = ToiBrand.Mint
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ReceiptLong,
                                contentDescription = null,
                                tint = ToiBrand.Teal,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Xem hoá đơn",
                                style = MaterialTheme.typography.labelSmall,
                                color = ToiBrand.Teal,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                } else if (onOpenTrip != null) {
                    TextButton(onClick = onOpenTrip) {
                        Text("Xem chuyến đi")
                    }
                }
            }
        }
    }
}

/** Two-stop route summary in the original TỚI dot-and-connector language. */
@Composable
internal fun HistoryRouteSummary(
    pickup: GeoPoint,
    dropoff: GeoPoint,
    pickupLabel: PlaceLabelUiState? = null,
    dropoffLabel: PlaceLabelUiState? = null
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(top = 5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .background(ToiBrand.Teal, CircleShape)
            )
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(26.dp)
                    .background(ToiBrand.Line)
            )
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .background(ToiBrand.Navy, CircleShape)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            RouteCoordinate(
                label = "Điểm đón",
                value = historyRouteValue(pickup, pickupLabel, "Điểm đón")
            )
            RouteCoordinate(
                label = "Điểm đến",
                value = historyRouteValue(dropoff, dropoffLabel, "Điểm đến")
            )
        }
    }
}

@Composable
private fun RouteCoordinate(
    label: String,
    value: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ToiBrand.Muted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HistoryPaginationFooter(
    isLoadingMore: Boolean,
    error: String?,
    canLoadMore: Boolean,
    onLoadMore: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (error != null) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 6.dp)
            )
        }
        when {
            isLoadingMore -> Row(
                modifier = Modifier.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    color = ToiBrand.Teal,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Đang tải thêm…",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }

            canLoadMore -> Surface(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onLoadMore),
                shape = CircleShape,
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (error != null) "Thử lại" else "Tải thêm",
                        style = MaterialTheme.typography.labelMedium,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryFilterEmptyCard(filter: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(ToiBrand.Mint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.ReceiptLong,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(27.dp)
            )
        }
        Text(
            text = "Không có chuyến phù hợp",
            style = MaterialTheme.typography.titleMedium,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 10.dp)
        )
        Text(
            text = when (filter) {
                1 -> "Chưa có chuyến nào đã hoàn thành."
                2 -> "Chưa có chuyến nào bị huỷ."
                else -> "Chọn bộ lọc khác để xem các chuyến đã được ghi nhận."
            },
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun HistoryLoadingPanel() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator(
            color = ToiBrand.Teal,
            modifier = Modifier.size(40.dp)
        )
        Text(
            text = "Đang tải lịch sử chuyến đi…",
            style = MaterialTheme.typography.bodyMedium,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(top = 14.dp)
        )
    }
}

@Composable
private fun HistoryStatePanel(
    icon: ImageVector,
    title: String,
    message: String,
    actionText: String?,
    onAction: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = Color.White,
            border = BorderStroke(1.dp, ToiBrand.Line)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .background(ToiBrand.Mint, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp)
                )
                if (actionText != null) {
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        onClick = onAction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ToiBrand.Teal,
                            contentColor = Color.White
                        )
                    ) {
                        Text(
                            text = actionText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

private fun historyStatusIcon(state: String): ImageVector = when (state.uppercase()) {
    "COMPLETED" -> Icons.Rounded.Check
    "CANCELLED" -> Icons.Rounded.Close
    "MATCHING" -> Icons.Rounded.Search
    "MATCH_FAILED", "RECOVERING" -> Icons.Rounded.ErrorOutline
    else -> Icons.Rounded.DirectionsCar
}

private fun historyStatusTint(state: String): Color = when (state.uppercase()) {
    "COMPLETED", "IN_PROGRESS", "DRIVER_ACCEPTED", "READY_TO_START" -> ToiBrand.Teal
    "CANCELLED", "MATCH_FAILED", "RECOVERING" -> ToiBrand.Muted
    else -> ToiBrand.Navy
}

private fun historyServiceIcon(serviceTier: String?): ImageVector = when (serviceTier?.uppercase()) {
    "MOTORBIKE" -> Icons.Rounded.TwoWheeler
    "CAR", "LARGE_CAR" -> Icons.Rounded.DirectionsCar
    else -> Icons.Rounded.LocalTaxi
}

private fun receiptTripId(state: RiderReceiptUiState): String? = when (state) {
    is RiderReceiptUiState.Loading -> null
    is RiderReceiptUiState.Loaded -> state.receipt.tripId
    is RiderReceiptUiState.Error -> state.tripId
    is RiderReceiptUiState.RatingSubmitting -> state.receipt.tripId
    is RiderReceiptUiState.RatingSubmitted -> state.receipt.tripId
    is RiderReceiptUiState.RatingFailed -> state.receipt.tripId
}

/**
 * Scoped light TỚI scheme for this tab. Theme ownership stays in the design
 * system; this only remaps the Material roles the receipt sheet and buttons
 * need to the original sand/navy/coral language.
 */
private val ToiHistoryColorScheme = LightColorScheme.copy(
    primary = ToiBrand.Teal,
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = ToiBrand.Teal,
    secondary = ToiBrand.Navy,
    onSecondary = Color.White,
    secondaryContainer = ToiBrand.Mint,
    onSecondaryContainer = ToiBrand.Navy,
    background = ToiBrand.Sand,
    onBackground = ToiBrand.Navy,
    surface = Color.White,
    onSurface = ToiBrand.Navy,
    surfaceVariant = ToiBrand.Sand,
    onSurfaceVariant = ToiBrand.Muted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = ToiBrand.Sand,
    surfaceContainerHigh = Color(0xFFF1ECE4),
    surfaceContainerHighest = Color(0xFFEAE3D9),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line
)
