package dev.ridehailing.mobile.data.scheduled

import dev.ridehailing.mobile.data.remote.dto.GeoDto
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.ScheduledRide
import dev.ridehailing.mobile.domain.trip.ScheduledRideRepository
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException

/**
 * Production [ScheduledRideRepository] backed by the Trip gateway
 * (`POST/GET /rides/scheduled`, `POST /rides/scheduled/{id}/cancel`).
 *
 * Creation and cancellation are mutating calls and classify transport failures
 * through the canonical envelope mapper; the list read stays non-mutating.
 */
class RealScheduledRideRepository(
    private val api: ScheduledRideApiService
) : ScheduledRideRepository {

    override suspend fun createScheduledRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        stops: List<GeoPoint>,
        serviceTier: String,
        paymentMethod: String,
        promoCode: String?,
        scheduledAt: Instant
    ): Result<ScheduledRide> {
        return try {
            val response = api.createScheduledRide(
                CreateScheduledRideRequestDto(
                    pickup = pickup.toDto(),
                    dropoff = dropoff.toDto(),
                    stops = stops.map { it.toDto() },
                    serviceTier = serviceTier,
                    paymentMethod = paymentMethod,
                    promoCode = promoCode?.trim()?.takeIf { it.isNotEmpty() },
                    scheduledAt = DateTimeFormatter.ISO_INSTANT.format(scheduledAt)
                )
            )
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(ScheduledRideMapper.toDomain(body))
            } else {
                val raw = response.errorBody()?.string()
                val error = if (response.isSuccessful && body == null) {
                    AppError.Transient(
                        message = "The scheduled ride response was empty; retry the request.",
                        retryDirective = RetryDirective.RETRY_SAME_COMMAND
                    )
                } else {
                    ErrorEnvelopeMapper.mapHttpError(
                        statusCode = if (response.isSuccessful) 503 else response.code(),
                        rawBody = raw,
                        isMutating = true
                    )
                }
                Result.failure(
                    AppErrorException(error = error, wireCode = ErrorEnvelopeMapper.wireCode(raw))
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true), e)
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun listScheduledRides(): Result<List<ScheduledRide>> {
        return try {
            val response = api.getScheduledRides()
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(body.items.map(ScheduledRideMapper::toDomain))
            } else if (response.isSuccessful) {
                Result.failure(
                    AppErrorException(
                        AppError.Transient(
                            message = "The scheduled ride list was empty; retry the request.",
                            retryDirective = RetryDirective.RETRY_SAME_COMMAND
                        )
                    )
                )
            } else {
                Result.failure(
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

    override suspend fun cancelScheduledRide(scheduledRideId: String): Result<Unit> {
        return try {
            val response = api.cancelScheduledRide(scheduledRideId)
            if (response.isSuccessful) {
                Result.success(Unit)
            } else {
                Result.failure(
                    AppErrorException(
                        error = ErrorEnvelopeMapper.mapHttpError(
                            statusCode = response.code(),
                            rawBody = response.errorBody()?.string(),
                            isMutating = true
                        )
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(ErrorEnvelopeMapper.mapNetworkException(e, isMutating = true), e)
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun GeoPoint.toDto() = GeoDto(latitude = latitude, longitude = longitude)
}
