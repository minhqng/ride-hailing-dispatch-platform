package dev.ridehailing.mobile.presentation.rider.history

import org.junit.Assert.assertEquals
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
        assertEquals("Đã thu tiền", receiptPaymentStatusLabel("CAPTURED"))
        assertEquals("TỚI đã ghi nhận thu tiền mặt.", cashPaymentDetail("CAPTURED"))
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
}
