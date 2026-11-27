package dev.ridehailing.mobile.presentation.rider.history

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import java.util.Locale

/**
 * Receipt bottom sheet with the real canonical receipt facts and the optional
 * one-per-completed-trip rating write. Nothing here claims a capture that the
 * server did not report, and the rating section only exists for COMPLETED
 * receipts without a server rating.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RiderReceiptSheet(
    state: RiderReceiptUiState,
    onDismiss: () -> Unit,
    onRetry: (String?) -> Unit,
    onRate: (tripId: String, stars: Int, tipMinor: Long) -> Unit,
    placeLabels: TripPlaceLabels? = null
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.White,
        contentColor = ToiBrand.Navy,
        scrimColor = Color.Black.copy(alpha = 0.38f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = ToiBrand.Line) }
    ) {
        when (state) {
            RiderReceiptUiState.Loading -> ReceiptLoadingBody(onDismiss = onDismiss)
            is RiderReceiptUiState.Error -> ReceiptErrorBody(
                message = state.message,
                onRetry = { onRetry(state.tripId) },
                onDismiss = onDismiss
            )
            is RiderReceiptUiState.Loaded -> ReceiptLoadedBody(
                receipt = state.receipt,
                onDismiss = onDismiss,
                onRate = onRate,
                placeLabels = placeLabels
            )
            is RiderReceiptUiState.RatingSubmitting -> ReceiptLoadedBody(
                receipt = state.receipt,
                isSubmitting = true,
                onDismiss = onDismiss,
                onRate = onRate,
                placeLabels = placeLabels
            )
            is RiderReceiptUiState.RatingSubmitted -> ReceiptLoadedBody(
                receipt = state.receipt,
                onDismiss = onDismiss,
                onRate = onRate,
                placeLabels = placeLabels
            )
            is RiderReceiptUiState.RatingFailed -> ReceiptLoadedBody(
                receipt = state.receipt,
                note = state.message,
                noteIsError = true,
                onDismiss = onDismiss,
                onRate = onRate,
                placeLabels = placeLabels
            )
        }
    }
}

@Composable
private fun ReceiptExploreHeader() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "BIÊN LAI",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Teal,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Hoá đơn chuyến đi",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
        }
        ToiWordmark(markSize = 24.dp)
    }
}

@Composable
private fun ReceiptLoadingBody(onDismiss: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ReceiptExploreHeader()
        Spacer(modifier = Modifier.height(28.dp))
        CircularProgressIndicator(
            color = ToiBrand.Teal,
            modifier = Modifier.size(38.dp)
        )
        Text(
            text = "Đang tải hoá đơn…",
            style = MaterialTheme.typography.bodyMedium,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(top = 14.dp)
        )
        Spacer(modifier = Modifier.height(20.dp))
        ReceiptGhostButton(text = "Đóng", onClick = onDismiss)
    }
}

@Composable
private fun ReceiptErrorBody(
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ReceiptExploreHeader()
        Spacer(modifier = Modifier.height(24.dp))
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(ToiBrand.Mint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(28.dp)
            )
        }
        Text(
            text = "Không thể tải hoá đơn",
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
        Spacer(modifier = Modifier.height(18.dp))
        Button(
            onClick = onRetry,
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
                text = "Thử lại",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        ReceiptGhostButton(text = "Đóng", onClick = onDismiss)
    }
}

@Composable
private fun ReceiptLoadedBody(
    receipt: RideReceipt,
    onDismiss: () -> Unit,
    onRate: (tripId: String, stars: Int, tipMinor: Long) -> Unit,
    note: String? = null,
    noteIsError: Boolean = false,
    isSubmitting: Boolean = false,
    placeLabels: TripPlaceLabels? = null
) {
    var showRatingDialog by remember(receipt.tripId) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp)
    ) {
        ReceiptExploreHeader()
        Spacer(modifier = Modifier.height(10.dp))

        Surface(
            shape = CircleShape,
            color = ToiBrand.Sand
        ) {
            Text(
                text = "Mã chuyến: ${receipt.tripId}",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        HistoryRouteSummary(
            pickup = receipt.pickup,
            dropoff = receipt.dropoff,
            pickupLabel = placeLabels?.pickup,
            dropoffLabel = placeLabels?.dropoff
        )
        Spacer(modifier = Modifier.height(14.dp))

        InfoRow(
            label = "Dịch vụ",
            value = historyServiceLabel(receipt.serviceTier)
        )
        InfoRow(
            label = "Khoảng cách",
            value = String.format(Locale.US, "%.1f km", receipt.distanceKm)
        )
        receipt.driverId?.let { driverId ->
            InfoRow(label = "Mã tài xế", value = driverId)
        }
        InfoRow(
            label = "Yêu cầu lúc",
            value = historyWhenLabel(receipt.requestedAt)
        )
        receipt.completedAt?.let { completedAt ->
            InfoRow(label = "Hoàn tất lúc", value = historyWhenLabel(completedAt))
        }

        ReceiptDivider()

        InfoRow(
            label = "Cước phí",
            value = receiptAmountLabel(receipt.fareMinor, receipt.currency)
        )
        if (receipt.discountMinor > 0L) {
            InfoRow(
                label = "Ưu đãi / thành viên",
                value = "-${receiptAmountLabel(receipt.discountMinor, receipt.currency)}"
            )
        }
        if (receipt.tipMinor > 0L) {
            InfoRow(
                label = "Tiền tip",
                value = "+${receiptAmountLabel(receipt.tipMinor, receipt.currency)}"
            )
        }

        ReceiptDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Tổng cộng",
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = receiptAmountLabel(receipt.totalMinor, receipt.currency),
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Black
            )
        }
        InfoRow(
            label = "Đã thu",
            value = receiptAmountLabel(receipt.chargedMinor, receipt.currency)
        )

        ReceiptDivider()

        InfoRow(
            label = "Phương thức",
            value = receiptPaymentMethodLabel(receipt.paymentMethod)
        )
        InfoRow(
            label = "Trạng thái thanh toán",
            value = receiptPaymentStatusLabel(receipt.paymentStatus)
        )
        InfoRow(
            label = "Uỷ quyền thanh toán",
            value = if (receipt.paymentAuthorized) "Đã ghi nhận" else "Chưa ghi nhận"
        )

        if (receipt.paymentMethod.equals("CASH", ignoreCase = true)) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = ToiBrand.Sand
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Thanh toán tiền mặt",
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = cashPaymentDetail(receipt.paymentStatus),
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }
        }

        ReceiptDivider()

        ReceiptRatingSection(
            receipt = receipt,
            note = note,
            noteIsError = noteIsError,
            isSubmitting = isSubmitting,
            onOpenRating = { showRatingDialog = true }
        )

        Spacer(modifier = Modifier.height(18.dp))
        ReceiptGhostButton(text = "Đóng", onClick = onDismiss)
    }

    if (showRatingDialog) {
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
private fun ReceiptRatingSection(
    receipt: RideReceipt,
    note: String?,
    noteIsError: Boolean,
    isSubmitting: Boolean,
    onOpenRating: () -> Unit
) {
    Text(
        text = "Đánh giá chuyến đi",
        style = MaterialTheme.typography.titleSmall,
        color = ToiBrand.Navy,
        fontWeight = FontWeight.Bold
    )
    Spacer(modifier = Modifier.height(8.dp))

    val existingRating = receipt.rating
    when {
        isSubmitting -> Row(verticalAlignment = Alignment.CenterVertically) {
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

        existingRating != null -> {
            ReceiptRatingSummary(
                rating = existingRating,
                currency = receipt.currency
            )
        }

        canRateHistoryReceipt(receipt) -> {
            Text(
                text = "Bạn thấy chuyến đi thế nào? Đánh giá của bạn giúp TỚI phục vụ tốt hơn.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
            if (note != null) {
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (noteIsError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        ToiBrand.Muted
                    },
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = onOpenRating,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(15.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ToiBrand.Teal,
                    contentColor = Color.White
                )
            ) {
                Text(
                    text = if (noteIsError) "Thử lại đánh giá" else "Đánh giá ngay",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        else -> Text(
            text = "Chuyến đi này không thể đánh giá.",
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted
        )
    }
}

@Composable
private fun ReceiptRatingSummary(
    rating: RideRating,
    currency: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(5) { index ->
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = null,
                    tint = if (index < rating.stars) ToiBrand.Amber else ToiBrand.Line,
                    modifier = Modifier.size(26.dp)
                )
            }
        }
        Text(
            text = "Bạn đã đánh giá ${rating.stars}/5",
            style = MaterialTheme.typography.titleSmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold
        )
        if (rating.tipMinor > 0L) {
            Text(
                text = "Tiền tip +${receiptAmountLabel(rating.tipMinor, currency)}",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
    }
}

@Composable
private fun HistoryRatingDialog(
    receipt: RideReceipt,
    onDismiss: () -> Unit,
    onSubmit: (stars: Int, tipMinor: Long) -> Unit
) {
    var stars by rememberSaveable { mutableStateOf(receipt.rating?.stars ?: 5) }
    var tipMinor by rememberSaveable { mutableStateOf(receipt.rating?.tipMinor ?: 0L) }
    val tipOptions = if (receipt.currency.equals("VND", ignoreCase = true)) {
        listOf(0L, 5_000L, 10_000L, 20_000L)
    } else {
        listOf(0L)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = Color.White,
            contentColor = ToiBrand.Navy
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Đánh giá chuyến đi",
                            style = MaterialTheme.typography.titleLarge,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Chuyến đi đã hoàn tất",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Đóng",
                            tint = ToiBrand.Muted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "Bạn thấy chuyến đi thế nào?",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Navy
                )

                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    repeat(5) { index ->
                        IconButton(
                            onClick = { stars = index + 1 },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = "Đánh giá ${index + 1} sao",
                                tint = if (index < stars) ToiBrand.Amber else ToiBrand.Line,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                }
                Text(
                    text = historyRatingCaption(stars),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (stars >= 4) ToiBrand.Teal else ToiBrand.Muted,
                    fontWeight = FontWeight.Bold
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 14.dp),
                    color = ToiBrand.Line
                )

                Text(
                    text = "Tiền tip cho tài xế",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Tuỳ chọn, gửi cùng đánh giá của bạn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )

                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    tipOptions.forEach { amount ->
                        val selected = tipMinor == amount
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { tipMinor = amount },
                            shape = RoundedCornerShape(13.dp),
                            color = if (selected) ToiBrand.Mint else Color.White,
                            border = BorderStroke(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) ToiBrand.Teal else ToiBrand.Line
                            )
                        ) {
                            Text(
                                text = if (amount == 0L) {
                                    "Không"
                                } else {
                                    receiptAmountLabel(amount, receipt.currency)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) ToiBrand.Teal else ToiBrand.Navy,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 9.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Button(
                    onClick = { onSubmit(stars, tipMinor) },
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
                        text = "Gửi đánh giá",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, ToiBrand.Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ToiBrand.Muted)
                ) {
                    Text(
                        text = "Để sau",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }
        }
    }
}

@Composable
private fun ReceiptDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 10.dp),
        color = ToiBrand.Line
    )
}

@Composable
private fun ReceiptGhostButton(
    text: String,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ToiBrand.Line),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = ToiBrand.Navy)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
    }
}

/** Payment method labels use the canonical CARD/CASH/WALLET vocabulary. */
internal fun receiptPaymentMethodLabel(method: String): String = when (method.uppercase()) {
    "CASH" -> "Tiền mặt"
    "CARD" -> "Thẻ"
    "WALLET" -> "Ví"
    else -> method
}

