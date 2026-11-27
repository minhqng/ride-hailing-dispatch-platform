package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupChallenge
import dev.ridehailing.mobile.domain.trip.PickupVerificationError
import dev.ridehailing.mobile.domain.trip.PickupVerificationException
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.toAppError

/**
 * Deterministic fixture adapter for [TripRepository] used during offline debug testing (D-W03-05).
 * Shaped strictly like Member A's canonical trip-snapshot fixtures.
 *
 * Rules:
 * - Forbidden in Release builds (ARCH-RH-004, docs/05D §7.2 D-W03-06).
 * - Exposes zero fixture-only methods.
 *
 * A-W04 records the last CreateRide call (key + intent) and answers with the canonical
 * matching fixture so debug booking flows exercise the same snapshot shape as production.
 */
class FixtureTripRepository(
    private var fixtureSnapshot: TripSnapshot? = createDefaultMatchingFixture()
) : TripRepository {

    data class RecordedCreateRide(
        val idempotencyKey: String,
        val pickup: GeoPoint,
        val dropoff: GeoPoint
    )

    private val _recordedCreateRides = mutableListOf<RecordedCreateRide>()
    val recordedCreateRides: List<RecordedCreateRide> = _recordedCreateRides

    private var lastSupersededDriverId: String? = null
    private var lastSupersededReservationId: String? = null
    private var fixturePinFailures = 0

    override suspend fun getActiveTrip(): Result<TripSnapshot?> {
        return Result.success(fixtureSnapshot)
    }

    override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
        val snapshot = fixtureSnapshot
        return Result.success(if (snapshot != null && snapshot.tripId == tripId) snapshot else null)
    }

    /**
     * Deterministic current-assignment fixture PIN for debug builds. The clear
     * PIN stays in memory and is only served while the fixture assignment is in
     * a pickup-verification state.
     */
    override suspend fun getPickupChallenge(tripId: String): Result<PickupChallenge> {
        val current = fixtureSnapshot
        if (current == null || current.tripId != tripId ||
            current.assignedDriverId == null || current.reservationId == null ||
            current.state !in setOf("DRIVER_RESERVED", "DRIVER_ACCEPTED", "READY_TO_START")) {
            return Result.failure(
                AppErrorException(
                    AppError.Conflict("No current pickup challenge exists for this ride.", tripId)
                )
            )
        }
        return Result.success(
            PickupChallenge(
                challengeId = current.pickupChallengeId ?: "fixture-challenge-$tripId",
                pin = FIXTURE_PIN,
                expiresAt = "2099-12-31T23:59:59Z",
                state = "ACTIVE"
            )
        )
    }

    /**
     * Deterministic debug verification. The production transport remains the
     * only authority; this fixture mirrors its success/wrong/locked outcomes so
     * the demo PIN card exercises the same ViewModel path.
     */
    override suspend fun verifyPickup(
        tripId: String,
        reservationId: String,
        pickupChallengeId: String,
        pin: String
    ): Result<TripSnapshot> {
        val current = fixtureSnapshot
        val expectedChallenge = current?.pickupChallengeId ?: "fixture-challenge-$tripId"
        if (current == null || current.tripId != tripId ||
            current.assignedDriverId == null || current.reservationId != reservationId ||
            pickupChallengeId != expectedChallenge) {
            val reason = PickupVerificationError.StaleAssignment(tripId)
            return Result.failure(
                PickupVerificationException(reason, reason.toAppError(tripId))
            )
        }
        if (pin != FIXTURE_PIN) {
            fixturePinFailures++
            if (fixturePinFailures >= FIXTURE_MAX_ATTEMPTS) {
                val reason = PickupVerificationError.Locked(FIXTURE_LOCK_SECONDS)
                fixturePinFailures = 0
                return Result.failure(
                    PickupVerificationException(reason, reason.toAppError(tripId))
                )
            }
            val remaining = FIXTURE_MAX_ATTEMPTS - fixturePinFailures
            val reason = PickupVerificationError.InvalidPin(remaining)
            return Result.failure(
                PickupVerificationException(reason, reason.toAppError(tripId))
            )
        }
        fixturePinFailures = 0
        val updated = current.copy(
            pickupChallengeId = pickupChallengeId,
            pickupVerificationState = "VERIFIED"
        )
        fixtureSnapshot = updated
        return Result.success(updated)
    }

    override suspend fun createRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String
    ): Result<TripSnapshot> {
        _recordedCreateRides.add(RecordedCreateRide(idempotencyKey, pickup, dropoff))
        return Result.success(fixtureSnapshot ?: createDefaultMatchingFixture())
    }

    override suspend fun startTrip(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String,
        pickupChallengeId: String?
    ): Result<TripSnapshot> {
        val current = fixtureSnapshot ?: return Result.failure(
            AppErrorException(AppError.Conflict("Trip not found", tripId, RetryDirective.REFRESH_RESOURCE))
        )
        if (current.tripId != tripId) {
            return Result.failure(AppErrorException(AppError.Conflict("Trip not found", tripId, RetryDirective.REFRESH_RESOURCE)))
        }

        // Idempotent duplicate replay (RHI-006): If already IN_PROGRESS with same assignment
        if (current.state == "IN_PROGRESS" && current.assignedDriverId == driverId && current.reservationId == reservationId) {
            return Result.success(current)
        }

        if (current.assignedDriverId != driverId || current.reservationId != reservationId) {
            return Result.failure(
                AppErrorException(AppError.Conflict("StartTrip assignment mismatch", tripId, RetryDirective.REFRESH_RESOURCE))
            )
        }

        // Optimistic concurrency control (OCC) version check
        if (current.statusVersion != expectedVersion) {
            return Result.failure(
                AppErrorException(
                    AppError.Conflict(
                        message = "Version conflict: expected $expectedVersion but found ${current.statusVersion}",
                        resourceId = tripId,
                        retryDirective = RetryDirective.REFRESH_RESOURCE
                    )
                )
            )
        }

        if (current.state != "READY_TO_START" || !current.isPaymentAuthorized) {
            return Result.failure(
                AppErrorException(AppError.Conflict("Trip is not in READY_TO_START or payment is unauthorized", tripId, RetryDirective.REFRESH_RESOURCE))
            )
        }

        val updated = current.copy(
            state = "IN_PROGRESS",
            statusVersion = current.statusVersion + 1L
        )
        fixtureSnapshot = updated
        return Result.success(updated)
    }

    override suspend fun completeTrip(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String
    ): Result<TripSnapshot> {
        val current = fixtureSnapshot ?: return Result.failure(
            AppErrorException(AppError.Conflict("Trip not found", tripId, RetryDirective.REFRESH_RESOURCE))
        )
        if (current.tripId != tripId) {
            return Result.failure(AppErrorException(AppError.Conflict("Trip not found", tripId, RetryDirective.REFRESH_RESOURCE)))
        }

        // Idempotent duplicate replay (RHI-004, RHI-023)
        if (current.state == "COMPLETED" && current.assignedDriverId == driverId && current.reservationId == reservationId) {
            return Result.success(current)
        }

        if (current.assignedDriverId != driverId || current.reservationId != reservationId) {
            return Result.failure(
                AppErrorException(AppError.Conflict("CompleteTrip assignment mismatch", tripId, RetryDirective.REFRESH_RESOURCE))
            )
        }

        // Optimistic concurrency control (OCC) version check
        if (current.statusVersion != expectedVersion) {
            return Result.failure(
                AppErrorException(
                    AppError.Conflict(
                        message = "Version conflict: expected $expectedVersion but found ${current.statusVersion}",
                        resourceId = tripId,
                        retryDirective = RetryDirective.REFRESH_RESOURCE
                    )
                )
            )
        }

        if (current.state != "IN_PROGRESS") {
            return Result.failure(
                AppErrorException(AppError.Conflict("Trip is not in IN_PROGRESS state", tripId, RetryDirective.REFRESH_RESOURCE))
            )
        }

        val updated = current.copy(
            state = "COMPLETED",
            statusVersion = current.statusVersion + 1L
        )
        fixtureSnapshot = updated
        return Result.success(updated)
    }

    override suspend fun reportUnableToPickup(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String,
        matchingRound: Int
    ): Result<TripSnapshot> {
        val current = fixtureSnapshot ?: return Result.failure(
            AppErrorException(AppError.Conflict("Trip not found", tripId, RetryDirective.REFRESH_RESOURCE))
        )
        if (current.tripId != tripId) {
            return Result.failure(AppErrorException(AppError.Conflict("Trip not found", tripId, RetryDirective.REFRESH_RESOURCE)))
        }

        // Idempotent duplicate replay (RHI-006): If already RECOVERING, only original driver/reservation can replay
        if (current.state == "RECOVERING") {
            if (lastSupersededDriverId == driverId && lastSupersededReservationId == reservationId) {
                return Result.success(current)
            }
            return Result.failure(
                AppErrorException(AppError.Conflict("Intruder cannot replay ReportUnableToPickup on recovering trip", tripId, RetryDirective.REFRESH_RESOURCE))
            )
        }

        // Matching round check
        if (current.matchingRound != matchingRound) {
            return Result.failure(
                AppErrorException(AppError.Conflict("Matching round mismatch: expected ${current.matchingRound} but got $matchingRound", tripId, RetryDirective.REFRESH_RESOURCE))
            )
        }

        // Assignment fencing (RHI-003, RHI-005, RHI-028)
        if (current.assignedDriverId != driverId || current.reservationId == null || current.reservationId != reservationId) {
            return Result.failure(
                AppErrorException(AppError.Conflict("ReportUnableToPickup assignment mismatch", tripId, RetryDirective.REFRESH_RESOURCE))
            )
        }

        // Optimistic concurrency control (OCC) version check
        if (current.statusVersion != expectedVersion) {
            return Result.failure(
                AppErrorException(
                    AppError.Conflict(
                        message = "Version conflict: expected $expectedVersion but found ${current.statusVersion}",
                        resourceId = tripId,
                        retryDirective = RetryDirective.REFRESH_RESOURCE
                    )
                )
            )
        }

        // Allowed only in eligible pre-start states (DRIVER_ACCEPTED, READY_TO_START)
        if (current.state != "DRIVER_ACCEPTED" && current.state != "READY_TO_START") {
            return Result.failure(
                AppErrorException(
                    AppError.Conflict(
                        message = "Trip is in state '${current.state}'; Rescue is allowed only in pre-start states.",
                        resourceId = tripId,
                        retryDirective = RetryDirective.REFRESH_RESOURCE
                    )
                )
            )
        }

        // Canonical Ride Rescue transition (RHI-026..RHI-030):
        // Preserves the SAME tripId and frozen FareSnapshot (RHI-026)
        // Assignment is released, matching round preserved until server concludes release
        val updated = current.copy(
            state = "RECOVERING",
            assignedDriverId = null,
            reservationId = null,
            statusVersion = current.statusVersion + 1L
        )
        lastSupersededDriverId = driverId
        lastSupersededReservationId = reservationId
        fixtureSnapshot = updated
        return Result.success(updated)
    }

    fun setFixtureSnapshot(snapshot: TripSnapshot?) {
        fixtureSnapshot = snapshot
    }

    companion object {
        private const val FIXTURE_PIN = "246810"
        private const val FIXTURE_MAX_ATTEMPTS = 3
        private const val FIXTURE_LOCK_SECONDS = 30
        /**
         * Matches Member A's trip-snapshot-matching.json fixture from origin/feature/A-W03-trip-foundation.
         */
        fun createDefaultMatchingFixture(): TripSnapshot = TripSnapshot(
            tripId = "11111111-1111-1111-1111-111111111111",
            state = "MATCHING",
            statusVersion = 3L,
            pickup = GeoPoint(10.772, 106.698),
            dropoff = GeoPoint(10.818, 106.652),
            fareAmountMinor = 185000L,
            fareCurrency = "VND",
            matchingRound = 0,
            createdAt = "2026-09-30T08:00:00Z",
            lastUpdatedAt = "2026-09-30T08:01:00Z"
        )
    }
}
