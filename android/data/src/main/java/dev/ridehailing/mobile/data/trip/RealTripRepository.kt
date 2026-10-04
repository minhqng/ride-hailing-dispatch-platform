package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.mapper.ErrorEnvelopeMapper
import dev.ridehailing.mobile.data.remote.mapper.TripSnapshotMapper
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import java.io.IOException

/**
 * Production implementation of [TripRepository] connecting to the backend Gateway (D-W03-05).
 * Consumes the real GET /rides/active endpoint from Member A's published API contract.
 */
class RealTripRepository(
    private val tripApiService: TripApiService
) : TripRepository {

    override suspend fun getActiveTrip(): Result<TripSnapshot?> {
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
                Result.failure(Exception(appError.message))
            }
        } catch (e: IOException) {
            val appError = ErrorEnvelopeMapper.mapNetworkException(e, isMutating = false)
            Result.failure(Exception(appError.message, e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
