package dev.ridehailing.mobile.presentation.rider.history

import org.junit.Assert.assertEquals
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.CashCollectionRecord
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.domain.trip.TipStatus
import dev.ridehailing.mobile.presentation.designsystem.components.isLegacyFareVersion
import dev.ridehailing.mobile.presentation.designsystem.components.showsPaymentReviewNotice
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Presentation labels for the receipt overlay. These are pure mappings so the
 * honest cash/payment copy is verified without a device.
 */
class RiderReceiptLabelsTest {

    @Test
    fun `cash method and terminal states keep factual labels`() {
        assertEquals("Tiền mặt", receiptPaymentMethodLabel("CASH"))
        assertEquals("Chưa thu tiền", receiptPaymentStatusLabel("NOT_CHARGED"))
        assertEquals("TỚI chưa ghi nhận thu tiền mặt.", cashPaymentDetail("NOT_CHARGED"))
        // CARD capture truth is the pilot simulator; the label says so.
        assertEquals("Đã thanh toán (mô phỏng)", receiptPaymentStatusLabel("CAPTURED"))
        assertEquals("TỚI chưa có xác nhận thu tiền mặt của tài xế.", cashPaymentDetail("CAPTURED"))
    }

    @Test
    fun `truthful cash collection states use attestation copy`() {
        assertEquals("Chờ thu tiền mặt", receiptPaymentStatusLabel("CASH_PENDING_COLLECTION"))
        assertEquals(
            "TỚI đang chờ tài xế xác nhận đã thu tiền mặt.",
            cashPaymentDetail("CASH_PENDING_COLLECTION")
        )
        assertEquals("Đã thu tiền mặt", receiptPaymentStatusLabel("CASH_COLLECTED"))
        assertTrue(cashPaymentDetail("CASH_COLLECTED").contains("Tài xế xác nhận đã thu tiền mặt"))
    }

    @Test
    fun `card and wallet statuses never claim more than the reported state`() {
        assertEquals("Thẻ", receiptPaymentMethodLabel("CARD"))
        assertEquals("Ví", receiptPaymentMethodLabel("WALLET"))
        assertEquals("Đã uỷ quyền", receiptPaymentStatusLabel("AUTHORIZED"))
        assertEquals("Chưa uỷ quyền", receiptPaymentStatusLabel("NOT_AUTHORIZED"))
        assertEquals("Đang xác nhận thu tiền", receiptPaymentStatusLabel("CAPTURE_PENDING"))
        assertEquals("Chưa có trạng thái thanh toán", receiptPaymentStatusLabel("UNAVAILABLE"))
    }

    @Test
    fun `vnd amounts use the dong sign and other currencies keep their code`() {
        assertEquals("152.000 ₫", receiptAmountLabel(152000L, "VND"))
        assertEquals("0 ₫", receiptAmountLabel(0L, "vnd"))
        assertEquals("162.000 USD", receiptAmountLabel(162000L, "USD"))
    }

    @Test
    fun legacyCashCaptureCannotBecomeDriverAttestation() {
        val legacy = receipt("CASH")
        assertEquals("CASH_PENDING_COLLECTION", effectiveReceiptPaymentStatus(legacy))
        assertEquals(0L, receiptChargedAmount(legacy))
        val attested = legacy.copy(
            paymentStatus = "CASH_COLLECTED",
            cashCollection = CashCollectionRecord("trip", 120000L, "VND", "2026-12-01T12:00:00Z", "driver")
        )
        assertEquals("CASH_COLLECTED", effectiveReceiptPaymentStatus(attested))
        assertEquals(120000L, receiptChargedAmount(attested))
        assertEquals("Đã thu (tài xế xác nhận)", chargedLineLabel(attested))
    }

