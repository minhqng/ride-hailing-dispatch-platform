package dev.ridehailing.mobile.presentation.designsystem.components

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The server reports `reviewRequired` when a trip's payment saga left the
 * capture outcome unresolved. That is an ADDITIONAL financial state: it must
 * ride beside the money state (the cash attestation above all) and must never
 * replace it, suppress it, or assert a collection.
 */
class PaymentReviewNoticeTest {

    @Test
    fun noticeCopyNamesAReviewWithoutClaimingCollectionOrAnAmount() {
        assertEquals("Cần xem xét thanh toán", PAYMENT_REVIEW_TITLE)
        assertEquals("TỚI đang xem xét giao dịch thanh toán của chuyến này.", PAYMENT_REVIEW_DETAIL)
        // No collection claim, and no money format anywhere in the copy: the
        // notice can never invent or alter a figure.
        listOf("Đã thu", "đã thu", "₫", "đ ").forEach { forbidden ->
            assertFalse(
                "notice copy must not contain <$forbidden>",
                PAYMENT_REVIEW_TITLE.contains(forbidden) || PAYMENT_REVIEW_DETAIL.contains(forbidden)
            )
        }
        assertFalse(PAYMENT_REVIEW_TITLE.any { it.isDigit() })
        assertFalse(PAYMENT_REVIEW_DETAIL.any { it.isDigit() })
    }

    @Test
    fun theNoticeIsDrivenOnlyByTheAuthoritativeFlag() {
        assertTrue(showsPaymentReviewNotice(reviewRequired = true))
        assertFalse(showsPaymentReviewNotice(reviewRequired = false))
    }

    @Test
    fun driverTripUiModelCarriesTheFlagIndependentlyOfTheMoneyState() {
        // For CASH the money state stays the attestation state; the review flag
        // is the only signal that the capture outcome is unresolved.
        val snapshot = TripSnapshot(
            tripId = "trip-review",
            state = "COMPLETED",
            statusVersion = 7,
            pickup = GeoPoint(10.0, 106.0),
            dropoff = GeoPoint(10.1, 106.1),
            fareAmountMinor = 120_000L,
            fareCurrency = "VND",
            matchingRound = 1,
            assignedDriverId = "driver-a",
            createdAt = "2026-12-01T11:30:00Z",
            lastUpdatedAt = "2026-12-01T11:45:00Z",
            paymentMethod = "CASH",
            paymentReviewRequired = true
        )
        val info = DriverTripUiState.ActiveDriverTripInfo.fromDomain(snapshot)
        assertTrue(info.paymentReviewRequired)
        assertEquals("CASH", info.paymentMethod)

        // Absent on the wire means false: an older payload never invents a review.
        val quiet = DriverTripUiState.ActiveDriverTripInfo.fromDomain(
            snapshot.copy(paymentReviewRequired = false)
        )
        assertFalse(quiet.paymentReviewRequired)
    }
}
