package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.dto.CreateRideRequestDto
import dev.ridehailing.mobile.data.remote.dto.GeoDto
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.data.remote.mapper.PickupChallengeMapper
import dev.ridehailing.mobile.data.remote.mapper.TripSnapshotMapper
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupChallenge
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Production implementation of [TripRepository] connecting to the backend Gateway (D-W03-05).
 * Consumes the real GET /rides/active endpoint from Member A's published API contract.
 *
 * A-W04 adds the POST /rides CreateRide command (docs/05A §8.3 A-W04-M01). Both commands
 * classify outcomes through [ErrorEnvelopeMapper] with mutating/read awareness, and every
 * failure carries [AppErrorException] so callers branch on typed errors, never message text.
 */
class RealTripRepository(
    private val tripApiService: TripApiService,
    private val isDriverSession: suspend () -> Boolean = { false }
) : TripRepository {

    override suspend fun cancelTrip(tripId: String, expectedVersion: Long): Result<TripSnapshot> {
        return try {
            val response = tripApiService.cancelTrip(tripId,
                dev.ridehailing.mobile.data.remote.api.CancelTripRequestDto(expectedVersion))
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(TripSnapshotMapper.toDomain(body))
            } else {
                Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(), isMutating = true)))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // A reconnect failure may follow an earlier committed POST whose response
            // was lost. Without transport phase evidence every cancel I/O failure
            // requires same-resource reconciliation, including ConnectException.
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Cancellation outcome is unknown. Refetch this ride.", resourceId = tripId), e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getActiveTrip(): Result<TripSnapshot?> {
        if (isDriverSession()) return getCurrentDriverTrip()
        return try {
            val response = tripApiService.getActiveTrip()
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    Result.success(TripSnapshotMapper.toDomain(body))
                } else {
                    Result.success(null)
                }
            } else if (response.code() == 404) {
                // 404 indicates no active trip exists for the authenticated user
                Result.success(null)
            } else {
                val errorBody = response.errorBody()?.string()
                val appError = ErrorEnvelopeMapper.mapHttpError(
                    statusCode = response.code(),
                    rawBody = errorBody,
                    isMutating = false
                )
                Result.failure(AppErrorException(appError))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val appError = ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false)
            Result.failure(AppErrorException(appError, e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
        if (isDriverSession()) return getDriverTripById(tripId)
        return try {
            val response = tripApiService.getTripById(tripId)
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    Result.success(TripSnapshotMapper.toDomain(body))
                } else {
                    Result.success(null)
                }
            } else if (response.code() == 404) {
                // Rider-scoped read: a foreign Trip is indistinguishable from a
                // missing Trip server-side, so 404 reads as null without leaking
                // another Rider's existence.
                Result.success(null)
            } else {
                val errorBody = response.errorBody()?.string()
                val appError = ErrorEnvelopeMapper.mapHttpError(
                    statusCode = response.code(),
                    rawBody = errorBody,
                    isMutating = false
                )
                Result.failure(AppErrorException(appError))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val appError = ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false)
            Result.failure(AppErrorException(appError, e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getPickupChallenge(tripId: String): Result<PickupChallenge> {
        // Driver sessions never read the Rider PIN surface.
        if (isDriverSession()) {
            return Result.failure(
                AppErrorException(
                    AppError.Permission("Pickup PIN is only available to the Rider.")
                )
            )
        }
        return try {
            val response = tripApiService.getPickupChallenge(tripId)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(PickupChallengeMapper.toDomain(body))
            } else {
                Result.failure(
                    AppErrorException(
                        ErrorEnvelopeMapper.mapHttpError(
                            if (response.isSuccessful) 503 else response.code(),
                            response.errorBody()?.string(),
                            isMutating = false
                        )
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e)
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun createRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String
    ): Result<TripSnapshot> {
        return try {
            val response = tripApiService.createRide(
                idempotencyKey = idempotencyKey,
                body = CreateRideRequestDto(
                    pickup = GeoDto(latitude = pickup.latitude, longitude = pickup.longitude),
                    dropoff = GeoDto(latitude = dropoff.latitude, longitude = dropoff.longitude)
                )
            )
            if (response.isSuccessful) {
                // 201 Created and 200 OK (same-key replay) both return the canonical
                // TripSnapshotDto; mapping is identical so replay preserves stored fare.
                val body = response.body()
                if (body != null) {
                    Result.success(TripSnapshotMapper.toDomain(body))
                } else {
                    Result.failure(
                        AppErrorException(
                            AppError.Transient(
                                message = "Ride creation returned an empty response.",
                                retryDirective = RetryDirective.DO_NOT_RETRY
                            )
                        )
                    )
                }
            } else {
                val errorBody = response.errorBody()?.string()
                // Mutating classification: timeouts and 5xx become UnknownOutcome
                // (RECONCILE_EXISTING) because the server may have committed.
                val appError = ErrorEnvelopeMapper.mapHttpError(
                    statusCode = response.code(),
                    rawBody = errorBody,
                    isMutating = true
                )
                Result.failure(AppErrorException(appError))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // Mutating classification: interruption during POST is outcome-unknown;
            // only unreachable-host failures are NetworkUnavailable.
            val appError = ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true)
            Result.failure(AppErrorException(appError, e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getCurrentDriverTrip(): Result<TripSnapshot?> = readDriverTrip(null)

    override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> = readDriverTrip(tripId)

    private suspend fun readDriverTrip(tripId: String?): Result<TripSnapshot?> = try {
        val response = if (tripId == null) tripApiService.getCurrentDriverTrip() else tripApiService.getDriverTripById(tripId)
        when {
            response.code() == 404 -> Result.success(null)
            response.isSuccessful && response.body() != null -> Result.success(TripSnapshotMapper.toDomain(response.body()!!))
            else -> Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                if (response.isSuccessful) 503 else response.code(), response.errorBody()?.string())))
        }
    } catch (e: CancellationException) { throw e
    } catch (e: IOException) { Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e), e))
    } catch (e: Exception) { Result.failure(e) }

    override suspend fun startTrip(tripId: String, expectedVersion: Long, driverId: String,
        reservationId: String, pickupChallengeId: String?): Result<TripSnapshot> =
        driverCommand(true, tripId, expectedVersion, driverId, reservationId)

    override suspend fun completeTrip(tripId: String, expectedVersion: Long, driverId: String,
        reservationId: String): Result<TripSnapshot> =
        driverCommand(false, tripId, expectedVersion, driverId, reservationId)

    private suspend fun driverCommand(start: Boolean, tripId: String, expectedVersion: Long,
        driverId: String, reservationId: String): Result<TripSnapshot> {
        return try {
            // Resolve round from an authorized server read. Replays keep the original
            // version/reservation identity, including after process recreation.
            val snapshot = getDriverTripById(tripId).getOrThrow()
            if (!start && snapshot?.state == "COMPLETED" && snapshot.assignedDriverId == driverId &&
                snapshot.reservationId == reservationId) return Result.success(snapshot)
            if (snapshot == null || snapshot.assignedDriverId != driverId || snapshot.reservationId != reservationId ||
                snapshot.statusVersion != expectedVersion) {
                return Result.failure(AppErrorException(AppError.Conflict(
                    message = "Assignment changed. Refresh this Trip.", resourceId = tripId,
                    retryDirective = RetryDirective.REFRESH_RESOURCE)))
            }
            val kind = if (start) "Start" else "Complete"
            val identity = listOf(kind, tripId, reservationId, expectedVersion.toString()).joinToString("|")
            val operationId = java.util.UUID.nameUUIDFromBytes(identity.toByteArray(Charsets.UTF_8)).toString()
            val body = dev.ridehailing.mobile.data.remote.api.DriverTripCommandDto(
                operationId, reservationId, snapshot.matchingRound, expectedVersion)
            val response = if (start) tripApiService.startDriverTrip(tripId, body) else tripApiService.completeDriverTrip(tripId, body)
            if (response.isSuccessful && response.body() != null) {
                Result.success(TripSnapshotMapper.toDomain(response.body()!!))
            } else {
                Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    if (response.isSuccessful) 503 else response.code(), response.errorBody()?.string(), isMutating = true)))
            }
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Trip command outcome is unknown. Refetch this Trip.", resourceId = tripId), e))
        } catch (e: Exception) { Result.failure(e) }
    }

    override suspend fun reportUnableToPickup(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String,
        matchingRound: Int
    ): Result<TripSnapshot> {
        return try {
            // The exact current assignment is a precondition; never post a
            // rescue for another Driver/reservation/round. RECOVERING is
            // accepted so a lost-response retry can replay idempotently.
            val snapshot = getDriverTripById(tripId).getOrThrow()
            if (snapshot == null || snapshot.assignedDriverId != driverId ||
                snapshot.reservationId != reservationId || snapshot.matchingRound != matchingRound ||
                snapshot.state !in setOf("DRIVER_ACCEPTED", "READY_TO_START", "RECOVERING")) {
                return Result.failure(AppErrorException(AppError.Conflict(
                    message = "Assignment changed. Refresh this Trip.", resourceId = tripId,
                    retryDirective = RetryDirective.REFRESH_RESOURCE)))
            }
            if (snapshot.statusVersion != expectedVersion) {
                return Result.failure(AppErrorException(AppError.Conflict(
                    message = "Trip version changed. Refresh this Trip.", resourceId = tripId,
                    retryDirective = RetryDirective.REFRESH_RESOURCE)))
            }
            val response = tripApiService.reportUnableToPickup(tripId,
                dev.ridehailing.mobile.data.remote.api.UnableToPickupRequestDto(
                    expectedVersion, reservationId, matchingRound))
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(TripSnapshotMapper.toDomain(body))
            } else {
                Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    if (response.isSuccessful) 503 else response.code(), response.errorBody()?.string(), isMutating = true)))
            }
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Ride rescue outcome is unknown. Refetch this Trip.", resourceId = tripId), e))
        } catch (e: Exception) { Result.failure(e) }
    }
}