    @Test
    fun unconfirmedCashReceiptNeverLabelsMoneyAsCollected() {
        // An unconfirmed cash trip has collected nothing: the amount row must
        // agree with the payment-status row ("Chờ thu tiền mặt"), never with a
        // "Đã thu" (collected) claim.
        val pending = receipt("CASH")
        assertEquals("CASH_PENDING_COLLECTION", effectiveReceiptPaymentStatus(pending))
        assertEquals("Chưa thu (chờ tài xế xác nhận)", chargedLineLabel(pending))
        assertEquals("Chờ thu tiền mặt", receiptPaymentStatusLabel(effectiveReceiptPaymentStatus(pending)))
    }

    @Test
    fun cashCollectedServerFlagIsTheReceiptTruthWithoutALegacyNestedFact() {
        // The new contract reports confirmation through cashCollected +
        // CASH_COLLECTED. A payload may omit the legacy nested fact; the status
        // and the fare amount still come from server truth, not local invention.
        val collected = receipt("CASH").copy(
            paymentStatus = "CASH_COLLECTED",
            cashCollected = true,
            cashCollectedAt = "2026-12-08T09:15:00Z"
        )
        assertEquals("CASH_COLLECTED", effectiveReceiptPaymentStatus(collected))
        assertEquals(120000L, receiptChargedAmount(collected))
        assertEquals("Đã thu tiền mặt", receiptPaymentStatusLabel(effectiveReceiptPaymentStatus(collected)))
        assertEquals("Đã thu (tài xế xác nhận)", chargedLineLabel(collected))

        // False keeps the pending-collection truth even beside a stale status.
        val pending = collected.copy(cashCollected = false)
        assertEquals("CASH_PENDING_COLLECTION", effectiveReceiptPaymentStatus(pending))
        assertEquals("Chờ thu tiền mặt", receiptPaymentStatusLabel(effectiveReceiptPaymentStatus(pending)))
        assertEquals(0L, receiptChargedAmount(pending))
    }

    @Test
    fun terminalAndInFlightStatesNeverLabelMoneyAsCollected() {
        // A cancelled or match-failed ride is terminal, so its receipt is
        // reachable from Rider history, but no money changed hands. The server
        // reports NOT_CHARGED for both; the amount row must say the same thing
        // as the status row instead of claiming a collection.
        val cancelledCash = receipt("CASH").copy(state = "CANCELLED", paymentStatus = "NOT_CHARGED")
        assertEquals("NOT_CHARGED", effectiveReceiptPaymentStatus(cancelledCash))
        assertEquals(0L, receiptChargedAmount(cancelledCash))
        assertEquals("Chưa thu tiền", receiptPaymentStatusLabel(effectiveReceiptPaymentStatus(cancelledCash)))
        assertEquals("Chưa thu tiền", chargedLineLabel(cancelledCash))

        val matchFailed = receipt("CASH").copy(state = "MATCH_FAILED", paymentStatus = "NOT_CHARGED")
        assertEquals("Chưa thu tiền", chargedLineLabel(matchFailed))

        // A card capture still awaiting confirmation is not a collection either.
        val capturePending = receipt("CARD").copy(paymentStatus = "CAPTURE_PENDING")
        assertEquals("Đang xác nhận thu tiền", chargedLineLabel(capturePending))
    }

    @Test
    fun cardCashMismatchAndLegacyTipChargeDoNotProduceCollectionAmounts() {
        val legacy = receipt("CARD")
        assertNull(receiptChargedAmount(legacy))
        val capturedFare = legacy.copy(chargedMinor = 120000L, tipStatus = TipStatus.RECORDED_NOT_COLLECTED)
        assertEquals(120000L, receiptChargedAmount(capturedFare))
        assertEquals("Tip (chưa thu)", tipLineLabel(capturedFare))
        assertEquals("UNAVAILABLE", effectiveReceiptPaymentStatus(legacy.copy(paymentStatus = "CASH_COLLECTED")))
    }

