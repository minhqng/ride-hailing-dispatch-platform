package dev.ridehailing.mobile.presentation.rider.booking

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The created-Trip confirmation renders the server's Trip state, so the label
 * map is part of the contract: every canonical state has one Vietnamese label,
 * and an unrecognised value is shown verbatim instead of being re-labelled as
 * something the client merely believes.
 */
class RiderCreatedTripStateLabelTest {

    @Test
    fun `canonical created-trip states map to their Vietnamese labels`() {
        val expected = mapOf(
            "MATCHING" to "Đang tìm tài xế",
            "DRIVER_RESERVED" to "Đang giữ tài xế",
            "DRIVER_ACCEPTED" to "Tài xế đã nhận chuyến",
            "DRIVER_ARRIVED" to "Tài xế đã đến",
            "READY_TO_START" to "Sẵn sàng bắt đầu",
            "IN_PROGRESS" to "Đang di chuyển",
            "COMPLETED" to "Đã hoàn thành",
            "CANCELLED" to "Đã huỷ",
            "MATCH_FAILED" to "Không tìm được tài xế"
        )

        expected.forEach { (state, label) ->
            assertEquals("label for $state", label, riderCreatedTripStateLabel(state))
        }
    }

    @Test
    fun `labels are matched without regard to server casing`() {
        assertEquals("Đang tìm tài xế", riderCreatedTripStateLabel("matching"))
        assertEquals("Đã huỷ", riderCreatedTripStateLabel("Cancelled"))
        assertEquals("Không tìm được tài xế", riderCreatedTripStateLabel("match_failed"))
    }

    @Test
    fun `an unknown state passes through verbatim`() {
        assertEquals("PENDING_OPERATOR_REVIEW", riderCreatedTripStateLabel("PENDING_OPERATOR_REVIEW"))
        assertEquals("", riderCreatedTripStateLabel(""))
    }
}
