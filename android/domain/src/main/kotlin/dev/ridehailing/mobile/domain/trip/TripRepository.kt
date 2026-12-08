package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Domain port for Trip lifecycle queries and recovery (docs/04 §W3, docs/05D §7.2 D-W03-05).
 * W3 consumes read-only active trip lookup for Rider recovery; command mutations belong to W4+.
 *
 * A-W04 extends the port with the Rider CreateRide command (docs/05A §8.3 A-W04-M01):
 * failures carry [dev.ridehailing.mobile.domain.error.AppErrorException] so callers branch on
 * typed code/retryDirective/resourceId, never on message text.
 */
interface TripRepository {
    suspend fun getCurrentDriverTrip(): Result<TripSnapshot?> = getActiveTrip()
    suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> = getTripById(tripId)
    /** Version-fenced pre-start cancellation; UNKNOWN must refetch the same trip. */
    suspend fun cancelTrip(tripId: String, expectedVersion: Long): Result<TripSnapshot> =
        Result.failure(UnsupportedOperationException("Cancellation is unavailable."))

    suspend fun getActiveTrip(): Result<TripSnapshot?>

    /**
     * Reads the canonical Trip snapshot for [tripId] (GET /rides/{tripId}).
     * Rider-scoped server-side: a foreign or missing Trip reads as null, never
     * as another Rider's data. Terminal Trips remain readable for receipt/history.
     * Failures carry [dev.ridehailing.mobile.domain.error.AppErrorException].
     */
    suspend fun getTripById(tripId: String): Result<TripSnapshot?>

    /**
     * Reads the current-assignment PickupChallenge for [tripId]
     * (GET /rides/{tripId}/pickup-challenge, A-W12-M07).
     *
     * The returned clear PIN is an in-memory UI secret: implementations must
     * never persist, log or signal it. A missing/inactive/expired/revoked
     * challenge is a typed failure; the Rider screen renders it as unavailable
     * and never invents a replacement PIN.
     */
    suspend fun getPickupChallenge(tripId: String): Result<PickupChallenge> =
        Result.failure(UnsupportedOperationException("Pickup challenge is unavailable."))

    /**
     * Verifies the Rider's current Pickup PIN for [tripId] against the exact
     * current assignment (`POST /driver/rides/{tripId}/pickup/verify`, Driver auth).
     *
     * [reservationId] and [pickupChallengeId] come from the canonical Driver Trip
     * snapshot. The endpoint body carries only the challenge id and PIN; the
     * Driver identity is derived server-side from the authenticated session.
     * A successful result is the canonical Trip snapshot re-read after the
     * server recorded verification, so StartTrip can carry its challenge id.
     *
     * Failures carry [PickupVerificationException] with a typed
     * [PickupVerificationError]; default implementations keep fixture/legacy
     * repositories honest by reporting verification as unavailable.
     */
    suspend fun verifyPickup(
        tripId: String,
        reservationId: String,
        pickupChallengeId: String,
        pin: String
    ): Result<TripSnapshot> =
        Result.failure(PickupVerificationException(
            reason = PickupVerificationError.Unavailable(),
            error = PickupVerificationError.Unavailable().toAppError(tripId)
        ))

    /**
     * Reads the current assignment's real device location for [tripId]
     * (`GET /rides/{tripId}/driver-location`, Rider auth).
     *
     * A `404 DRIVER_LOCATION_UNAVAILABLE` resolves to `Result.success(null)`;
     * every other failure is typed. Callers must hide the driver marker rather
     * than substitute a demo point. The default keeps fixture/legacy
     * repositories honest by reporting "no location available".
     */
    suspend fun getDriverLocation(tripId: String): Result<DriverLocationSnapshot?> =
        Result.success(null)

    /**
     * Reads the Rider-visible Driver profile for the current assignment
     * (`GET /rides/{tripId}/driver-profile`, Rider auth).
     *
     * A `404 DRIVER_PROFILE_UNAVAILABLE` resolves to `Result.success(null)`;
     * every other failure is typed. Callers hide the profile card rather than
     * substitute a name, plate or rating. The default keeps fixture/legacy
     * repositories honest by reporting "no profile available".
     */
    suspend fun getDriverProfile(tripId: String): Result<DriverProfileSnapshot?> =
        Result.success(null)

