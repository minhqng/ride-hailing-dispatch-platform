package dev.ridehailing.mobile.presentation.platform.notification

import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-W08-11 compatibility characterization against C-W11's proposed payload.
 *
 * These tests use the observed C-shaped data keys and D-form UUIDs. They do not
 * treat C-W11 as deployed, approve its vocabulary, or activate production
 * routing. The production contract remains empty.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationProposedPayloadCompatibilityTest {

    private val tripId = UUID.fromString("3f2f7b1a-9c4d-4e7b-8a21-6d5c0e9f1234").toString()
    private val tripNotificationId =
        UUID.fromString("b7e4c2d1-5a6f-4c3b-9d8e-1f2a3b4c5d6e").toString()
    private val paymentId = UUID.fromString("d9c8b7a6-5e4f-4a3b-8c2d-1e0f9a8b7c6d").toString()
    private val paymentNotificationId =
        UUID.fromString("e1f2a3b4-c5d6-4e7f-8a9b-0c1d2e3f4a5b").toString()

    private fun accepted(data: Map<String, String>): NotificationRoutingHint {
        val result = NotificationRoutingPayloadParser.parse(data)
        assertTrue("Expected accepted payload, got $result", result is NotificationRoutingParseResult.Accepted)
        return (result as NotificationRoutingParseResult.Accepted).hint
    }

    private fun cTripPayload(extras: Map<String, String> = emptyMap()): Map<String, String> = buildMap {
        put("notificationId", tripNotificationId)
        put("resourceType", "Trip")
        put("resourceId", tripId)
        put("eventType", "TripChanged")
        putAll(extras)
    }

    private fun cPaymentPayload(): Map<String, String> = buildMap {
        put("notificationId", paymentNotificationId)
        put("resourceType", "Payment")
        put("resourceId", paymentId)
        put("eventType", "PaymentChanged")
    }

    @Test
    fun `C-shaped Trip payload uses only the four documented routing fields`() {
        val hint = accepted(cTripPayload())

        assertEquals(
            NotificationRoutingHint(
                eventType = "TripChanged",
                resourceType = "Trip",
                resourceId = tripId,
                notificationId = tripNotificationId
            ),
            hint
        )
        assertFalse(hint.toString().contains("paymentSuccess"))
        assertFalse(hint.toString().contains("COMPLETED"))
    }

    @Test
    fun `C-shaped broker and business extras cannot enter the routing hint`() {
        val extras = mapOf(
            "accountId" to "private-account-must-not-route",
            "paymentSuccess" to "true",
            "pickupPin" to "4821",
            "assignedDriverId" to "private-driver-must-not-route",
            "tripState" to "COMPLETED"
        )
        val clean = accepted(cTripPayload())
        val withExtras = accepted(cTripPayload(extras))

        assertEquals(clean, withExtras)
        for (value in extras.values) {
            assertFalse("raw extra leaked: $value", withExtras.toString().contains(value))
        }
    }

    @Test
    fun `C-shaped Payment signal is inert under the empty production contract`() = runTest {
        val hint = accepted(cPaymentPayload())
        assertEquals("Payment", hint.resourceType)
        assertEquals("PaymentChanged", hint.eventType)
        assertEquals(paymentId, hint.resourceId)
        assertEquals(paymentNotificationId, hint.notificationId)

        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val decision = NotificationRouteCoordinator(
            sessionProvider = sessions,
            tripRepository = repo
        ).resolve(cPaymentPayload())

        assertEquals(
            NotificationRouteDecision.Ignored(NotificationRouteIgnoredReason.UNSUPPORTED_SIGNAL),
            decision
        )
        assertFalse(decision is NotificationRouteDecision.Navigate)
        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(0, repo.activeCalls)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `C-shaped Trip signal is ignored under the empty production contract before repository access`() = runTest {
        val contract = NotificationRoutingContract()
        assertTrue(contract.riderTripEventTypes.isEmpty())
        assertTrue(contract.riderTripResourceTypes.isEmpty())

        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val decision = NotificationRouteCoordinator(
            sessionProvider = sessions,
            tripRepository = repo,
            contract = contract
        ).resolve(cTripPayload())

        assertEquals(
            NotificationRouteDecision.Ignored(NotificationRouteIgnoredReason.UNSUPPORTED_SIGNAL),
            decision
        )
        assertFalse(decision is NotificationRouteDecision.Navigate)
        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(0, repo.activeCalls)
        assertEquals(0, repo.commandCalls)
    }
}
