package dev.ridehailing.mobile.presentation.rider.tripcomplete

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.rider.activetrip.DriverProfileUiState
import dev.ridehailing.mobile.presentation.rider.history.HistoryRatingDialog
import dev.ridehailing.mobile.presentation.rider.history.HistoryRouteSummary
import dev.ridehailing.mobile.presentation.rider.history.ReceiptRatingSummary
import dev.ridehailing.mobile.presentation.rider.history.TripPlaceLabels
import dev.ridehailing.mobile.presentation.rider.history.effectiveReceiptPaymentStatus
import dev.ridehailing.mobile.presentation.rider.history.historyServiceLabel
import dev.ridehailing.mobile.presentation.rider.history.historyWhenLabel
import dev.ridehailing.mobile.presentation.rider.history.receiptPaymentMethodLabel
import dev.ridehailing.mobile.presentation.rider.history.receiptPaymentStatusLabel
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiTripFormat
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Re-read cadence while a cash receipt still waits for the Driver's confirmation. */
internal val RiderTripCompleteCashRefreshInterval: Duration = 5.seconds

/**
 * Rider post-trip destination: the receipt plus the one rating/tip write the
 * server allows for a COMPLETED Trip.
 *
 * This reuses the history receipt's rating dialog and summary rather than
 * inventing a second rating surface, so the copy, tip options and one-rating
 * rule stay identical wherever the Rider finishes the trip. Driver identity
 * comes from the same canonical [DriverProfileUiState] the active-trip card
 * reads; no id, email or placeholder replaces a known name.
 */
@Composable
fun RiderTripCompleteScreen(
    state: RiderTripCompleteUiState,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onRate: (tripId: String, stars: Int, tipMinor: Long) -> Unit = { _, _, _ -> },
    onViewHistory: () -> Unit = {},
    onBookAgain: () -> Unit = {},
    onRefreshPendingPayment: () -> Unit = {}
) {
    var showRatingDialog by rememberSaveable(state.tripId) { mutableStateOf(false) }
    val receipt = state.receipt
    val fareLabel = RiderTripCompleteFormat.fareLabel(receipt)
    val cashPending = receipt != null &&
        effectiveReceiptPaymentStatus(receipt) == "CASH_PENDING_COLLECTION"
    // Collection is confirmed on the Driver's device; keep re-reading while
    // the receipt still says pending so the Rider sees it without leaving.
    AutoRefreshEffect(
        interval = RiderTripCompleteCashRefreshInterval,
        enabled = cashPending,
        key = state.tripId
    ) {
        onRefreshPendingPayment()
    }

    AppScaffold(modifier = modifier, containerColor = ToiBrand.Sand) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .background(ToiBrand.Sand)
                .testTag("rider_trip_complete_screen")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier
                        .size(44.dp)
                        .clickable(onClick = onBack),
                    shape = CircleShape,
                    color = Color.White,
                    shadowElevation = 4.dp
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
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .background(ToiBrand.Mint, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Text(
                    text = "Cảm ơn bạn đã đi cùng TỚI",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 10.dp)
                )
                if (fareLabel != null) {
                    Text(
                        text = fareLabel,
                        style = MaterialTheme.typography.displaySmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .testTag("rider_trip_complete_fare")
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                DriverCard(profile = state.driverProfile)
                Spacer(modifier = Modifier.height(12.dp))
                ReceiptCard(state = state, placeLabels = state.placeLabels)
                Spacer(modifier = Modifier.height(12.dp))
                RatingCard(
                    receipt = receipt,
                    receiptLoading = state.receiptLoading,
                    submitting = state.ratingSubmitting,
                    error = state.ratingError,
                    onOpenRating = { showRatingDialog = true }
                )
                Spacer(modifier = Modifier.height(14.dp))
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onViewHistory,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ToiBrand.Teal,
                        contentColor = Color.White
                    )
                ) {
                    Text("Xem lại chuyến", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onBookAgain,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, ToiBrand.Teal),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ToiBrand.Teal)
                ) {
                    Text("Đặt chuyến mới", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showRatingDialog && receipt != null) {
        HistoryRatingDialog(
            receipt = receipt,
            onDismiss = { showRatingDialog = false },
            onSubmit = { stars, tipMinor ->
                showRatingDialog = false
                onRate(receipt.tripId, stars, tipMinor)
            }
        )
    }
}

