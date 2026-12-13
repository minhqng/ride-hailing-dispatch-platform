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
import dev.ridehailing.mobile.presentation.designsystem.components.PaymentReviewNotice
import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
import dev.ridehailing.mobile.presentation.designsystem.components.showsPaymentReviewNotice
import dev.ridehailing.mobile.presentation.designsystem.components.isLegacyFareVersion
import dev.ridehailing.mobile.presentation.driver.offer.shortTripReference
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
            is RiderReceiptUiState.Loading -> ReceiptLoadingBody(onDismiss = onDismiss)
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
                text = "Mã chuyến: ${shortTripReference(receipt.tripId)}",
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
            value = String.format(Locale.US, "%.1f km", receipt.distanceKm).replace('.', ',')
        )
        InfoRow(
            label = "Yêu cầu lúc",
            value = historyWhenLabel(receipt.requestedAt)
        )
        receipt.completedAt?.let { completedAt ->
            InfoRow(label = "Hoàn tất lúc", value = historyWhenLabel(completedAt))
        }

        ReceiptDivider()

        ReceiptFareBreakdown(receipt)
        val paymentStatus = effectiveReceiptPaymentStatus(receipt)
        val cashFact = confirmedCashReceiptFact(receipt)

        ReceiptDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (receipt.tipMinor > 0L) "Cước và tip đã ghi nhận" else "Tổng cước",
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
            label = chargedLineLabel(receipt),
            value = receiptChargedAmount(receipt)?.let { receiptAmountLabel(it, receipt.currency) } ?: "—"
        )

        ReceiptDivider()

        InfoRow(
            label = "Phương thức",
            value = receiptPaymentMethodLabel(receipt)
        )
        InfoRow(
            label = "Trạng thái thanh toán",
            value = receiptPaymentStatusLabel(paymentStatus)
        )
        if (isOnlinePaid(receipt)) {
            receipt.onlinePaidAt?.takeIf { it.isNotBlank() }?.let { paidAt ->
                InfoRow(label = "Thanh toán online lúc", value = historyWhenLabel(paidAt))
            }
        }
        InfoRow(
            label = "Uỷ quyền thanh toán",
            value = if (receipt.paymentAuthorized) "Đã ghi nhận" else "Chưa ghi nhận"
        )

        // Server-reported payment-saga review condition. Layered BESIDE the
        // status/cash rows, never instead of them, and never with an amount.
        if (showsPaymentReviewNotice(receipt.paymentReviewRequired)) {
            Spacer(modifier = Modifier.height(10.dp))
            PaymentReviewNotice()
        }

        if (receipt.paymentMethod.equals("CASH", ignoreCase = true) && !isOnlinePaid(receipt)) {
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
                        text = cashPaymentDetail(paymentStatus),
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                    cashFact?.let { collection ->
                        Text(
                            text = cashCollectionAttestationText(collection, receipt.currency),
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Teal,
                            fontWeight = FontWeight.Bold
                        )
                    }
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
            ReceiptRatingSummary(rating = existingRating)
            if (existingRating.tipMinor > 0L && existingRating.tipMinor != receipt.tipMinor) {
                InfoRow(
                    label = "Tip đã ghi nhận",
                    value = receiptAmountLabel(existingRating.tipMinor, receipt.currency)
                )
            }
        }

        canRateHistoryReceipt(receipt) -> {
            // A loaded receipt with no rating is a settled empty state, not a
            // loading placeholder. Loading is a separate sheet body entirely.
            historyRatingEmptyLabel(receipt)?.let { empty ->
                Text(
                    text = empty,
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "Bạn thấy chuyến đi thế nào? Đánh giá của bạn giúp TỚI phục vụ tốt hơn.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 4.dp)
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
internal fun ReceiptRatingSummary(rating: RideRating) {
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
    }
}

@Composable
internal fun HistoryRatingDialog(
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
                    text = if (receipt.paymentMethod.equals("CASH", ignoreCase = true)) {
                        "Ghi nhận tip gửi ngoài ứng dụng"
                    } else {
                        "Ghi nhận tip cho tài xế (chưa thu)"
                    },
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

/**
 * One reconciling receipt line. Amounts stay raw minors so the
 * model is unit-testable; [isDiscount]/[isAdjustment] drive the −/+ prefixes,
 * [informational] marks transparency lines that are INCLUDED in the total.
 */
internal data class ReceiptBreakdownLine(
    val label: String,
    val amountMinor: Long,
    val isDiscount: Boolean = false,
    val isAdjustment: Boolean = false,
    val informational: Boolean = false
)

/**
 * Pure receipt line model. Ordering is
 * the reconciling chain `grossBeforeDiscount − promo − membership +
 * minFareAdjustment = fareMinor`. Omitted fields are never rendered — a
 * missing value must not appear as a fake zero line (missing-vs-zero rule).
 */
internal fun receiptBreakdownLines(receipt: RideReceipt): List<ReceiptBreakdownLine> {
    val lines = mutableListOf<ReceiptBreakdownLine>()
    receipt.grossBeforeDiscountMinor?.let { gross ->
        lines += ReceiptBreakdownLine(label = "Cước trước giảm giá", amountMinor = gross)
    }
    if (receipt.discountMinor > 0L) {
        // discountMinor is promo only; membership is a separate frozen field.
        lines += ReceiptBreakdownLine(
            label = "Khuyến mãi",
            amountMinor = receipt.discountMinor,
            isDiscount = true
        )
    }
    receipt.membershipDiscountMinor?.takeIf { it > 0L }?.let { membership ->
        lines += ReceiptBreakdownLine(
            label = "Ưu đãi thành viên",
            amountMinor = membership,
            isDiscount = true
        )
    }
    receipt.minFareAdjustmentMinor?.takeIf { it > 0L }?.let { adjustment ->
        lines += ReceiptBreakdownLine(
            label = "Điều chỉnh cước tối thiểu",
            amountMinor = adjustment,
            isAdjustment = true
        )
    }
    lines += ReceiptBreakdownLine(label = "Cước phí", amountMinor = receipt.fareMinor)
    receipt.taxMinor?.takeUnless { isLegacyFareVersion(receipt.priceVersion) }?.let { tax ->
        val included = receipt.taxMode?.equals("INCLUDED", ignoreCase = true) ?: true
        lines += ReceiptBreakdownLine(
            label = if (included) {
                "VAT (đã bao gồm trong cước)"
            } else {
                "VAT"
            },
            amountMinor = tax,
            informational = true
        )
    }
    if (receipt.tipMinor > 0L) {
        lines += ReceiptBreakdownLine(
            label = tipLineLabel(receipt),
            amountMinor = receipt.tipMinor,
            isAdjustment = true
        )
    }
    return lines
}

/**
 * Truthful reconciliation check: true only when every
 * discount/adjustment field is present and the lines sum exactly to
 * [RideReceipt.fareMinor]; null when fields are missing — no claim is made.
 */
internal fun receiptLinesReconcile(receipt: RideReceipt): Boolean? {
    val gross = receipt.grossBeforeDiscountMinor ?: return null
    val membership = receipt.membershipDiscountMinor ?: return null
    val minFareAdjustment = receipt.minFareAdjustmentMinor ?: return null
    return gross - receipt.discountMinor - membership + minFareAdjustment == receipt.fareMinor
}

/**
 * Truthful tip caption: a recorded tip is never presented as
 * charged. CARD tips are recorded-not-collected; CASH tips are out-of-band.
 */
internal fun tipLineLabel(receipt: RideReceipt): String = when (receipt.tipStatus) {
    dev.ridehailing.mobile.domain.trip.TipStatus.RECORDED_NOT_COLLECTED -> "Tip (chưa thu)"
    dev.ridehailing.mobile.domain.trip.TipStatus.OUT_OF_BAND -> "Tip ghi nhận (ngoài ứng dụng)"
    dev.ridehailing.mobile.domain.trip.TipStatus.NONE -> "Tip"
    // No disclosed status: label without a collection claim.
    null -> "Tip đã ghi nhận"
}

/** p0-v1 receipts carry no tax/commission/net breakdown; flag, never zero-fill. */
internal fun receiptLegacyPriceNote(receipt: RideReceipt): String? =
    if (isLegacyFareVersion(receipt.priceVersion)) {
        "Chuyến dùng bảng giá cũ (${receipt.priceVersion}). Hoa hồng và thuế chưa được tách riêng."
    } else {
        null
    }

private fun confirmedCashReceiptFact(receipt: RideReceipt) = receipt.cashCollection?.takeIf {
    receipt.state == "COMPLETED" && receipt.paymentMethod.equals("CASH", ignoreCase = true) &&
        receipt.paymentStatus == "CASH_COLLECTED" && it.collectedAmountMinor == receipt.fareMinor &&
        !it.confirmedAt.isNullOrBlank() && !it.confirmedByDriverId.isNullOrBlank() &&
        (receipt.driverId == null || it.confirmedByDriverId == receipt.driverId)
}

internal fun effectiveReceiptPaymentStatus(receipt: RideReceipt): String {
    // ONLINE_PAID takes precedence over CASH_COLLECTED: the sandbox payment is
    // the settled money truth even if a stale cash status is also present.
    if (isOnlinePaid(receipt)) return "ONLINE_PAID"
    if (!receipt.paymentMethod.equals("CASH", ignoreCase = true)) {
        return when (receipt.paymentStatus) {
            "CASH_COLLECTED", "CASH_PENDING_COLLECTION" -> "UNAVAILABLE"
            else -> receipt.paymentStatus
        }
    }
    return when {
        // Server truth for the confirmation wins even when the legacy nested
        // fact is absent; the fact stays a fallback for pre-flag payloads.
        receipt.cashCollected || confirmedCashReceiptFact(receipt) != null -> "CASH_COLLECTED"
        receipt.state == "COMPLETED" -> "CASH_PENDING_COLLECTION"
        receipt.paymentStatus == "CAPTURED" || receipt.paymentStatus == "CASH_COLLECTED" -> "UNAVAILABLE"
        else -> receipt.paymentStatus
    }
}

internal fun receiptChargedAmount(receipt: RideReceipt): Long? {
    if (isOnlinePaid(receipt)) {
        // A settled sandbox payment charged the receipt's own captured amount;
        // a zero captured value means "not reported", so the frozen total is
        // the truthful charged figure instead of a fake 0.
        return receipt.chargedMinor.takeIf { it > 0L } ?: receipt.totalMinor
    }
    if (receipt.paymentMethod.equals("CASH", ignoreCase = true)) {
        return confirmedCashReceiptFact(receipt)?.collectedAmountMinor
            ?: if (receipt.cashCollected && receipt.state == "COMPLETED") receipt.fareMinor else 0L
    }
    if (receipt.tipMinor > 0L && receipt.chargedMinor > receipt.fareMinor) return null
    // The server reports chargedMinor = 0 for every state that has captured
    // nothing yet. That zero means "not captured", not "captured nothing", so
    // those states get no amount row at all instead of a settled 0.
    return when (effectiveReceiptPaymentStatus(receipt)) {
        "AUTHORIZED", "CAPTURE_PENDING", "REQUIRES_REVIEW" -> null
        else -> receipt.chargedMinor
    }
}

internal fun chargedLineLabel(receipt: RideReceipt): String = when (effectiveReceiptPaymentStatus(receipt)) {
    // The internal sandbox PSP flipped the Trip to paid: state it plainly.
    "ONLINE_PAID" -> "Đã thanh toán online"
    // Unconfirmed cash has collected nothing: the amount row must agree with
    // the "Chờ thu tiền mặt" status, never claim a collection.
    "CASH_PENDING_COLLECTION" -> "Chưa thu (chờ tài xế xác nhận)"
    "CASH_COLLECTED" -> "Đã thu (tài xế xác nhận)"
    "CAPTURED" -> "Đã thanh toán (mô phỏng)"
    "CAPTURE_PENDING" -> "Đang xác nhận thu tiền"
    // Authorized but not captured: the hold exists, no money has moved. The
    // label states that instead of leaving the row as a bare "Số tiền" that
    // reads as a settled charge.
    "AUTHORIZED" -> "Chưa thu (đã uỷ quyền)"
    // The payment saga exhausted its bounded capture policy, so whether money
    // moved is unresolved: say so rather than claim a collection or a zero.
    "REQUIRES_REVIEW" -> "Chưa xác định (đang đối soát)"
    // Terminal rides without a charge (cancelled, match-failed) and every
    // other non-collected state state the absence of collection explicitly.
    "NOT_CHARGED", "NOT_AUTHORIZED", "UNAVAILABLE" -> "Chưa thu tiền"
    // Unknown future state: name the amount without asserting a collection.
    else -> "Số tiền"
}

/** Attestation copy: the driver confirms collection; never "hệ thống đã thu". */
internal fun cashCollectionAttestationText(
    collection: dev.ridehailing.mobile.domain.trip.CashCollectionRecord,
    currency: String
): String {
    // A legacy record without an amount never becomes "0 ₫": the copy states
    // the attestation without an invented amount (missing-vs-zero rule).
    val amountText = collection.collectedAmountMinor?.let {
        receiptAmountLabel(it, collection.currency.ifBlank { currency })
    }
    val at = collection.confirmedAt?.let { " lúc ${historyWhenLabel(it)}" } ?: ""
    return if (amountText != null) {
        "Tài xế xác nhận đã thu $amountText$at."
    } else {
        "Tài xế xác nhận đã thu tiền mặt$at."
    }
}

/**
 * Driver-side transparency labels. A commission or a driver net is never the
 * rider's charge, so the wording says so and the pair is unit-testable.
 */
internal const val ReceiptCommissionNotChargeLabel =
    "Hoa hồng nền tảng (không phải số bạn trả)"
internal const val ReceiptDriverNetNotChargeLabel =
    "Tài xế thực nhận (không phải số bạn trả)"

@Composable
private fun ReceiptFareBreakdown(receipt: RideReceipt) {
    receiptBreakdownLines(receipt).forEach { line ->
        val amount = receiptAmountLabel(line.amountMinor, receipt.currency)
        InfoRow(
            label = line.label,
            value = when {
                line.isDiscount -> "-$amount"
                line.isAdjustment -> "+$amount"
                else -> amount
            },
            valueColor = when {
                line.isDiscount -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurface
            }
        )
    }
    // Transparency lines: shown only when the server discloses them, and never
    // for a p0-v1 receipt whose breakdown was not captured (missing-vs-zero).
    // The labels state that a driver-side figure is not what the rider paid.
    if (!isLegacyFareVersion(receipt.priceVersion)) {
        receipt.commissionMinor?.let { commission ->
            InfoRow(
                label = ReceiptCommissionNotChargeLabel,
                value = receiptAmountLabel(commission, receipt.currency)
            )
        }
        receipt.driverNetMinor?.let { net ->
            InfoRow(
                label = ReceiptDriverNetNotChargeLabel,
                value = receiptAmountLabel(net, receipt.currency)
            )
        }
    }
    if (receiptLinesReconcile(receipt) == true) {
        Text(
            text = "Các dòng trên khớp với tổng cước.",
            style = MaterialTheme.typography.labelSmall,
            color = ToiBrand.Muted
        )
    }
    receiptLegacyPriceNote(receipt)?.let { note ->
        Text(
            text = note,
            style = MaterialTheme.typography.labelSmall,
            color = ToiBrand.Muted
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

/** True only for explicit server sandbox-payment truth; absent means unpaid. */
internal fun isOnlinePaid(receipt: RideReceipt): Boolean =
    receipt.onlinePaid || receipt.paymentStatus == "ONLINE_PAID"

/**
 * Effective method for the receipt. An online-paid CASH trip must never print
 * "Tiền mặt": the money moved through the internal sandbox PSP instead.
 */
internal fun receiptPaymentMethodLabel(receipt: RideReceipt): String =
    if (isOnlinePaid(receipt)) "Trực tuyến (Sandbox)" else receiptPaymentMethodLabel(receipt.paymentMethod)

/** Every status maps to a factual label; none of them claims a capture. */
internal fun receiptPaymentStatusLabel(status: String): String = when (status.uppercase()) {
    // The internal sandbox PSP settled the trip; this is not a simulated CARD capture.
    "ONLINE_PAID" -> "Đã thanh toán online"
    // CARD capture truth is the pilot simulator; the copy never claims a real PSP.
    "CAPTURED" -> "Đã thanh toán (mô phỏng)"
    "AUTHORIZED" -> "Đã uỷ quyền"
    "NOT_AUTHORIZED" -> "Chưa uỷ quyền"
    "NOT_CHARGED" -> "Chưa thu tiền"
    "CAPTURE_PENDING" -> "Đang xác nhận thu tiền"
    "CASH_PENDING_COLLECTION" -> "Chờ thu tiền mặt"
    "CASH_COLLECTED" -> "Đã thu tiền mặt"
    // Reachable from RiderProductEndpoints: the capture outcome is unresolved.
    "REQUIRES_REVIEW" -> "Cần xem xét thanh toán"
    "UNAVAILABLE" -> "Chưa có trạng thái thanh toán"
    else -> status
}

/** Cash is attested by the driver; only the reported state is shown. */
internal fun cashPaymentDetail(status: String): String = when (status.uppercase()) {
    "ONLINE_PAID" -> "Chuyến đã được thanh toán online qua cổng sandbox nội bộ."
    "CAPTURED" -> "TỚI chưa có xác nhận thu tiền mặt của tài xế."
    "AUTHORIZED" -> "TỚI đã ghi nhận uỷ quyền thanh toán tiền mặt."
    "NOT_AUTHORIZED" -> "TỚI chưa ghi nhận uỷ quyền thanh toán tiền mặt."
    "NOT_CHARGED" -> "TỚI chưa ghi nhận thu tiền mặt."
    "CAPTURE_PENDING" -> "TỚI đang xác nhận thanh toán tiền mặt."
    "CASH_PENDING_COLLECTION" ->
        "TỚI đang chờ tài xế xác nhận đã thu tiền mặt."
    "CASH_COLLECTED" ->
        "Tài xế xác nhận đã thu tiền mặt."
    else -> "TỚI chưa có trạng thái thanh toán tiền mặt."
}

/**
 * VND is rendered with the đồng sign via the shared fare formatter; other
 * currencies keep their code. Delegates to [formatFareAmount] so every money
 * surface groups identically.
 */
internal fun receiptAmountLabel(amountMinor: Long, currency: String): String =
    formatFareAmount(amountMinor, currency)
