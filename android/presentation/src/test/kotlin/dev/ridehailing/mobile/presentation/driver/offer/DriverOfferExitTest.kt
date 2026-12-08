package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptAttempt
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Action-policy proofs for the Driver Offer detail surface: Reject/Expire are
 * hidden as soon as the offer is accepted, and an accepted offer exposes a
 * single Open-trip action instead.
 */
class DriverOfferExitTest {

    private val session = DriverAcceptSession(
        "driver",
        UUID.randomUUID().toString(),
        1,
        1
    )
    private val context = DriverAcceptContext(
        tripId = UUID.randomUUID().toString(),
        reservationId = UUID.randomUUID().toString(),
        matchingRound = 2,
        driverVersion = 6,
        correlationId = "flow",
        session = session
    )
    private val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
    private val acknowledged = DriverAcceptUiState.Outcome(
        DriverAcceptResult.Acknowledged(attempt, version = 7, replay = false)
    )
    private val confirmed = DriverAcceptUiState.Outcome(DriverAcceptResult.Confirmed(attempt))

    @Test
    fun `back control is described as returning to the dashboard`() {
        assertEquals("Quay lại Bảng điều khiển", DriverOfferExit.BACK_DESCRIPTION)
    }

    @Test
    fun `reject and expire stay visible only while the offer is still a decision`() {
        assertTrue(DriverOfferExit.showsDecisionActions(DriverAcceptUiState.Unavailable))
        assertTrue(DriverOfferExit.showsDecisionActions(DriverAcceptUiState.Ready(context)))
        assertTrue(
            DriverOfferExit.showsDecisionActions(
                DriverAcceptUiState.Outcome(DriverAcceptResult.Unknown(attempt))
            )
        )
        assertTrue(
            DriverOfferExit.showsDecisionActions(
                DriverAcceptUiState.Outcome(DriverAcceptResult.ContextUnavailable)
            )
        )

        // Accept owns the offer while the command is in flight or the outcome
        // is being checked, and acceptance is terminal for both decisions.
        assertFalse(DriverOfferExit.showsDecisionActions(DriverAcceptUiState.Submitting))
        assertFalse(DriverOfferExit.showsDecisionActions(DriverAcceptUiState.Checking))
        assertFalse(DriverOfferExit.showsDecisionActions(acknowledged))
        assertFalse(DriverOfferExit.showsDecisionActions(confirmed))
        assertTrue(DriverOfferExit.isAccepted(acknowledged))
        assertTrue(DriverOfferExit.isAccepted(confirmed))
        assertFalse(
            DriverOfferExit.isAccepted(
                DriverAcceptUiState.Outcome(DriverAcceptResult.Unknown(attempt))
            )
        )
    }

    @Test
    fun `accepted outcome exposes exactly the single open-trip action`() {
        assertEquals("Mở chuyến", DriverOfferExit.openTripLabel(acknowledged))
        assertEquals("Đang mở chuyến…", DriverOfferExit.openTripLabel(confirmed))
        assertEquals("Mở chuyến", DriverOfferExit.OPEN_TRIP_LABEL)
        assertEquals("Đang mở chuyến…", DriverOfferExit.OPENING_TRIP_LABEL)

        assertNull(DriverOfferExit.openTripLabel(DriverAcceptUiState.Ready(context)))
        assertNull(DriverOfferExit.openTripLabel(DriverAcceptUiState.Submitting))
        assertNull(DriverOfferExit.openTripLabel(DriverAcceptUiState.Checking))
        assertNull(
            DriverOfferExit.openTripLabel(
                DriverAcceptUiState.Outcome(DriverAcceptResult.Unknown(attempt))
            )
        )
    }
}
