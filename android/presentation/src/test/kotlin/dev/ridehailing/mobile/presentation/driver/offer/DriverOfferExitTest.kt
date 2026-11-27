package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptAttempt
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exit-control proofs for the Driver Offer detail surface: a back affordance is
 * always available, and a confirmed/acknowledged accept exposes the explicit
 * dashboard action promised by its outcome copy.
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

    @Test
    fun `back control is described as returning to the dashboard`() {
        assertEquals("Quay lại Bảng điều khiển", DriverOfferExit.BACK_DESCRIPTION)
        assertEquals("Về Bảng điều khiển", DriverOfferExit.HOME_ACTION_LABEL)
    }

    @Test
    fun `home action appears only for confirmed or acknowledged outcomes`() {
        assertTrue(
            DriverOfferExit.showsHomeAction(
                DriverAcceptUiState.Outcome(DriverAcceptResult.Confirmed(attempt))
            )
        )
        assertTrue(
            DriverOfferExit.showsHomeAction(
                DriverAcceptUiState.Outcome(
                    DriverAcceptResult.Acknowledged(attempt, version = 7, replay = false)
                )
            )
        )
        assertFalse(
            DriverOfferExit.showsHomeAction(
                DriverAcceptUiState.Outcome(DriverAcceptResult.Unknown(attempt))
            )
        )
        assertFalse(DriverOfferExit.showsHomeAction(DriverAcceptUiState.Ready(context)))
        assertFalse(DriverOfferExit.showsHomeAction(DriverAcceptUiState.Submitting))
        assertFalse(DriverOfferExit.showsHomeAction(DriverAcceptUiState.Unavailable))
    }
}