@Composable
private fun DriverCard(profile: DriverProfileUiState) {
    val name = RiderTripCompleteFormat.driverName(profile) ?: return
    val rating = RiderTripCompleteFormat.driverRating(profile)
    val loaded = profile as? DriverProfileUiState.Loaded

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Tài xế",
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            InfoRow(
                label = "Họ tên",
                value = name,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .testTag("rider_trip_complete_driver_name")
            )
            loaded?.let { profile ->
                InfoRow(label = "Xe", value = ToiTripFormat.vehicleLabel(profile.profile))
                InfoRow(label = "Biển số", value = ToiTripFormat.plateLabel(profile.profile))
            }
            if (rating != null) {
                InfoRow(
                    label = "Đánh giá tài xế",
                    value = rating,
                    modifier = Modifier.testTag("rider_trip_complete_driver_rating")
                )
            }
        }
    }
}

@Composable
private fun ReceiptCard(
    state: RiderTripCompleteUiState,
    placeLabels: TripPlaceLabels?
) {
    val receipt = state.receipt
    val settledRating = receipt?.rating
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Biên lai",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.weight(1f))
                ToiWordmark(markSize = 24.dp)
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = ToiBrand.Line
            )
            val settledRating = receipt?.rating
            when {
                state.receiptLoading -> Text(
                    text = "Đang tải hoá đơn…",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )

                receipt != null -> ReceiptFacts(
                    receipt = receipt,
                    placeLabels = placeLabels
                )

                state.receiptError != null -> Text(
                    text = state.receiptError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )

                else -> Text(
                    text = "Hoá đơn chưa sẵn sàng cho chuyến này.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }
    }
}

@Composable
private fun ReceiptFacts(receipt: RideReceipt, placeLabels: TripPlaceLabels?) {
    InfoRow(label = "Dịch vụ", value = historyServiceLabel(receipt.serviceTier))
    InfoRow(
        label = "Khoảng cách",
        value = String.format(Locale.US, "%.1f km", receipt.distanceKm).replace('.', ',')
    )
    InfoRow(label = "Yêu cầu lúc", value = historyWhenLabel(receipt.requestedAt))
    receipt.completedAt?.let { completedAt ->
        InfoRow(label = "Hoàn tất lúc", value = historyWhenLabel(completedAt))
    }
    Spacer(modifier = Modifier.height(10.dp))
    HistoryRouteSummary(
        pickup = receipt.pickup,
        dropoff = receipt.dropoff,
        pickupLabel = placeLabels?.pickup,
        dropoffLabel = placeLabels?.dropoff
    )
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 10.dp),
        color = ToiBrand.Line
    )
    InfoRow(label = "Cước phí", value = formatFareAmount(receipt.fareMinor, receipt.currency))
    if (receipt.tipMinor > 0L) {
        InfoRow(label = "Tip", value = "+${formatFareAmount(receipt.tipMinor, receipt.currency)}")
    }
    InfoRow(
        label = "Tổng cộng",
        value = formatFareAmount(receipt.totalMinor, receipt.currency)
    )
    InfoRow(label = "Phương thức", value = receiptPaymentMethodLabel(receipt))
    InfoRow(
        label = "Thanh toán",
        value = receiptPaymentStatusLabel(effectiveReceiptPaymentStatus(receipt))
    )
}

@Composable
private fun RatingCard(
    receipt: RideReceipt?,
    receiptLoading: Boolean,
    submitting: Boolean,
    error: String?,
    onOpenRating: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rider_trip_complete_rating_section"),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Đánh giá chuyến đi",
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(6.dp))
            val settledRating = receipt?.rating
            when {
                submitting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = ToiBrand.Teal,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Đang gửi đánh giá…",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }

                settledRating != null -> ReceiptRatingSummary(rating = settledRating)

                receiptLoading -> Text(
                    // A pending read is not "no ratings yet".
                    text = RiderTripCompleteFormat.UnknownLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )

                RiderTripCompleteFormat.canRate(receipt) -> {
                    Text(
                        text = RiderTripCompleteFormat.ratingSummary(receipt?.rating),
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("rider_trip_complete_rating_empty")
                    )
                    Text(
                        text = "Bạn thấy chuyến đi thế nào? Đánh giá của bạn giúp TỚI phục vụ tốt hơn.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    if (error != null) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Button(
                        onClick = onOpenRating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .height(48.dp)
                            .testTag("rider_trip_complete_rate_button"),
                        shape = RoundedCornerShape(15.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ToiBrand.Teal,
                            contentColor = Color.White
                        )
                    ) {
                        Text("Đánh giá ngay", fontWeight = FontWeight.Bold)
                    }
                }

                receipt == null -> Text(
                    text = RiderTripCompleteFormat.UnknownLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )

                else -> Text(
                    text = "Chuyến đi này không thể đánh giá.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }
    }
}
