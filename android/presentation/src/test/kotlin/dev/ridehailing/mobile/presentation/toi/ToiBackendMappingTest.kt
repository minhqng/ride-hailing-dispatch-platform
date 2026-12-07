package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTrip
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure fixtures for the canonical TripSnapshot wire states. The demo must map
 * the real Trip authority states onto the existing five-stage UI without
 * inventing an "arrived" state.
 */
class ToiBackendMappingTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun matching_keepsSearching() {
        assertEquals(ToiTripStage.Searching, stageFor("MATCHING"))
    }

    @Test
    fun driverReserved_stillSearchingForRider() {
        assertEquals(ToiTripStage.Searching, stageFor("DRIVER_RESERVED"))
    }

    @Test
    fun driverAccepted_isDriverAssigned() {
        assertEquals(ToiTripStage.DriverAssigned, stageFor("DRIVER_ACCEPTED"))
    }

    @Test
    fun readyToStart_withoutArrivalFact_staysDriverAssigned() {
        // The payment saga reaches READY_TO_START from DRIVER_ACCEPTED while the
        // driver is still en route; only the arrivedAt fact marks pickup.
        assertEquals(ToiTripStage.DriverAssigned, stageFor("READY_TO_START"))
    }

    @Test
    fun inProgress_isInTrip() {
        assertEquals(ToiTripStage.InTrip, stageFor("IN_PROGRESS"))
    }

    @Test
    fun completed_isCompleted() {
        assertEquals(ToiTripStage.Completed, stageFor("COMPLETED"))
    }

    @Test
    fun cancelled_returnsIdle() {
        assertEquals(ToiTripStage.Idle, stageFor("CANCELLED"))
    }

    @Test
    fun matchFailed_returnsIdle() {
        assertEquals(ToiTripStage.Idle, stageFor("MATCH_FAILED"))
    }

    @Test
    fun snapshotFixture_parsesAndMaps() {
        val trip = json.decodeFromString<ToiBackendTrip>(fixture("READY_TO_START"))
        assertEquals("11111111-1111-1111-1111-111111111111", trip.tripId)
        assertEquals(42L, trip.statusVersion)
        assertEquals("22222222-2222-2222-2222-222222222222", trip.reservationId)
        assertEquals(true, trip.isPaymentAuthorized)
        // READY_TO_START is a payment/pre-start state, not proof of arrival: the
        // fixture carries no arrivedAt, so the rider stays in the assigned stage.
        assertEquals(ToiTripStage.DriverAssigned, mapBackendTripStage(trip.state, trip.arrivedAt))
    }

    @Test
    fun readyToStart_isArrivedOnlyWithTheServerArrivalFact() {
        assertEquals(
            ToiTripStage.DriverAssigned,
            mapBackendTripStage("READY_TO_START", arrivedAt = null)
        )
        assertEquals(
            ToiTripStage.ArrivedPickup,
            mapBackendTripStage("READY_TO_START", arrivedAt = "2026-12-06T11:57:22Z")
        )
    }

    @Test
    fun driverArrived_staysArrivedRegardlessOfTheTimestampProjection() {
        assertEquals(ToiTripStage.ArrivedPickup, mapBackendTripStage("DRIVER_ARRIVED", arrivedAt = null))
        assertEquals(
            ToiTripStage.ArrivedPickup,
            mapBackendTripStage("DRIVER_ARRIVED", arrivedAt = "2026-12-06T11:57:22Z")
        )
    }

    private fun stageFor(state: String): ToiTripStage {
        val trip = json.decodeFromString<ToiBackendTrip>(fixture(state))
        return mapBackendTripStage(trip.state, trip.arrivedAt)
    }

    private fun fixture(state: String): String = """
        {
          "tripId": "11111111-1111-1111-1111-111111111111",
          "state": "$state",
          "statusVersion": 42,
          "pickup": { "latitude": 21.0287, "longitude": 105.8524 },
          "dropoff": { "latitude": 21.0313, "longitude": 105.8128 },
          "fare": {
            "amountMinor": 55000,
            "currency": "VND",
            "priceVersion": "price-v1",
            "frozenAt": "2026-11-27T09:00:00Z"
          },
          "matchingRound": 1,
          "assignedDriverId": "driver-a",
          "reservationId": "22222222-2222-2222-2222-222222222222",
          "isPaymentAuthorized": true,
          "createdAt": "2026-11-27T09:00:00Z",
          "lastUpdatedAt": "2026-11-27T09:01:00Z",
          "pickupChallengeId": "33333333-3333-3333-3333-333333333333",
          "pickupVerificationState": "ACTIVE",
          "pickupPinExpiresAt": "2026-11-27T09:10:00Z"
        }
    """.trimIndent()
}
