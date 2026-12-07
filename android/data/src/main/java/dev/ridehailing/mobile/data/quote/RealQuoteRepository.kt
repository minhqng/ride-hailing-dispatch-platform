package dev.ridehailing.mobile.data.quote

import dev.ridehailing.mobile.data.remote.dto.GeoDto
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.QuoteRepository
import dev.ridehailing.mobile.domain.trip.RideQuote
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Production [QuoteRepository] backed by `POST /quotes`.
 *
 * Uses exactly the same authenticated gateway stack and canonical
 * [ErrorEnvelopeMapper] as RealTripRepository. Quote creation is a
 * non-mutating pricing read (it never commits a Trip), so transport failures
 * map with `isMutating = false`. The stable envelope code is preserved on the
 * typed failure so the UI can distinguish `PROMO_INVALID` from
 * `ROUTE_UNAVAILABLE`.
 */
class RealQuoteRepository(
    private val quoteApiService: QuoteApiService
) : QuoteRepository {

    override suspend fun getQuote(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        serviceTier: String,
        paymentMethod: String,
        promoCode: String?
    ): Result<RideQuote> = getQuoteWithStops(
        pickup = pickup,
        dropoff = dropoff,
        stops = emptyList(),
        serviceTier = serviceTier,
        paymentMethod = paymentMethod,
        promoCode = promoCode
    )

    override suspend fun getQuoteWithStops(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        stops: List<GeoPoint>,
        serviceTier: String,
        paymentMethod: String,
        promoCode: String?
    ): Result<RideQuote> {
        return try {
            val response = quoteApiService.getQuote(
                CreateQuoteRequestDto(
                    pickup = GeoDto(latitude = pickup.latitude, longitude = pickup.longitude),
                    dropoff = GeoDto(latitude = dropoff.latitude, longitude = dropoff.longitude),
                    stops = stops.map {
                        GeoDto(latitude = it.latitude, longitude = it.longitude)
                    },
                    serviceTier = serviceTier,
                    paymentMethod = paymentMethod,
                    promoCode = promoCode?.trim()?.takeIf { it.isNotEmpty() }
                )
            )
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(QuoteMapper.toDomain(body))
            } else {
                val raw = response.errorBody()?.string()
                val appError = ErrorEnvelopeMapper.mapHttpError(
                    statusCode = if (response.isSuccessful) 503 else response.code(),
                    rawBody = raw,
                    isMutating = false
                )
                // A successful status with an empty body is still a server fault;
                // never turn it into a locally estimated fare.
                val normalized = if (response.isSuccessful && body == null) {
                    AppError.Transient(
                        message = "The quote response was empty; retry the request.",
                        retryDirective = RetryDirective.RETRY_SAME_COMMAND
                    )
                } else {
                    appError
                }
                Result.failure(
                    AppErrorException(
                        error = normalized,
                        wireCode = ErrorEnvelopeMapper.wireCode(raw)
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(
                    ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false),
                    e
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
