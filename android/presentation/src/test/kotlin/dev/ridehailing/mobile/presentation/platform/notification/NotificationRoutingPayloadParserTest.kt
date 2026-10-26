package dev.ridehailing.mobile.presentation.platform.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-W08-03 behavioral tests for the untrusted notification payload boundary.
 * These tests are intentionally synchronous and deterministic.
 */
class NotificationRoutingPayloadParserTest {

    private fun accepted(data: Map<String, String>): NotificationRoutingHint {
        val result = NotificationRoutingPayloadParser.parse(data)
        assertTrue("Expected accepted payload, got $result", result is NotificationRoutingParseResult.Accepted)
        return (result as NotificationRoutingParseResult.Accepted).hint
    }

    private fun rejected(data: Map<String, String>): NotificationRoutingParseResult.Rejected {
        val result = NotificationRoutingPayloadParser.parse(data)
        assertTrue("Expected rejected payload, got $result", result is NotificationRoutingParseResult.Rejected)
        return result as NotificationRoutingParseResult.Rejected
    }

    @Test
    fun `valid payload yields bounded routing identity only`() {
        val hint = accepted(validPayload())

        assertEquals("TEST_TRIP_UPDATED", hint.eventType)
        assertEquals("TEST_TRIP", hint.resourceType)
        assertEquals("trip-1", hint.resourceId)
        assertEquals("notification-1", hint.notificationId)
    }

    @Test
    fun `optional notification id may be absent`() {
        val hint = accepted(validPayload(notificationId = null))

        assertNull(hint.notificationId)
        assertEquals("trip-1", hint.resourceId)
    }

    @Test
    fun `T1 missing required field is rejected without guessing`() {
        val cases = listOf(
            "eventType" to NotificationPayloadField.EVENT_TYPE,
            "resourceType" to NotificationPayloadField.RESOURCE_TYPE,
            "resourceId" to NotificationPayloadField.RESOURCE_ID
        )

        for ((key, field) in cases) {
            val payload = validPayload().toMutableMap().apply { remove(key) }
            val result = rejected(payload)
            assertEquals(field, result.field)
            assertEquals(NotificationPayloadRejection.MISSING, result.reason)
        }
    }

    @Test
    fun `blank required and optional fields are rejected`() {
        assertEquals(
            NotificationPayloadRejection.BLANK,
            rejected(validPayload(eventType = "   ")).reason
        )
        assertEquals(
            NotificationPayloadRejection.BLANK,
            rejected(validPayload(resourceType = "")).reason
        )
        assertEquals(
            NotificationPayloadRejection.BLANK,
            rejected(validPayload(resourceId = "\t \n")).reason
        )
        val blankNotification = rejected(validPayload(notificationId = "  "))
        assertEquals(NotificationPayloadField.NOTIFICATION_ID, blankNotification.field)
        assertEquals(NotificationPayloadRejection.BLANK, blankNotification.reason)
    }

    @Test
    fun `T2 malformed or unbounded resource id is rejected`() {
        val malformedIds = listOf(
            ".",
            "..",
            "-trip-1",
            "../trip-1",
            "trip/1",
            "trip 1",
            "trip\n1",
            "trip?state=COMPLETED",
            "trip#fragment",
            "\"trip-1\"",
            "trip-1!",
            "a".repeat(NotificationRoutingPayloadParser.MAX_FIELD_LENGTH + 1)
        )

        for (resourceId in malformedIds) {
            val result = rejected(validPayload(resourceId = resourceId))
            assertEquals("resourceId=$resourceId", NotificationPayloadField.RESOURCE_ID, result.field)
            assertEquals(
                "resourceId=$resourceId",
                NotificationPayloadRejection.MALFORMED,
                result.reason
            )
        }
    }

    @Test
    fun `maximum bounded identifier is accepted`() {
        val boundary = "a".repeat(NotificationRoutingPayloadParser.MAX_FIELD_LENGTH)

        val hint = accepted(validPayload(resourceId = boundary))

        assertEquals(boundary, hint.resourceId)
    }

    @Test
    fun `unbounded resource type and event type are rejected`() {
        val tooLong = "A".repeat(NotificationRoutingPayloadParser.MAX_FIELD_LENGTH + 1)

        assertEquals(
            NotificationPayloadField.EVENT_TYPE,
            rejected(validPayload(eventType = tooLong)).field
        )
        assertEquals(
            NotificationPayloadField.RESOURCE_TYPE,
            rejected(validPayload(resourceType = tooLong)).field
        )
    }

    @Test
    fun `T3 extra malicious fields never become routing state`() {
        val clean = accepted(validPayload())
        val withExtras = accepted(
            validPayload(
                extras = mapOf(
                    "assignedDriverId" to "attacker-driver",
                    "reservationId" to "attacker-reservation",
                    "paymentSuccess" to "true",
                    "tripState" to "COMPLETED",
                    "pickupPin" to "9999",
                    "timestamp" to "9999999999999",
                    "expiresAt" to "1970-01-01T00:00:00Z"
                )
            )
        )

        // Equality is structural: the hint has no field that can absorb extras.
        assertEquals(clean, withExtras)
        assertFalse(withExtras.toString().contains("attacker"))
        assertFalse(withExtras.toString().contains("9999"))
        assertFalse(withExtras.toString().contains("9999999999999"))
    }

    @Test
    fun `categories stay opaque and are not mapped to invented enums`() {
        val hint = accepted(
            validPayload(
                eventType = "VENDOR_NEUTRAL_EVENT",
                resourceType = "VENDOR_NEUTRAL_RESOURCE"
            )
        )

        assertEquals("VENDOR_NEUTRAL_EVENT", hint.eventType)
        assertEquals("VENDOR_NEUTRAL_RESOURCE", hint.resourceType)
    }

    @Test
    fun `rejection never echoes raw payload values`() {
        val malicious = "trip-1<script>alert(1)</script>"
        val result = rejected(validPayload(resourceId = malicious))

        assertFalse(result.toString().contains(malicious))
        assertFalse(result.toString().contains("<script>"))
    }

    @Test
    fun `notification id is bounded`() {
        val result = rejected(
            validPayload(notificationId = "n".repeat(NotificationRoutingPayloadParser.MAX_FIELD_LENGTH + 1))
        )

        assertEquals(NotificationPayloadField.NOTIFICATION_ID, result.field)
        assertEquals(NotificationPayloadRejection.MALFORMED, result.reason)
    }
}