    @Test
    fun authorizedCardReceiptNeverShowsAnUncapturedAmountAsSettledZero() {
        // Producer: RiderProductEndpoints assigns "AUTHORIZED" for a completed
        // non-cash trip whose card was authorized but never captured, and it
        // reports chargedMinor = 0 for that state. That zero is "nothing
        // captured yet", not money moved, so the amount row must not print it
        // as a settled 0 beside "Đã uỷ quyền".
        val authorized = receipt("CARD").copy(paymentStatus = "AUTHORIZED", chargedMinor = 0L)
        assertEquals("AUTHORIZED", effectiveReceiptPaymentStatus(authorized))
        assertEquals("Đã uỷ quyền", receiptPaymentStatusLabel(effectiveReceiptPaymentStatus(authorized)))
        assertEquals("Chưa thu (đã uỷ quyền)", chargedLineLabel(authorized))
        assertNull(receiptChargedAmount(authorized))
    }

    @Test
    fun capturePendingCardReceiptNeverShowsAnUncapturedAmountAsSettledZero() {
        // Same producer, "CAPTURE_PENDING": a capture is in flight, so the
        // amount is not settled either.
        val pending = receipt("CARD").copy(paymentStatus = "CAPTURE_PENDING", chargedMinor = 0L)
        assertEquals("Đang xác nhận thu tiền", chargedLineLabel(pending))
        assertNull(receiptChargedAmount(pending))
    }

    @Test
    fun reviewRequiredReceiptStatesTheOpenOutcomeWithoutClaimingCollection() {
        // RiderProductEndpoints assigns "REQUIRES_REVIEW" when the payment saga
        // exhausted its bounded capture policy. The outcome is unresolved, so
        // the row must not claim a collection and must not print a settled 0.
        val review = receipt("CARD").copy(paymentStatus = "REQUIRES_REVIEW", chargedMinor = 0L)
        assertEquals("REQUIRES_REVIEW", effectiveReceiptPaymentStatus(review))
        assertEquals("Chưa xác định (đang đối soát)", chargedLineLabel(review))
        assertNull(receiptChargedAmount(review))
        assertTrue(!chargedLineLabel(review).contains("Đã thu"))
    }

    @Test
    fun unrecognizedStatusFallbackNamesTheAmountWithoutClaimingAnything() {
        // Pin the fallback branch itself. DriverTripEndpoints.SnapshotAsync can
        // emit "PENDING" (saga.CurrentStep == "PAYMENT_AUTH_PENDING"), which no
        // other branch enumerates: the row must name the amount generically and
        // must never claim a collection.
        val unknown = receipt("CARD").copy(paymentStatus = "PENDING", chargedMinor = 0L)
        assertEquals("PENDING", effectiveReceiptPaymentStatus(unknown))
        assertEquals("Số tiền", chargedLineLabel(unknown))
        assertEquals(0L, receiptChargedAmount(unknown))
        assertTrue(!chargedLineLabel(unknown).contains("Đã thu"))
        assertTrue(!chargedLineLabel(unknown).contains("Chưa thu"))
    }

    @Test
    fun legacyPriceVersionStillProducesTheExplanatoryNote() {
        // Proves receiptLegacyPriceNote is live code, not a dead branch: the
        // server delivers priceVersion under fare.pricing (see
        // ReceiptPricingFieldMappingTest in :data) and this is what renders.
        val legacy = receipt("CASH").copy(priceVersion = "p0-v1-car")
        assertEquals(
            "Chuyến dùng bảng giá cũ (p0-v1-car). Hoa hồng và thuế chưa được tách riêng.",
            receiptLegacyPriceNote(legacy)
        )
        assertNull(receiptLegacyPriceNote(receipt("CASH").copy(priceVersion = "p1-v1")))
        assertNull(receiptLegacyPriceNote(receipt("CASH").copy(priceVersion = null)))
    }

    @Test
    fun cashReviewRequiredKeepsPendingCollectionAndAddsTheReviewState() {
        // (a) CASH + saga REQUIRES_REVIEW + no attestation. The money state must
        // stay pending-collection; the review rides beside it.
        val pendingReview = receipt("CASH").copy(paymentReviewRequired = true)
        assertEquals("CASH_PENDING_COLLECTION", effectiveReceiptPaymentStatus(pendingReview))
        assertEquals("Chờ thu tiền mặt", receiptPaymentStatusLabel(effectiveReceiptPaymentStatus(pendingReview)))
        assertEquals("Chưa thu (chờ tài xế xác nhận)", chargedLineLabel(pendingReview))
        assertEquals(0L, receiptChargedAmount(pendingReview))
        assertTrue(showsPaymentReviewNotice(pendingReview.paymentReviewRequired))
    }