    /**
     * Creates a Rider ride under [idempotencyKey] (opaque, caller-owned, stable per logical
     * submit). Rider identity is derived server-side from auth context; pickup/dropoff carry
     * only Rider-controlled ride intent.
     */
    suspend fun createRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String
    ): Result<TripSnapshot>

    /**
     * Commercial CreateRide extension (Trip product parity). Implementations
     * that do not override this keep the exact legacy 3-argument contract, so
     * fixture/old-backend behavior is unchanged. Null options omit the field.
     *
     * [quoteId]/[promoCode] redeem a previously fetched server price lock; the
     * backend freezes that exact quote. Both default to null so every existing
     * caller keeps the legacy re-pricing behavior.
     */
    suspend fun createRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String,
        serviceTier: String? = null,
        paymentMethod: String? = null,
        quoteId: String? = null,
        promoCode: String? = null
    ): Result<TripSnapshot> = createRide(pickup, dropoff, idempotencyKey)

    /**
     * Multi-stop CreateRide extension. [stops] is ordered and travels verbatim
     * to `POST /rides`; the default forwards to the legacy contract so existing
     * fixture/legacy implementations stay valid and never invent a stop.
     */
    suspend fun createRideWithStops(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String,
        stops: List<GeoPoint>,
        serviceTier: String? = null,
        paymentMethod: String? = null,
        quoteId: String? = null,
        promoCode: String? = null
    ): Result<TripSnapshot> = createRide(
        pickup = pickup,
        dropoff = dropoff,
        idempotencyKey = idempotencyKey,
        serviceTier = serviceTier,
        paymentMethod = paymentMethod,
        quoteId = quoteId,
        promoCode = promoCode
    )

    /**
     * Advances Trip from READY_TO_START to IN_PROGRESS (docs/01 §6.11, RHI-022, D-W10-03).
     * Requires valid current assignment, payment authorization, and verified pickup challenge.
     * Duplicate call with same current assignment is idempotent (RHI-006).
     */
    suspend fun startTrip(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String,
        pickupChallengeId: String? = null
    ): Result<TripSnapshot> =
        Result.failure(UnsupportedOperationException("StartTrip is unavailable."))

    /**
     * Canonical Driver arrival (POST /driver/rides/{tripId}/arrived).
     * Fixture/legacy wiring keeps the previous failure behavior.
     */
    suspend fun arriveAtPickup(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String
    ): Result<TripSnapshot> =
        Result.failure(UnsupportedOperationException("Arrival is unavailable."))

    /**
     * Advances Trip from IN_PROGRESS to COMPLETED (docs/01 §6.12, RHI-023, D-W10-06).
     * Duplicate call with same current assignment returns canonical COMPLETED.
     */
    suspend fun completeTrip(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String
    ): Result<TripSnapshot> =
        Result.failure(UnsupportedOperationException("CompleteTrip is unavailable."))

    /**
     * Driver reports unable to pick up rider (docs/01 §6.9, RHI-026..RHI-030, D-W11-03).
     * Allowed only in eligible pre-start states (DRIVER_ACCEPTED, READY_TO_START).
     * Supersedes current assignment and initiates Ride Rescue on dispatch authority.
     * Duplicate call with same current assignment is idempotent (RHI-006).
     */
    suspend fun reportUnableToPickup(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String,
        matchingRound: Int
    ): Result<TripSnapshot> =
        Result.failure(UnsupportedOperationException("ReportUnableToPickup is unavailable."))

    /**
     * Confirms that the assigned Driver collected the frozen cash fare
     * (`POST /rides/{tripId}/cash-collected`, Driver auth).
     *
     * The endpoint is idempotent per Trip: a repeat returns 200 with the
     * original immutable timestamp. Success carries the canonical Trip snapshot
     * with `cashCollected = true`, so callers update from server truth instead
     * of inventing a paid state. A backend that does not map the route keeps
     * the default failure.
     */
    suspend fun confirmCashCollected(tripId: String): Result<TripSnapshot> =
        Result.failure(UnsupportedOperationException("Cash-collected confirmation is unavailable."))

    /**
     * Starts (or replays) the internal mock PSP session for [tripId]
     * (`POST /rides/{tripId}/sandbox-payment`, Rider auth).
     *
     * The returned [SandboxPayment.checkoutUrl] is an ordinary web page; the
     * app only opens it and polls [sandboxPaymentStatus]. Failures carry
     * [SandboxPaymentException] with a typed [SandboxPaymentError] so the UI can
     * show factual Vietnamese copy for 409 SANDBOX_DISABLED /
     * PAYMENT_NOT_APPLICABLE and 404 ACTIVE_TRIP_NOT_FOUND. A backend that does
     * not map the route keeps the default failure.
     */
    suspend fun startSandboxPayment(tripId: String): Result<SandboxPayment> =
        Result.failure(UnsupportedOperationException("Sandbox payment is unavailable."))

    /**
     * Reads the current sandbox payment session for [tripId]
     * (`GET /rides/{tripId}/sandbox-payment`, Rider auth).
     *
     * A successful answer with status `NONE` means no session exists. Every
     * failure carries [SandboxPaymentException] with a typed reason; an absent
     * status is never treated as paid.
     */
    suspend fun sandboxPaymentStatus(tripId: String): Result<SandboxPayment> =
        Result.failure(UnsupportedOperationException("Sandbox payment is unavailable."))

    /**
     * Records cash collection on a completed trip for the current assignment and version.
     * Replays of the same [operationId] return the stored attestation. When provided,
     * [collectedAmountMinor] must equal the frozen fare.
     */
    suspend fun confirmCashCollection(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String,
        matchingRound: Int,
        operationId: String,
        collectedAmountMinor: Long? = null
    ): Result<CashCollectionRecord> =
        Result.failure(UnsupportedOperationException("Cash collection confirmation is unavailable."))
}
