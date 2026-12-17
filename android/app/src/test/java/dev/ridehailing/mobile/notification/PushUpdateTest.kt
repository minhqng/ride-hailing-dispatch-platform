package dev.ridehailing.mobile.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PushUpdateTest {
    private val trip = mapOf(
        "notificationId" to "1965c016-74dc-4b1c-8d7a-074333761211",
        "resourceId" to "a096299a-c4c5-4bb6-86da-ddc1360481f2",
        "eventType" to "TripChanged",
        "resourceType" to "Trip"
    )

    @Test
    fun tripUsesOnlyGenericTextAndStableNotificationId() {
        assertEquals(
            PushUpdate(trip.getValue("notificationId"), "Bạn có cập nhật chuyến đi."),
            parseUpdate(trip + ("body" to "untrusted content"))
        )
    }

    @Test
    fun paymentDoesNotAnnounceAnUnverifiedOutcome() {
        val data = trip + mapOf("eventType" to "PaymentChanged", "resourceType" to "Payment")
        assertEquals("Bạn có cập nhật thanh toán.", parseUpdate(data)?.body)
    }

    @Test
    fun rejectsIncompleteMismatchedOrMalformedSignals() {
        for (field in trip.keys) assertNull(parseUpdate(trip - field))
        assertNull(parseUpdate(trip + ("eventType" to "PaymentChanged")))
        assertNull(parseUpdate(trip + ("notificationId" to "00000000-0000-0000-0000-000000000000")))
        assertNull(parseUpdate(trip + ("resourceId" to "invalid")))
    }
}
