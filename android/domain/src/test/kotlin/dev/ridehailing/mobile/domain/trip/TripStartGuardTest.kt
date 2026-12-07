package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Isolated unit tests for [TripStartGuard] (RHI-022, docs/01 §6.11, D-W10-03).
 * Verifies strict precondition gates on startTrip without any Android framework dependencies.
 */
class TripStartGuardTest {

    private val validSnapshot = TripSnapshot(
        tripId = "trip-start-test",
        statusVersion = 10L,
        state = "READY_TO_START",
        matchingRound = 1,
        assignedDriverId = "driver-test",
        reservationId = "res-test",
        isPaymentAuthorized = true,
        fareAmountMinor = 50000L,
        fareCurrency = "VND",
        pickup = GeoPoint(10.762622, 106.660172),
        dropoff = GeoPoint(10.776889, 106.700806),
        createdAt = "2026-10-25T10:00:00Z",
        lastUpdatedAt = "2026-10-25T10:05:00Z"
    )

    @Test
    fun canStart_returnsTrueOnlyWhenAllPreconditionsSatisfied() {
        val result = TripStartGuard.canStart(
            trip = validSnapshot,
            driverId = "driver-test",
            reservationId = "res-test",
            pickupVerificationState = PickupVerificationState.Verified("pin-1234", "2026-10-25T10:05:00Z")
        )
        assertTrue(result)
    }

    @Test
    fun canStart_returnsFalseWhenUnverifiedPickup() {
        val result = TripStartGuard.canStart(
            trip = validSnapshot,
            driverId = "driver-test",
            reservationId = "res-test",
            pickupVerificationState = PickupVerificationState.Unverified
        )
        assertFalse(result)
    }

    @Test
    fun canStart_returnsFalseWhenPaymentUnauthorized() {
        val unauthorized = validSnapshot.copy(isPaymentAuthorized = false)
        val result = TripStartGuard.canStart(
            trip = unauthorized,
            driverId = "driver-test",
            reservationId = "res-test",
            pickupVerificationState = PickupVerificationState.Verified("pin-1234", "2026-10-25T10:05:00Z")
        )
        assertFalse(result)
    }

    @Test
    fun canStart_returnsFalseWhenDriverMismatched() {
        val result = TripStartGuard.canStart(
            trip = validSnapshot,
            driverId = "different-driver",
            reservationId = "res-test",
            pickupVerificationState = PickupVerificationState.Verified("pin-1234", "2026-10-25T10:05:00Z")
        )
        assertFalse(result)
    }

    @Test
    fun canStart_returnsFalseWhenReservationMismatched() {
        val result = TripStartGuard.canStart(
            trip = validSnapshot,
            driverId = "driver-test",
            reservationId = "different-res",
            pickupVerificationState = PickupVerificationState.Verified("pin-1234", "2026-10-25T10:05:00Z")
        )
        assertFalse(result)
    }

    @Test
    fun canStart_returnsFalseWhenStateNotReadyToStart() {
        val driverAccepted = validSnapshot.copy(state = "DRIVER_ACCEPTED")
        val result = TripStartGuard.canStart(
            trip = driverAccepted,
            driverId = "driver-test",
            reservationId = "res-test",
            pickupVerificationState = PickupVerificationState.Verified("pin-1234", "2026-10-25T10:05:00Z")
        )
        assertFalse(result)
    }

    @Test
    fun canStart_returnsFalseWhenPickupVerificationFailed() {
        val result = TripStartGuard.canStart(
            trip = validSnapshot,
            driverId = "driver-test",
            reservationId = "res-test",
            pickupVerificationState = PickupVerificationState.Failed("Incorrect challenge PIN")
        )
        assertFalse(result)
    }

    @Test
    fun canStart_returnsFalseWhenPickupVerificationVerifying() {
        val result = TripStartGuard.canStart(
            trip = validSnapshot,
            driverId = "driver-test",
            reservationId = "res-test",
            pickupVerificationState = PickupVerificationState.Verifying
        )
        assertFalse(result)
    }

    @Test
    fun canStart_returnsFalseForExpiredRevokedOrRefreshingChallenge() {
        val states = listOf(
            PickupVerificationState.Expired,
            PickupVerificationState.Revoked,
            PickupVerificationState.Refreshing
        )
        for (state in states) {
            assertFalse(
                "Start must fail closed for $state",
                TripStartGuard.canStart(
                    trip = validSnapshot,
                    driverId = "driver-test",
                    reservationId = "res-test",
                    pickupVerificationState = state
                )
            )
        }
    }


    // docs/07 §3.4: start is legal from READY_TO_START "hoặc DRIVER_ARRIVED đã
    // payment-authorized". A late Arrive after the payment saga lands the trip
    // on DRIVER_ARRIVED, so the guard must not be stricter than the server.
    @Test
    fun canStart_acceptsPaymentAuthorizedDriverArrived() {
        val arrived = validSnapshot.copy(state = "DRIVER_ARRIVED", isPaymentAuthorized = true)
        assertTrue(
            TripStartGuard.canStart(
                trip = arrived,
                driverId = "driver-test",
                reservationId = "res-test",
                pickupVerificationState = PickupVerificationState.Verified("pin-1234", "2026-10-25T10:05:00Z")
            )
        )
    }

    @Test
    fun canStart_rejectsDriverArrivedWithoutPaymentAuthorization() {
        val arrived = validSnapshot.copy(state = "DRIVER_ARRIVED", isPaymentAuthorized = false)
        assertFalse(
            TripStartGuard.canStart(
                trip = arrived,
                driverId = "driver-test",
                reservationId = "res-test",
                pickupVerificationState = PickupVerificationState.Verified("pin-1234", "2026-10-25T10:05:00Z")
            )
        )
    }

    @Test
    fun canStart_stillRejectsPreStartStatesOtherThanReadyToStartOrArrived() {
        for (state in listOf("DRIVER_ACCEPTED", "MATCHING", "DRIVER_RESERVED", "IN_PROGRESS", "COMPLETED")) {
            assertFalse(
                "Start must refuse $state",
                TripStartGuard.canStart(
                    trip = validSnapshot.copy(state = state),
                    driverId = "driver-test",
                    reservationId = "res-test",
                    pickupVerificationState = PickupVerificationState.Verified("pin-1234", "2026-10-25T10:05:00Z")
                )
            )
        }
    }
}
