package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Domain-level contract tests for W10 Trip Lifecycle (docs/01 §4.6, §6.11, §6.12, RHI-022, RHI-023).
 */
class TripLifecycleDomainTest {

    private val pickup = GeoPoint(10.772, 106.698)
    private val dropoff = GeoPoint(10.818, 106.652)

    private fun sampleTrip(
        state: String,
        isPaymentAuthorized: Boolean = true,
        assignedDriverId: String? = "driver-1",
        reservationId: String? = "res-1"
    ) = TripSnapshot(
        tripId = "trip-w10-1",
        state = state,
        statusVersion = 5L,
        pickup = pickup,
        dropoff = dropoff,
        fareAmountMinor = 150000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = assignedDriverId,
        reservationId = reservationId,
        isPaymentAuthorized = isPaymentAuthorized,
        createdAt = "2026-10-25T10:00:00Z",
        lastUpdatedAt = "2026-10-25T10:05:00Z"
    )

    private class DefaultTripRepo : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())
    }

    @Test
    fun `TripRepository default startTrip and completeTrip fail gracefully`() = runTest {
        val repo = DefaultTripRepo()
        val startResult = repo.startTrip(
            tripId = "trip-1",
            expectedVersion = 1L,
            driverId = "driver-1",
            reservationId = "res-1"
        )
        assertTrue(startResult.isFailure)
        assertTrue(startResult.exceptionOrNull() is UnsupportedOperationException)

        val completeResult = repo.completeTrip(
            tripId = "trip-1",
            expectedVersion = 2L,
            driverId = "driver-1",
            reservationId = "res-1"
        )
        assertTrue(completeResult.isFailure)
        assertTrue(completeResult.exceptionOrNull() is UnsupportedOperationException)
    }

    @Test
    fun `PickupVerificationState contract models unverified, verifying, verified and failed`() {
        val unverified: PickupVerificationState = PickupVerificationState.Unverified
        val verifying: PickupVerificationState = PickupVerificationState.Verifying
        val verified: PickupVerificationState = PickupVerificationState.Verified(
            challengeId = "challenge-123",
            verifiedAt = "2026-10-25T10:05:00Z"
        )
        val failed: PickupVerificationState = PickupVerificationState.Failed("Invalid PIN")

        assertFalse(unverified.isVerified)
        assertFalse(verifying.isVerified)
        assertTrue(verified.isVerified)
        assertFalse(failed.isVerified)

        assertEquals("challenge-123", (verified as PickupVerificationState.Verified).challengeId)
        assertEquals("Invalid PIN", (failed as PickupVerificationState.Failed).reason)
    }

    @Test
    fun `PaymentReceiptState models terminal capture states truthfully`() {
        val authorized = PaymentReceiptState.Authorized
        val captured = PaymentReceiptState.Captured(operationKey = "op-1", capturedAt = "2026-10-25T10:30:00Z")
        val pendingReview = PaymentReceiptState.PendingReview(operationKey = "op-1", reason = "Capture confirmation delayed")
        val failed = PaymentReceiptState.Failed(operationKey = "op-1", error = "Payment provider declined")

        assertEquals("AUTHORIZED", authorized.canonicalName)
        assertEquals("CAPTURED", captured.canonicalName)
        assertEquals("PENDING_REVIEW", pendingReview.canonicalName)
        assertEquals("FAILED", failed.canonicalName)

        // Physical ride completion is terminal regardless of pending or failed payment capture (RHI-023)
        assertTrue(captured.isSettled)
        assertFalse(pendingReview.isSettled)
        assertFalse(failed.isSettled)
    }

    @Test
    fun `StartTrip preconditions guard requires ready to start, payment authorization and verified pickup`() {
        val readyTrip = sampleTrip(state = "READY_TO_START", isPaymentAuthorized = true)
        val notAuthorizedTrip = sampleTrip(state = "READY_TO_START", isPaymentAuthorized = false)
        val acceptedTrip = sampleTrip(state = "DRIVER_ACCEPTED", isPaymentAuthorized = true)

        val verifiedChallenge = PickupVerificationState.Verified("ch-1", "2026-10-25T10:05:00Z")
        val unverifiedChallenge = PickupVerificationState.Unverified

        // All prerequisites met
        assertTrue(
            TripStartGuard.canStart(
                trip = readyTrip,
                driverId = "driver-1",
                reservationId = "res-1",
                pickupVerificationState = verifiedChallenge
            )
        )

        // Trip state not READY_TO_START
        assertFalse(
            TripStartGuard.canStart(
                trip = acceptedTrip,
                driverId = "driver-1",
                reservationId = "res-1",
                pickupVerificationState = verifiedChallenge
            )
        )

        // Payment not authorized
        assertFalse(
            TripStartGuard.canStart(
                trip = notAuthorizedTrip,
                driverId = "driver-1",
                reservationId = "res-1",
                pickupVerificationState = verifiedChallenge
            )
        )

        // Pickup challenge not verified (RHI-022)
        assertFalse(
            TripStartGuard.canStart(
                trip = readyTrip,
                driverId = "driver-1",
                reservationId = "res-1",
                pickupVerificationState = unverifiedChallenge
            )
        )

        // Mismatched driver identity
        assertFalse(
            TripStartGuard.canStart(
                trip = readyTrip,
                driverId = "wrong-driver",
                reservationId = "res-1",
                pickupVerificationState = verifiedChallenge
            )
        )

        // Mismatched reservation identity
        assertFalse(
            TripStartGuard.canStart(
                trip = readyTrip,
                driverId = "driver-1",
                reservationId = "wrong-res",
                pickupVerificationState = verifiedChallenge
            )
        )
    }
}

