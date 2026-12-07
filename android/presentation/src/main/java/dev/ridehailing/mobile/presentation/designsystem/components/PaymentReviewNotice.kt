package dev.ridehailing.mobile.presentation.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.toi.ToiBrand

/**
 * Copy and visibility for the server-reported payment review condition
 * (`reviewRequired`).
 *
 * This is an ADDITIONAL financial state, never a replacement for the money
 * state: the cash/payment-status rows keep whatever the server reported, and
 * this notice is layered beside them. The copy names a review process; it
 * never claims money was collected, never claims money is owed, and never
 * carries an amount — the amount rows stay server-authoritative.
 */
internal const val PAYMENT_REVIEW_TITLE = "Cần xem xét thanh toán"

internal const val PAYMENT_REVIEW_DETAIL = "TỚI đang xem xét giao dịch thanh toán của chuyến này."

/**
 * The notice is driven only by the authoritative flag. It is deliberately not
 * derived from the money status: deriving it would re-introduce the masking
 * this field exists to remove.
 */
internal fun showsPaymentReviewNotice(reviewRequired: Boolean): Boolean = reviewRequired

@Composable
internal fun PaymentReviewNotice(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = ToiBrand.Sand
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = PAYMENT_REVIEW_TITLE,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = PAYMENT_REVIEW_DETAIL,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
    }
}
