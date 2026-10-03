package dev.ridehailing.mobile.data.remote.api

import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import retrofit2.Response
import retrofit2.http.GET

/**
 * Retrofit service boundary for Trip endpoints matching Member A's published contract (A-W04 CreateRideEndpoints.cs).
 * In W3, only the GET /rides/active read path is consumed by Android for recovery (docs/04 §W3, docs/05D §7.2).
 */
interface TripApiService {
    @GET("rides/active")
    suspend fun getActiveTrip(): Response<TripSnapshotDto>
}
