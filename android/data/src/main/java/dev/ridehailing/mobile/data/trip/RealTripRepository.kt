package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.dto.CreateRideRequestDto
import dev.ridehailing.mobile.data.remote.dto.GeoDto
import dev.ridehailing.mobile.data.remote.dto.PickupVerifyRequestDto
import dev.ridehailing.mobile.data.remote.dto.RateRideRequestDto
import dev.ridehailing.mobile.data.remote.mapper.DriverLocationMapper
import dev.ridehailing.mobile.data.remote.mapper.DriverProfileMapper
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.data.remote.mapper.PickupChallengeMapper
import dev.ridehailing.mobile.data.remote.mapper.PickupVerificationMapper
import dev.ridehailing.mobile.data.remote.mapper.RideProductMapper
import dev.ridehailing.mobile.data.remote.mapper.SandboxPaymentMapper
import dev.ridehailing.mobile.data.remote.mapper.TripSnapshotMapper
import dev.ridehailing.mobile.domain.error.AppCapability
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.CashCollectionRecord
import dev.ridehailing.mobile.domain.trip.DriverLocationSnapshot
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.domain.trip.PickupChallenge
import dev.ridehailing.mobile.domain.trip.PickupVerificationError
import dev.ridehailing.mobile.domain.trip.PickupVerificationException
import dev.ridehailing.mobile.domain.trip.toAppError
import dev.ridehailing.mobile.domain.trip.RideHistoryPage
import dev.ridehailing.mobile.domain.trip.RideProductRepository
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.domain.trip.SandboxPayment
import dev.ridehailing.mobile.domain.trip.SandboxPaymentError
import dev.ridehailing.mobile.domain.trip.SandboxPaymentException
import dev.ridehailing.mobile.domain.trip.TripEventSource
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.domain.trip.TripStreamEvent
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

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
    private val isDriverSession: suspend () -> Boolean = { false },
    private val eventSource: TripEventSource? = null
) : TripRepository, RideProductRepository, TripEventSource {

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

    /**
     * Driver-scoped Pickup PIN verification (W12). The pre-read fences the
     * outgoing command against the current reservation/challenge; the server
     * remains final authority. A lost response is retry-safe because the same
     * current challenge/PIN resolves as an idempotent verified replay.
     */
    override suspend fun verifyPickup(
        tripId: String,
        reservationId: String,
        pickupChallengeId: String,
        pin: String
    ): Result<TripSnapshot> {
        if (tripId.isBlank() || reservationId.isBlank() || pickupChallengeId.isBlank() ||
            pin.length != PickupChallenge.PIN_DIGITS || !pin.all { it in '0'..'9' }
        ) {
            val reason = PickupVerificationError.InvalidPin()
            return Result.failure(
                PickupVerificationException(
                    reason = reason,
                    error = AppError.Validation(
                        message = "Enter the 6-digit pickup PIN.",
                        retryDirective = RetryDirective.DO_NOT_RETRY
                    )
                )
            )
        }
        return try {
            val read = getDriverTripById(tripId)
            val current = read.getOrNull()
            if (current == null) {
                val cause = read.exceptionOrNull()
                if (cause != null) {
                    return Result.failure(
                        PickupVerificationException(
                            reason = PickupVerificationError.Unavailable(
                                cause.message ?: "Pickup verification is unavailable."
                            ),
                            error = AppError.Transient(
                                message = cause.message ?: "Pickup verification is unavailable.",
                                retryDirective = RetryDirective.RETRY_SAME_COMMAND
                            ),
                            cause = cause
                        )
                    )
                }
                return Result.failure(
                    PickupVerificationException(
                        reason = PickupVerificationError.NotFound,
                        error = PickupVerificationError.NotFound.toAppError(tripId)
                    )
                )
            }
            if (current.reservationId != reservationId ||
                current.assignedDriverId.isNullOrBlank() ||
                (current.pickupChallengeId != null &&
                    current.pickupChallengeId != pickupChallengeId)
            ) {
                val reason = PickupVerificationError.StaleAssignment(tripId)
                return Result.failure(
                    PickupVerificationException(
                        reason = reason,
                        error = reason.toAppError(tripId)
                    )
                )
            }
            if (current.pickupVerificationState == "VERIFIED" &&
                current.pickupChallengeId == pickupChallengeId
            ) {
                return Result.success(current)
            }

            val response = tripApiService.verifyDriverPickup(
                tripId,
                PickupVerifyRequestDto(challengeId = pickupChallengeId, pin = pin)
            )
            if (!response.isSuccessful) {
                return Result.failure(
                    PickupVerificationMapper.toFailure(
                        statusCode = response.code(),
                        rawBody = response.errorBody()?.string(),
                        resourceId = tripId
                    )
                )
            }
            val body = response.body()
            if (body == null || !body.verified) {
                return Result.failure(
                    PickupVerificationMapper.toFailure(
                        statusCode = 503,
                        rawBody = null,
                        resourceId = tripId
                    )
                )
            }
            // Re-read the canonical snapshot so StartTrip carries the server's
            // verified challenge id/version. If the read fails, the verified
            // acknowledgement is still authoritative and is applied to the
            // already-fenced snapshot rather than fabricating other fields.
            val refreshed = getDriverTripById(tripId).getOrNull()
            Result.success(
                refreshed ?: current.copy(
                    pickupChallengeId = body.challengeId ?: pickupChallengeId,
                    pickupVerificationState = "VERIFIED"
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // Retrying the same challenge/PIN is safe: the server replays an
            // already-verified current challenge as VERIFIED.
            Result.failure(
                PickupVerificationException(
                    reason = PickupVerificationError.Unavailable(
                        "Pickup verification outcome is unavailable. Retry the same PIN."
                    ),
                    error = AppError.Transient(
                        message = "Pickup verification outcome is unavailable. Retry the same PIN.",
                        retryDirective = RetryDirective.RETRY_SAME_COMMAND
                    ),
                    cause = e
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Rider-scoped current-assignment device location. Only a successful 200
     * body becomes a snapshot; 404 (DRIVER_LOCATION_UNAVAILABLE) reads as
     * `success(null)` and every failure stays a failure. Callers hide the
     * driver marker instead of substituting a default coordinate.
     */
    override suspend fun getDriverLocation(tripId: String): Result<DriverLocationSnapshot?> {
        if (isDriverSession()) {
            return Result.failure(
                AppErrorException(
                    AppError.Permission("Driver location is only available to the Rider.")
                )
            )
        }
        return try {
            val response = tripApiService.getDriverLocation(tripId)
            when {
                response.code() == 404 -> Result.success(null)
                response.isSuccessful && response.body() != null ->
                    Result.success(DriverLocationMapper.toDomain(response.body()!!))
                response.isSuccessful -> Result.success(null)
                else -> Result.failure(
                    AppErrorException(
                        ErrorEnvelopeMapper.mapHttpError(
                            statusCode = response.code(),
                            rawBody = response.errorBody()?.string(),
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

    /**
     * Rider-scoped Driver profile for the current assignment. A 404
     * (DRIVER_PROFILE_UNAVAILABLE, including a foreign/missing Trip) reads as
     * `success(null)` and hides the profile card; every other failure stays
     * typed so the UI never substitutes a fabricated identity.
     */
    override suspend fun getDriverProfile(tripId: String): Result<DriverProfileSnapshot?> {
        if (isDriverSession()) {
            return Result.failure(
                AppErrorException(
                    AppError.Permission("Driver profile is only available to the Rider.")
                )
            )
        }
        return try {
            val response = tripApiService.getDriverProfile(tripId)
            when {
                response.code() == 404 -> Result.success(null)
                response.isSuccessful && response.body() != null ->
                    Result.success(DriverProfileMapper.toDomain(response.body()!!))
                response.isSuccessful -> Result.success(null)
                else -> Result.failure(
                    AppErrorException(
                        ErrorEnvelopeMapper.mapHttpError(
                            statusCode = response.code(),
                            rawBody = response.errorBody()?.string(),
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
    ): Result<TripSnapshot> = createRide(pickup, dropoff, idempotencyKey, null, null, null, null)

    override suspend fun createRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String,
        serviceTier: String?,
        paymentMethod: String?,
        quoteId: String?,
        promoCode: String?
    ): Result<TripSnapshot> = createRideWithStops(
        pickup = pickup,
        dropoff = dropoff,
        idempotencyKey = idempotencyKey,
        stops = emptyList(),
        serviceTier = serviceTier,
        paymentMethod = paymentMethod,
        quoteId = quoteId,
        promoCode = promoCode
    )

    override suspend fun createRideWithStops(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String,
        stops: List<GeoPoint>,
        serviceTier: String?,
        paymentMethod: String?,
        quoteId: String?,
        promoCode: String?
    ): Result<TripSnapshot> {
        return try {
            val response = tripApiService.createRide(
                idempotencyKey = idempotencyKey,
                body = CreateRideRequestDto(
                    pickup = GeoDto(latitude = pickup.latitude, longitude = pickup.longitude),
                    dropoff = GeoDto(latitude = dropoff.latitude, longitude = dropoff.longitude),
                    stops = stops.map {
                        GeoDto(latitude = it.latitude, longitude = it.longitude)
                    },
                    serviceTier = serviceTier,
                    paymentMethod = paymentMethod,
                    quoteId = quoteId,
                    promoCode = promoCode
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
                Result.failure(
                    AppErrorException(
                        error = appError,
                        wireCode = ErrorEnvelopeMapper.wireCode(errorBody)
                    )
                )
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
        driverId: String, reservationId: String): Result<TripSnapshot> {        return try {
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
                snapshot.state !in setOf("DRIVER_ACCEPTED", "DRIVER_ARRIVED", "READY_TO_START", "RECOVERING")) {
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
                val errorBody = response.errorBody()?.string()
                // Two different 404s share this status code on this route, and the
                // wire already tells them apart. An *unmapped* route answers with no
                // envelope at all (the deployment has ReplacementTransport:Enabled
                // off, DEC-W11-REPLACEMENT-TRANSPORT "Default deny on both sides"),
                // while a *mapped* route answers ACTIVE_TRIP_NOT_FOUND with a JSON
                // envelope (DriverRideEndpoints.cs:60-65) - the Trip really is gone,
                // which a plain re-read resolves. So only an empty or unparseable
                // body means "this deployment has no ride rescue"; anything carrying
                // an envelope keeps the existing generic mapping and its truthful
                // outcome. The precondition read above cannot make this call: the
                // Trip can still vanish between that read and this POST.
                if (response.code() == 404 && ErrorEnvelopeMapper.wireCode(errorBody) == null) {
                    Result.failure(AppErrorException(AppError.CapabilityUnavailable(
                        message = "Ride rescue is not enabled in this deployment.",
                        capability = AppCapability.RIDE_RESCUE,
                        retryDirective = RetryDirective.DO_NOT_RETRY)))
                } else {
                    Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                        if (response.isSuccessful) 503 else response.code(), errorBody, isMutating = true)))
                }
            }
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Ride rescue outcome is unknown. Refetch this Trip.", resourceId = tripId), e))
        } catch (e: Exception) { Result.failure(e) }
    }

    /**
     * Canonical arrival (POST /driver/rides/{tripId}/arrived).
     * Mirrors start/complete fencing: only the exact current assignment and
     * version may issue the command; a replay after the server already
     * committed DRIVER_ARRIVED resolves as the same canonical snapshot.
     */
    override suspend fun arriveAtPickup(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String
    ): Result<TripSnapshot> {
        return try {
            val snapshot = getDriverTripById(tripId).getOrThrow()
            if (snapshot != null && snapshot.state == "DRIVER_ARRIVED" &&
                snapshot.assignedDriverId == driverId && snapshot.reservationId == reservationId) {
                return Result.success(snapshot)
            }
            if (snapshot == null || snapshot.assignedDriverId != driverId ||
                snapshot.reservationId != reservationId ||
                snapshot.state !in setOf("DRIVER_ACCEPTED", "READY_TO_START") ||
                snapshot.statusVersion != expectedVersion) {
                return Result.failure(AppErrorException(AppError.Conflict(
                    message = "Assignment changed. Refresh this Trip.", resourceId = tripId,
                    retryDirective = RetryDirective.REFRESH_RESOURCE)))
            }
            val identity = listOf("Arrived", tripId, reservationId, expectedVersion.toString())
                .joinToString("|")
            val operationId = java.util.UUID.nameUUIDFromBytes(identity.toByteArray(Charsets.UTF_8)).toString()
            val body = dev.ridehailing.mobile.data.remote.api.DriverTripCommandDto(
                operationId, reservationId, snapshot.matchingRound, expectedVersion)
            val response = tripApiService.arrivedDriverTrip(tripId, body)
            val responseBody = response.body()
            if (response.isSuccessful && responseBody != null) {
                Result.success(TripSnapshotMapper.toDomain(responseBody))
            } else {
                Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(), isMutating = true)))
            }
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Arrival outcome is unknown. Refetch this Trip.", resourceId = tripId), e))
        } catch (e: Exception) { Result.failure(e) }
    }

    /**
     * Canonical cash-collected confirmation (`POST /rides/{tripId}/cash-collected`).
     * The driver identity is derived server-side; the endpoint is idempotent per
     * Trip. A pre-read fences an unknown/foreign assignment and lets an already
     * collected Trip resolve without a second command.
     */
    override suspend fun confirmCashCollected(tripId: String): Result<TripSnapshot> {
        return try {
            val snapshot = getDriverTripById(tripId).getOrThrow()
                ?: return Result.failure(AppErrorException(AppError.Terminal(
                    message = "Cash collection is only available for a completed cash trip.",
                    retryDirective = RetryDirective.DO_NOT_RETRY)))
            if (snapshot.state != "COMPLETED" ||
                !snapshot.paymentMethod.equals("CASH", ignoreCase = true) ||
                snapshot.onlinePaid
            ) {
                return Result.failure(AppErrorException(AppError.Conflict(
                    message = "Cash collection is only available for a completed cash trip.",
                    resourceId = tripId,
                    retryDirective = RetryDirective.REFRESH_RESOURCE)))
            }
            if (snapshot.cashCollected) return Result.success(snapshot)
            val response = tripApiService.confirmCashCollected(tripId)
            if (!response.isSuccessful) {
                return Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    response.code(), response.errorBody()?.string(), isMutating = true)))
            }
            val body = response.body()
                ?: return Result.failure(AppErrorException(AppError.UnknownOutcome(
                    message = "Cash-collected response could not be read.", resourceId = tripId)))
            val updated = TripSnapshotMapper.toDomain(body)
            // Accept only the canonical, fully confirmed snapshot for this Trip.
            if (updated.tripId != tripId || updated.state != "COMPLETED" ||
                !updated.paymentMethod.equals("CASH", ignoreCase = true) ||
                !updated.cashCollected ||
                updated.assignedDriverId != snapshot.assignedDriverId
            ) {
                return Result.failure(AppErrorException(AppError.UnknownOutcome(
                    message = "Cash-collected confirmation could not be verified.",
                    resourceId = tripId)))
            }
            Result.success(updated)
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Cash-collected outcome is unknown. Refetch this Trip.",
                resourceId = tripId), e))
        } catch (e: kotlinx.serialization.SerializationException) {
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Cash-collected response could not be read.",
                resourceId = tripId), e))
        } catch (e: Exception) { Result.failure(e) }
    }

    /**
     * Internal mock PSP (sandbox) session start/replay
     * (`POST /rides/{tripId}/sandbox-payment`, Rider auth).
     *
     * 409 SANDBOX_DISABLED / PAYMENT_NOT_APPLICABLE and 404
     * ACTIVE_TRIP_NOT_FOUND become typed [SandboxPaymentError]s, never generic
     * text. A lost response is outcome-unknown: the caller may retry the same
     * POST because the server replays the existing session.
     */
    override suspend fun startSandboxPayment(tripId: String): Result<SandboxPayment> {
        return try {
            val response = tripApiService.startSandboxPayment(tripId)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(SandboxPaymentMapper.toDomain(body))
            } else if (response.isSuccessful) {
                Result.failure(sandboxPaymentFailure(503, null, tripId, isMutating = true))
            } else {
                Result.failure(sandboxPaymentFailure(
                    statusCode = response.code(),
                    rawBody = response.errorBody()?.string(),
                    tripId = tripId,
                    isMutating = true
                ))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // The POST may have created a session before the response was lost;
            // retrying the same Trip-scoped command is idempotent server-side.
            val reason = SandboxPaymentError.Unavailable()
            Result.failure(SandboxPaymentException(
                reason = reason,
                error = ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true),
                cause = e
            ))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Internal mock PSP (sandbox) session read
     * (`GET /rides/{tripId}/sandbox-payment`, Rider auth). A 200 with
     * `{ "status": "NONE" }` is a successful "no session" answer.
     */
    override suspend fun sandboxPaymentStatus(tripId: String): Result<SandboxPayment> {
        return try {
            val response = tripApiService.getSandboxPayment(tripId)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(SandboxPaymentMapper.toDomain(body))
            } else if (response.isSuccessful) {
                Result.failure(sandboxPaymentFailure(503, null, tripId))
            } else {
                Result.failure(sandboxPaymentFailure(
                    statusCode = response.code(),
                    rawBody = response.errorBody()?.string(),
                    tripId = tripId
                ))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val reason = SandboxPaymentError.Unavailable()
            Result.failure(SandboxPaymentException(
                reason = reason,
                error = ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false),
                cause = e
            ))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Maps a sandbox-payment HTTP failure to a typed reason using the stable
     * wire code, with a status-code fallback only when no envelope is present.
     */
    private fun sandboxPaymentFailure(
        statusCode: Int,
        rawBody: String?,
        tripId: String,
        isMutating: Boolean = false
    ): SandboxPaymentException {
        val wireCode = ErrorEnvelopeMapper.wireCode(rawBody)
        val reason = when (wireCode) {
            "SANDBOX_DISABLED" -> SandboxPaymentError.Disabled
            "PAYMENT_NOT_APPLICABLE" -> SandboxPaymentError.NotApplicable
            "ACTIVE_TRIP_NOT_FOUND" -> SandboxPaymentError.TripNotFound
            else -> when (statusCode) {
                404 -> SandboxPaymentError.TripNotFound
                else -> SandboxPaymentError.Unavailable()
            }
        }
        val appError = if (reason is SandboxPaymentError.Unavailable) {
            ErrorEnvelopeMapper.mapHttpError(statusCode, rawBody, isMutating = isMutating)
        } else {
            reason.toAppError(tripId)
        }
        return SandboxPaymentException(reason, appError, wireCode)
    }

    override suspend fun confirmCashCollection(
        tripId: String,
        expectedVersion: Long,
        driverId: String,
        reservationId: String,
        matchingRound: Int,
        operationId: String,
        collectedAmountMinor: Long?
    ): Result<CashCollectionRecord> {
        return try {
            // Fence confirmation against the authoritative completed assignment.
            val snapshot = getDriverTripById(tripId).getOrThrow()
            if (snapshot == null || snapshot.assignedDriverId != driverId ||
                snapshot.reservationId != reservationId ||
                snapshot.matchingRound != matchingRound ||
                snapshot.statusVersion != expectedVersion
            ) {
                return Result.failure(AppErrorException(AppError.Conflict(
                    message = "Assignment changed. Refresh this Trip.", resourceId = tripId,
                    retryDirective = RetryDirective.REFRESH_RESOURCE)))
            }
            if (snapshot.state != "COMPLETED" || !snapshot.paymentMethod.equals("CASH", ignoreCase = true) ||
                snapshot.onlinePaid
            ) {
                return Result.failure(AppErrorException(AppError.Conflict(
                    message = "Cash collection is only available for a completed cash trip.",
                    resourceId = tripId, retryDirective = RetryDirective.REFRESH_RESOURCE)))
            }
            // Cash confirmation covers the frozen fare. Tips are outside the app.
            val attestedAmount = collectedAmountMinor ?: snapshot.fareAmountMinor
            if (attestedAmount != snapshot.fareAmountMinor) {
                return Result.failure(AppErrorException(AppError.Conflict(
                    message = "Collected amount must equal the trip fare.", resourceId = tripId,
                    retryDirective = RetryDirective.REFRESH_RESOURCE)))
            }
            val body = dev.ridehailing.mobile.data.remote.api.CashCollectionConfirmRequestDto(
                operationId = operationId,
                reservationId = reservationId,
                matchingRound = matchingRound,
                expectedVersion = expectedVersion,
                collectedAmountMinor = attestedAmount
            )
            val response = tripApiService.confirmCashCollection(tripId, body)
            if (!response.isSuccessful) {
                return Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    response.code(), response.errorBody()?.string(), isMutating = true)))
            }
            val confirmation = response.body()
            val fact = confirmation?.cashCollection
            if (confirmation == null || fact == null || confirmation.tripId != tripId ||
                confirmation.state != "COMPLETED" || confirmation.paymentMethod != "CASH" ||
                confirmation.paymentStatus != "CASH_COLLECTED" || confirmation.reservationId != reservationId ||
                confirmation.matchingRound != matchingRound || fact.tripId != tripId ||
                fact.confirmedByDriverId != driverId || fact.confirmedAt.isBlank() ||
                fact.collectedAmountMinor != attestedAmount || fact.currency != snapshot.fareCurrency
            ) {
                return Result.failure(AppErrorException(AppError.UnknownOutcome(
                    message = "Cash collection response could not be verified.",
                    resourceId = tripId)))
            }
            Result.success(CashCollectionRecord(
                tripId = fact.tripId,
                collectedAmountMinor = fact.collectedAmountMinor,
                currency = fact.currency,
                confirmedAt = fact.confirmedAt,
                confirmedByDriverId = fact.confirmedByDriverId
            ))
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Cash collection outcome is unknown. Refetch this Trip.",
                resourceId = tripId), e))
        } catch (e: kotlinx.serialization.SerializationException) {
            Result.failure(AppErrorException(AppError.UnknownOutcome(
                message = "Cash collection response could not be read.",
                resourceId = tripId), e))
        } catch (e: Exception) { Result.failure(e) }
    }

    /**
     * True only when this transport was composed with a stream endpoint.
     *
     * The port is implemented unconditionally so the type system keeps one
     * event-source seam, which means a repository without an endpoint still
     * satisfies `as? TripEventSource`. Reporting the capability is what lets a
     * caller stay on its polling fallback instead of subscribing to a flow that
     * can only fail: a reconnect loop over a permanently absent stream would
     * retry for the life of the screen and never show a snapshot.
     */
    override val isEventStreamAvailable: Boolean
        get() = eventSource != null

    override fun events(tripId: String, asDriver: Boolean): Flow<TripStreamEvent> {
        val source = eventSource
            ?: return kotlinx.coroutines.flow.flow {
                throw UnsupportedOperationException("Trip events are not wired.")
            }
        return source.events(tripId, asDriver)
    }

    override suspend fun getRideHistory(limit: Int, cursor: String?): Result<RideHistoryPage> {
        return try {
            val response = tripApiService.getRideHistory(limit.coerceIn(1, 100), cursor)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(RideProductMapper.toDomain(body))
            } else if (!response.isSuccessful && response.code() == 404) {
                // Backend predates the history endpoint: let callers keep the
                // v1 recovery-marker shell instead of showing an error.
                Result.failure(UnsupportedOperationException("Ride history is not available on this backend."))
            } else {
                Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(), isMutating = false)))
            }
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e))
        } catch (e: Exception) { Result.failure(e) }
    }

    override suspend fun getRideReceipt(tripId: String): Result<RideReceipt> {
        return try {
            val response = tripApiService.getRideReceipt(tripId)
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(RideProductMapper.toDomain(body))
            } else {
                Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(), isMutating = false)))
            }
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false), e))
        } catch (e: Exception) { Result.failure(e) }
    }

    override suspend fun rateRide(tripId: String, stars: Int, tipMinor: Long): Result<RideRating> {
        return try {
            val response = tripApiService.rateRide(tripId, RateRideRequestDto(stars = stars, tipMinor = tipMinor))
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(RideProductMapper.toDomain(body))
            } else {
                Result.failure(AppErrorException(ErrorEnvelopeMapper.mapHttpError(
                    if (response.isSuccessful) 503 else response.code(),
                    response.errorBody()?.string(), isMutating = true)))
            }
        } catch (e: CancellationException) { throw e
        } catch (e: IOException) {
            // A lost POST rating response is outcome-unknown; retrying with the
            // same body is idempotent server-side, but the caller reconciles the
            // receipt rather than assuming success.
            Result.failure(AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true), e))
        } catch (e: Exception) { Result.failure(e) }
    }
}