    @Test
    fun attestedCashWithReviewRequiredKeepsTheCollectedState() {
        // (b) CASH + review + durable attestation: collection stays collected.
        val attestedReview = receipt("CASH").copy(
            paymentStatus = "CASH_COLLECTED",
            cashCollection = CashCollectionRecord(
                "trip", 120000L, "VND", "2026-12-01T12:00:00Z", "driver"
            ),
            paymentReviewRequired = true
        )
        assertEquals("CASH_COLLECTED", effectiveReceiptPaymentStatus(attestedReview))
        assertEquals("Đã thu (tài xế xác nhận)", chargedLineLabel(attestedReview))
        assertEquals(120000L, receiptChargedAmount(attestedReview))
        assertEquals("Đã thu tiền mặt", receiptPaymentStatusLabel("CASH_COLLECTED"))
        assertTrue(showsPaymentReviewNotice(attestedReview.paymentReviewRequired))
    }

    @Test
    fun plainCompletedCashTripCarriesNoReviewState() {
        // (c) ordinary completed cash trip: nothing extra is rendered.
        val plain = receipt("CASH")
        assertFalse(plain.paymentReviewRequired)
        assertFalse(showsPaymentReviewNotice(plain.paymentReviewRequired))
        assertEquals("CASH_PENDING_COLLECTION", effectiveReceiptPaymentStatus(plain))
    }

    @Test
    fun nonCashReceiptIsUnaffectedAndReportsAReviewTruthfully() {
        // (d) non-CASH money truth is untouched by the new field.
        val card = receipt("CARD")
        assertFalse(card.paymentReviewRequired)
        assertFalse(showsPaymentReviewNotice(card.paymentReviewRequired))
        assertEquals("CAPTURED", effectiveReceiptPaymentStatus(card))

        // A review status still maps to Vietnamese copy, never the raw token.
        assertEquals("Cần xem xét thanh toán", receiptPaymentStatusLabel("REQUIRES_REVIEW"))
        assertFalse(receiptPaymentStatusLabel("REQUIRES_REVIEW") == "REQUIRES_REVIEW")
        val cardReview = card.copy(
            paymentStatus = "REQUIRES_REVIEW",
            chargedMinor = 0L,
            paymentReviewRequired = true
        )
        assertEquals("REQUIRES_REVIEW", effectiveReceiptPaymentStatus(cardReview))
        assertTrue(showsPaymentReviewNotice(cardReview.paymentReviewRequired))
        assertNull(receiptChargedAmount(cardReview))
    }

    @Test
    fun `driver-side figures render exactly once outside the reconciling chain`() {
        // The chain's identity is gross − promo − membership + minFare =
        // fareMinor. Commission and net are not terms of it, so they must not
        // appear there; they belong to the transparency block only.
        val disclosed = receipt("CARD").copy(
            priceVersion = "p1-v1",
            commissionMinor = 24_000L,
            driverNetMinor = 86_000L
        )
        val chainLabels = receiptBreakdownLines(disclosed).map { it.label }

        // Everything a p1-v1 receipt can render, chain plus transparency block.
        val rendered = chainLabels + listOfNotNull(
            disclosed.commissionMinor?.let { ReceiptCommissionNotChargeLabel },
            disclosed.driverNetMinor?.let { ReceiptDriverNetNotChargeLabel }
        )
        assertEquals(1, rendered.count { it.contains("hoa hồng", ignoreCase = true) })
        assertEquals(1, rendered.count { it.contains("thực nhận", ignoreCase = true) })
        // The retired duplicate rows are gone from the chain entirely.
        assertFalse(chainLabels.any { it.contains("(thông tin)") })
        assertFalse(chainLabels.any { it.contains("sau thuế và hoa hồng") })
    }