/** Every status maps to a factual label; none of them claims a capture. */
internal fun receiptPaymentStatusLabel(status: String): String = when (status.uppercase()) {
    "CAPTURED" -> "Đã thu tiền"
    "AUTHORIZED" -> "Đã uỷ quyền"
    "NOT_AUTHORIZED" -> "Chưa uỷ quyền"
    "NOT_CHARGED" -> "Chưa thu tiền"
    "CAPTURE_PENDING" -> "Đang xác nhận thu tiền"
    "UNAVAILABLE" -> "Chưa có trạng thái thanh toán"
    else -> status
}

/** Cash is collected outside the app; only the reported state is shown. */
internal fun cashPaymentDetail(status: String): String = when (status.uppercase()) {
    "CAPTURED" -> "TỚI đã ghi nhận thu tiền mặt."
    "AUTHORIZED" -> "TỚI đã ghi nhận uỷ quyền thanh toán tiền mặt."
    "NOT_AUTHORIZED" -> "TỚI chưa ghi nhận uỷ quyền thanh toán tiền mặt."
    "NOT_CHARGED" -> "TỚI chưa ghi nhận thu tiền mặt."
    "CAPTURE_PENDING" -> "TỚI đang xác nhận thanh toán tiền mặt."
    else -> "TỚI chưa có trạng thái thanh toán tiền mặt."
}

/** VND is rendered with the đồng sign; other currencies keep their code. */
internal fun receiptAmountLabel(amountMinor: Long, currency: String): String {
    val grouped = groupMinorDigits(amountMinor)
    return if (currency.equals("VND", ignoreCase = true)) {
        "$grouped ₫"
    } else {
        "$grouped $currency"
    }
}

private fun groupMinorDigits(value: Long): String {
    val digits = value.toString()
    val sign = if (digits.startsWith('-')) "-" else ""
    val body = digits.removePrefix("-")
    return sign + body.reversed().chunked(3).joinToString(".").reversed()
}
