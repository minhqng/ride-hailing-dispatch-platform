package dev.ridehailing.mobile.data.routing

import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.RouteRepository
import dev.ridehailing.mobile.domain.trip.TripRoute
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Production [RouteRepository] backed by the authenticated Gateway Valhalla
 * proxy (`POST /routing/route`).
 *
 * Uses the same gateway base URL, credential provider, authenticator and
 * canonical [ErrorEnvelopeMapper] as the Trip/Quote repositories. Routing is a
 * read-only query: failures map with `isMutating = false` and never produce a
 * straight-line fallback.
 */
class RealRouteRepository(
    private val routingApiService: RoutingApiService,
) : RouteRepository {

    override suspend fun getRoute(
        pickup: GeoPoint,
        dropoff: GeoPoint,
    ): Result<TripRoute> {
        return try {
            val response = routingApiService.route(
                ValhallaRouteRequestDto(
                    locations = listOf(
                        ValhallaLocationDto(latitudeOf(pickup), longitudeOf(pickup)),
                        ValhallaLocationDto(latitudeOf(dropoff), longitudeOf(dropoff)),
                    ),
                )
            )
            val body = response.body()
            if (response.isSuccessful && body != null) {
                Result.success(body.toDomain())
            } else {
                Result.failure(
                    AppErrorException(
                        ErrorEnvelopeMapper.mapHttpError(
                            statusCode = if (response.isSuccessful) 503 else response.code(),
                            rawBody = response.errorBody()?.string(),
                            isMutating = false,
                        )
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                AppErrorException(
                    ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false),
                    e,
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun latitudeOf(point: GeoPoint): Double = point.latitude
    private fun longitudeOf(point: GeoPoint): Double = point.longitude
}
