package dev.ridehailing.mobile.presentation.navigation

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class NavRoutesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `argumentless routes serialize and deserialize cleanly`() {
        val loginJson = json.encodeToString(Login)
        val deserializedLogin = json.decodeFromString<Login>(loginJson)
        assertEquals(Login, deserializedLogin)

        val riderHomeJson = json.encodeToString(RiderHome)
        val deserializedRiderHome = json.decodeFromString<RiderHome>(riderHomeJson)
        assertEquals(RiderHome, deserializedRiderHome)

        val driverHomeJson = json.encodeToString(DriverHome)
        val deserializedDriverHome = json.decodeFromString<DriverHome>(driverHomeJson)
        assertEquals(DriverHome, deserializedDriverHome)

        val riderBookingJson = json.encodeToString(RiderBooking)
        val deserializedRiderBooking = json.decodeFromString<RiderBooking>(riderBookingJson)
        assertEquals(RiderBooking, deserializedRiderBooking)
    }

    @Test
    fun `routes with identity carry stable tripId only`() {
        val testTripId = "trip-789-xyz"

        val riderTrip = RiderTrip(tripId = testTripId)
        val riderTripJson = json.encodeToString(riderTrip)
        val deserializedRiderTrip = json.decodeFromString<RiderTrip>(riderTripJson)
        assertEquals(testTripId, deserializedRiderTrip.tripId)

        val riderTripComplete = RiderTripComplete(tripId = testTripId)
        val riderTripCompleteJson = json.encodeToString(riderTripComplete)
        val deserializedRiderTripComplete =
            json.decodeFromString<RiderTripComplete>(riderTripCompleteJson)
        assertEquals(testTripId, deserializedRiderTripComplete.tripId)

        val driverOffer = DriverOffer(tripId = testTripId)
        val driverOfferJson = json.encodeToString(driverOffer)
        val deserializedDriverOffer = json.decodeFromString<DriverOffer>(driverOfferJson)
        assertEquals(testTripId, deserializedDriverOffer.tripId)

        val driverTrip = DriverTrip(tripId = testTripId)
        val driverTripJson = json.encodeToString(driverTrip)
        val deserializedDriverTrip = json.decodeFromString<DriverTrip>(driverTripJson)
        assertEquals(testTripId, deserializedDriverTrip.tripId)

        val tripDetail = TripDetail(tripId = testTripId)
        val tripDetailJson = json.encodeToString(tripDetail)
        val deserializedTripDetail = json.decodeFromString<TripDetail>(tripDetailJson)
        assertEquals(testTripId, deserializedTripDetail.tripId)

        val tripChat = TripChat(tripId = testTripId)
        val tripChatJson = json.encodeToString(tripChat)
        val deserializedTripChat = json.decodeFromString<TripChat>(tripChatJson)
        assertEquals(testTripId, deserializedTripChat.tripId)
    }

    @Test
    fun `graph roots serialize cleanly`() {
        assertNotNull(json.encodeToString(AuthGraph))
        assertNotNull(json.encodeToString(RiderGraph))
        assertNotNull(json.encodeToString(DriverGraph))
    }
}
