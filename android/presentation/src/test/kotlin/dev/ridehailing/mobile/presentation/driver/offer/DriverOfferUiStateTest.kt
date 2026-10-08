package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverOfferUiStateTest {

    @Test
    fun `loading is a DriverOfferUiState singleton`() {
        val state: DriverOfferUiState = DriverOfferUiState.Loading
        assertTrue(state is DriverOfferUiState.Loading)
    }

    @Test
    fun `offerReady preserves exact approved DriverOfferRef`() {
        val offerRef = DriverOfferRef(tripId = "trip-101")
        val state = DriverOfferUiState.OfferReady(offer = offerRef)

        assertEquals(offerRef, state.offer)
        assertEquals("trip-101", state.offer.tripId)
    }

    @Test
    fun `accepting preserves exact approved DriverOfferRef`() {
        val offerRef = DriverOfferRef(tripId = "trip-202")
        val state = DriverOfferUiState.Accepting(offer = offerRef)

        assertEquals(offerRef, state.offer)
        assertEquals("trip-202", state.offer.tripId)
    }

    @Test
    fun `rejecting preserves exact approved DriverOfferRef`() {
        val offerRef = DriverOfferRef(tripId = "trip-303")
        val state = DriverOfferUiState.Rejecting(offer = offerRef)

        assertEquals(offerRef, state.offer)
        assertEquals("trip-303", state.offer.tripId)
    }

    @Test
    fun `expiredConflict uses approved default message`() {
        val state = DriverOfferUiState.ExpiredConflict()

        assertEquals("This offer has expired or is no longer available.", state.message)
    }

    @Test
    fun `expiredConflict accepts explicit custom message`() {
        val customMessage = "Another driver has accepted this ride."
        val state = DriverOfferUiState.ExpiredConflict(message = customMessage)

        assertEquals(customMessage, state.message)
    }

    @Test
    fun `noCurrentOffer is distinct from loading and error`() {
        val noOffer: DriverOfferUiState = DriverOfferUiState.NoCurrentOffer
        val loading: DriverOfferUiState = DriverOfferUiState.Loading

        assertNotEquals(noOffer, loading)
        assertTrue(noOffer is DriverOfferUiState.NoCurrentOffer)
    }

    @Test
    fun `refreshing supports null previousOffer`() {
        val state = DriverOfferUiState.Refreshing()

        assertNull(state.previousOffer)
    }

    @Test
    fun `refreshing preserves non-null previous DriverOfferRef`() {
        val priorOffer = DriverOfferRef(tripId = "trip-404")
        val state = DriverOfferUiState.Refreshing(previousOffer = priorOffer)

        assertEquals(priorOffer, state.previousOffer)
        assertEquals("trip-404", state.previousOffer?.tripId)
    }

    @Test
    fun `error preserves message and default canRetry follows convention`() {
        val state = DriverOfferUiState.Error(message = "Service unavailable")

        assertEquals("Service unavailable", state.message)
        assertTrue(state.canRetry)
    }

    @Test
    fun `error supports canRetry false`() {
        val state = DriverOfferUiState.Error(message = "Terminal failure", canRetry = false)

        assertEquals("Terminal failure", state.message)
        assertFalse(state.canRetry)
    }

    @Test
    fun `structural equality behaves correctly for payload states`() {
        val offerA = DriverOfferRef(tripId = "trip-505")
        val offerB = DriverOfferRef(tripId = "trip-505")
        val offerC = DriverOfferRef(tripId = "trip-606")

        val stateA = DriverOfferUiState.OfferReady(offer = offerA)
        val stateB = DriverOfferUiState.OfferReady(offer = offerB)
        val stateC = DriverOfferUiState.OfferReady(offer = offerC)

        assertEquals(stateA, stateB)
        assertNotEquals(stateA, stateC)
    }

    @Test
    fun `exhaustive when covers all eight canonical variants without else branch`() {
        val testOffer = DriverOfferRef(tripId = "trip-707")
        val states: List<DriverOfferUiState> = listOf(
            DriverOfferUiState.Loading,
            DriverOfferUiState.OfferReady(offer = testOffer),
            DriverOfferUiState.Accepting(offer = testOffer),
            DriverOfferUiState.Rejecting(offer = testOffer),
            DriverOfferUiState.ExpiredConflict(),
            DriverOfferUiState.NoCurrentOffer,
            DriverOfferUiState.Refreshing(),
            DriverOfferUiState.Error(message = "Query failed")
        )

        val classifications = states.map { state ->
            when (state) {
                is DriverOfferUiState.Loading -> "LOADING"
                is DriverOfferUiState.OfferReady -> "OFFER_READY"
                is DriverOfferUiState.Accepting -> "ACCEPTING"
                is DriverOfferUiState.Rejecting -> "REJECTING"
                is DriverOfferUiState.ExpiredConflict -> "EXPIRED_CONFLICT"
                is DriverOfferUiState.NoCurrentOffer -> "NO_CURRENT_OFFER"
                is DriverOfferUiState.Refreshing -> "REFRESHING"
                is DriverOfferUiState.Error -> "ERROR"
            }
        }

        assertEquals(
            listOf(
                "LOADING",
                "OFFER_READY",
                "ACCEPTING",
                "REJECTING",
                "EXPIRED_CONFLICT",
                "NO_CURRENT_OFFER",
                "REFRESHING",
                "ERROR"
            ),
            classifications
        )
    }
}