    @Test
    fun `legacy receipt renders no commission row and no driver-net row`() {
        // A p0-v1 payload carries commission/net fields but never captured a
        // breakdown: both rows must be absent, never a fabricated zero.
        val legacy = receipt("CARD").copy(
            priceVersion = "p0-v1-car",
            commissionMinor = 24_000L,
            driverNetMinor = 86_000L
        )
        val labels = receiptBreakdownLines(legacy).map { it.label }
        assertFalse(labels.any { it.contains("hoa hồng", ignoreCase = true) })
        assertFalse(labels.any { it.contains("thực nhận", ignoreCase = true) })
        // The transparency block is gated by the same legacy check, so its two
        // rows cannot render here either.
        assertTrue(isLegacyFareVersion(legacy.priceVersion))
        assertFalse(!isLegacyFareVersion(legacy.priceVersion))
    }

    @Test
    fun `driver-side labels say they are not the amount the rider paid`() {
        listOf(ReceiptCommissionNotChargeLabel, ReceiptDriverNetNotChargeLabel).forEach { label ->
            assertTrue(label.contains("không phải số bạn trả"))
        }
        // Neither is a rider-charge row, and neither leaks into the chain.
        val chainLabels = receiptBreakdownLines(receipt("CARD")).map { it.label }
        assertTrue(chainLabels.contains("Cước phí"))
        assertFalse(chainLabels.contains(ReceiptCommissionNotChargeLabel))
        assertFalse(chainLabels.contains(ReceiptDriverNetNotChargeLabel))
    }

    @Test
    fun onlinePaidReceiptUsesOnlineLabelsAndPrecedenceOverCash() {
        val paid = receipt("CASH").copy(
            paymentStatus = "ONLINE_PAID",
            onlinePaid = true,
            onlinePaidAt = "2026-12-08T12:00:00Z",
            cashCollected = true,
            cashCollectedAt = "2026-12-08T11:59:00Z"
        )
        assertTrue(isOnlinePaid(paid))
        assertEquals("ONLINE_PAID", effectiveReceiptPaymentStatus(paid))
        assertEquals("Đã thanh toán online", receiptPaymentStatusLabel("ONLINE_PAID"))
        assertEquals("Đã thanh toán online", chargedLineLabel(paid))
        assertEquals("Trực tuyến (Sandbox)", receiptPaymentMethodLabel(paid))
        // The receipt helper's charged amount is reported; the tip does not
        // turn the settled online charge into an uncollected zero.
        assertEquals(130000L, receiptChargedAmount(paid))

        // The flag alone is enough: a stale CASH_COLLECTED status never wins.
        val flagOnly = paid.copy(paymentStatus = "CASH_COLLECTED")
        assertEquals("ONLINE_PAID", effectiveReceiptPaymentStatus(flagOnly))
        assertEquals("Trực tuyến (Sandbox)", receiptPaymentMethodLabel(flagOnly))

        // Absent online truth keeps the existing cash vocabulary.
        val cash = paid.copy(onlinePaid = false, paymentStatus = "CASH_COLLECTED")
        assertEquals("CASH_COLLECTED", effectiveReceiptPaymentStatus(cash))
        assertEquals("Tiền mặt", receiptPaymentMethodLabel(cash))
        assertEquals("Đã thu tiền mặt", receiptPaymentStatusLabel(effectiveReceiptPaymentStatus(cash)))
    }

    private fun receipt(method: String) = RideReceipt(
        tripId = "trip",
        state = "COMPLETED",
        serviceTier = "CAR",
        paymentMethod = method,
        pickup = GeoPoint(10.0, 106.0),
        dropoff = GeoPoint(10.1, 106.1),
        distanceKm = 12.0,
        fareMinor = 120000L,
        tipMinor = 10000L,
        discountMinor = 0L,
        totalMinor = 130000L,
        chargedMinor = 130000L,
        currency = "VND",
        paymentAuthorized = true,
        paymentStatus = "CAPTURED",
        driverId = "driver",
        requestedAt = "2026-12-01T11:30:00Z"
    )

}
