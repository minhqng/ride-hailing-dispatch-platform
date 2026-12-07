package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptAttempt
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Failing-first coverage for the dead discovery zone observed on device.
 *
 * Runtime fact: between 01:56:26 and 01:59:08 there were **zero**
 * `GET /driver-offers/current` requests while the app was foreground and an
 * authoritative offer existed for two consecutive rounds. Navigation Compose
 * moves Driver Home's back-stack entry to CREATED when this destination owns the
 * foreground, which cancels Home's discovery loop
 * (`AutoRefreshEffect.kt:80`, `repeatOnLifecycle(STARTED)`), and this
 * destination had no loop of its own. Zero loops.
 *
 * The repair keeps exactly one loop by making this destination hand the
 * foreground back as soon as it has nothing authoritative to show. These tests
 * pin when it must leave and — just as important — when it must not, so a live
 * offer and an unresolved command are never abandoned.
 */
class DriverOfferExitReasonTest {

    private val context = DriverAcceptContext(
        tripId = UUID.randomUUID().toString(),
        reservationId = UUID.randomUUID().toString(),
        matchingRound = 0,
        driverVersion = 2,
        correlationId = "offer-correlation",
        session = DriverAcceptSession("driver-exit", UUID.randomUUID().toString(), 1, 0)
    )
    private val observedAt = Instant.parse("2026-11-26T10:00:00Z")
    private val offer = CurrentDriverOffer(
        context,
        expiresAt = observedAt.plusSeconds(30),
        serverTime = observedAt,
        observedAt = observedAt
    )
    private val ready = DriverOfferUiState.OfferReady(DriverOfferRef(context.tripId))

    private fun reason(
        uiState: DriverOfferUiState = ready,
        acceptState: DriverAcceptUiState = DriverAcceptUiState.Ready(context),
        actionState: DriverOfferActionUiState = DriverOfferActionUiState.Available(offer)
    ) = offerExitReason(uiState, acceptState, actionState)

    @Test
    fun `a live offer the authority confirms keeps the screen`() {
        assertNull(reason())
    }

    @Test
    fun `a confirmed absence hands the foreground back so Home can discover`() {
        assertEquals(
            "no-current-offer",
            reason(uiState = DriverOfferUiState.NoCurrentOffer, acceptState = DriverAcceptUiState.Unavailable, actionState = DriverOfferActionUiState.Unavailable)
        )
    }

    @Test
    fun `a server declared expiry hands the foreground back`() {
        assertEquals(
            "offer-expired",
            reason(uiState = DriverOfferUiState.ExpiredConflict(), acceptState = DriverAcceptUiState.Unavailable, actionState = DriverOfferActionUiState.Unavailable)
        )
    }

    @Test
    fun `a failed query hands the foreground back instead of stranding the Driver`() {
        assertEquals(
            "offer-unavailable",
            reason(uiState = DriverOfferUiState.Error("boom"), acceptState = DriverAcceptUiState.Unavailable, actionState = DriverOfferActionUiState.Unavailable)
        )
    }

    @Test
    fun `a terminal reject or expiry outcome hands the foreground back`() {
        listOf(
            DriverOfferActionUiState.Rejected,
            DriverOfferActionUiState.Expired,
            DriverOfferActionUiState.AlreadyResolved,
            DriverOfferActionUiState.Stale
        ).forEach { state ->
            assertEquals(
                "state ${state::class.simpleName} must not pin a dead offer",
                "offer-terminal",
                reason(acceptState = DriverAcceptUiState.Unavailable, actionState = state)
            )
        }
    }

    @Test
    fun `a superseded offer never keeps an obsolete identity on screen`() {
        listOf(
            DriverAcceptResult.ContextUnavailable,
            DriverAcceptResult.Conflict,
            DriverAcceptResult.Rejected
        ).forEach { result ->
            assertEquals(
                "${result::class.simpleName} must return to the live round",
                "offer-superseded",
                reason(acceptState = DriverAcceptUiState.Outcome(result))
            )
        }
    }

    @Test
    fun `a confirmed acceptance returns the Driver to the dashboard`() {
        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        assertEquals(
            "accept-confirmed",
            reason(acceptState = DriverAcceptUiState.Outcome(DriverAcceptResult.Confirmed(attempt)))
        )
    }

    @Test
    fun `an unresolved or reauth outcome keeps the screen`() {
        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        listOf(
            DriverAcceptUiState.Outcome(DriverAcceptResult.Unknown(attempt)),
            DriverAcceptUiState.Outcome(DriverAcceptResult.Acknowledged(attempt, version = 3, replay = false)),
            DriverAcceptUiState.Outcome(DriverAcceptResult.SessionChanged),
            DriverAcceptUiState.Outcome(DriverAcceptResult.NoPendingOperation),
            DriverAcceptUiState.Submitting,
            DriverAcceptUiState.Checking,
            DriverAcceptUiState.Unavailable
        ).forEach { state ->
            assertNull(
                "state ${state::class.simpleName} must stay readable and actionable",
                reason(acceptState = state)
            )
        }
    }

    @Test
    fun `the server still owning an unexpired window keeps the screen`() {
        assertNull(
            reason(
                acceptState = DriverAcceptUiState.Unavailable,
                actionState = DriverOfferActionUiState.NotExpired
            )
        )
        assertNull(
            reason(
                acceptState = DriverAcceptUiState.Unavailable,
                actionState = DriverOfferActionUiState.ServerUnavailable
            )
        )
    }

    @Test
    fun `in-flight query and command states keep the screen`() {
        listOf(
            DriverOfferUiState.Loading,
            DriverOfferUiState.Refreshing(),
            DriverOfferUiState.Accepting(DriverOfferRef(context.tripId)),
            DriverOfferUiState.Rejecting(DriverOfferRef(context.tripId))
        ).forEach { state ->
            assertNull(
                "state ${state::class.simpleName} must not navigate away mid-operation",
                reason(uiState = state)
            )
        }
    }
}
