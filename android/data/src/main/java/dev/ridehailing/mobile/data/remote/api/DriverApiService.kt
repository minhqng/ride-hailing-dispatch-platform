package dev.ridehailing.mobile.data.remote.api

import dev.ridehailing.mobile.data.remote.dto.DriverStateDto
import dev.ridehailing.mobile.data.remote.dto.DriverSelfProfileDto
import dev.ridehailing.mobile.data.remote.dto.GoOfflineRequestDto
import dev.ridehailing.mobile.data.remote.dto.GoOnlineRequestDto
import dev.ridehailing.mobile.data.remote.dto.LocationUploadRequestDto
import dev.ridehailing.mobile.data.remote.dto.LocationUploadResponseDto
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import dev.ridehailing.mobile.data.remote.dto.SessionGrantDto
import dev.ridehailing.mobile.data.remote.dto.SessionRecoveryRequestDto
import dev.ridehailing.mobile.data.remote.dto.CurrentDriverOfferResponseDto
import dev.ridehailing.mobile.data.remote.dto.DriverDailyEarningsDto
import dev.ridehailing.mobile.data.remote.dto.DriverEarningsSummaryDto
import dev.ridehailing.mobile.data.remote.dto.DriverEarningsTripPageDto
import dev.ridehailing.mobile.data.remote.dto.DriverRatingSummaryDto
import dev.ridehailing.mobile.data.remote.dto.DriverOfferRejectRequestDto
import dev.ridehailing.mobile.data.remote.dto.DriverOfferRejectResponseDto
import retrofit2.http.Query

/**
 * Retrofit service boundary for Driver endpoints matching the backend W05 contract
 * (DriverEndpoints.cs). Driver identity is never sent; the backend derives it from
 * auth context. Paths are relative to the configured gateway base URL; live gateway
 * routing to the Driver service remains a platform dependency (same as Trip today).
 */
interface DriverApiService {
    @POST("driver/trips/{tripId}/accept")
    suspend fun acceptTrip(
        @Path("tripId") tripId: String,
        @retrofit2.http.Header("Authorization") authorization: String,
        @Body body: dev.ridehailing.mobile.data.remote.dto.DriverAcceptRequestDto
    ): Response<dev.ridehailing.mobile.data.remote.dto.DriverAcceptResponseDto>

    @GET("driver-offers/current")
    suspend fun getCurrentOffer(
        @retrofit2.http.Header("Authorization") authorization: String
    ): Response<CurrentDriverOfferResponseDto>

    @POST("rides/{tripId}/reject")
    suspend fun rejectOffer(
        @Path("tripId") tripId: String,
        @retrofit2.http.Header("Authorization") authorization: String,
        @Body body: DriverOfferRejectRequestDto
    ): Response<DriverOfferRejectResponseDto>

    @POST("driver/runtime-operations/query")
    suspend fun queryRuntimeOperations(
        @retrofit2.http.Header("Authorization") authorization: String,
        @Body body: dev.ridehailing.mobile.data.remote.dto.DriverOperationsQueryRequestDto
    ): Response<dev.ridehailing.mobile.data.remote.dto.DriverOperationsQueryResponseDto>

    @POST("driver/session-recoveries")
    suspend fun recoverSession(@Body body: SessionRecoveryRequestDto): Response<SessionGrantDto>

    @GET("driver/session-recoveries/{requestId}")
    suspend fun getSessionRecovery(@Path("requestId") requestId: String): Response<SessionGrantDto>

    @GET("driver/state")
    suspend fun getDriverState(): Response<DriverStateDto>

    /**
     * Authenticated Driver's own profile. A missing row is a 404
     * `DRIVER_PROFILE_NOT_FOUND`; the repository resolves it to "no profile"
     * instead of inventing identity.
     */
    @GET("driver/profile")
    suspend fun getOwnProfile(): Response<DriverSelfProfileDto>

    @POST("driver/go-online")
    suspend fun goOnline(@Body body: GoOnlineRequestDto): Response<DriverStateDto>

    @POST("driver/go-offline")
    suspend fun goOffline(@Body body: GoOfflineRequestDto): Response<DriverStateDto>

    @POST("driver/location")
    suspend fun uploadLocation(@Body body: LocationUploadRequestDto): Response<LocationUploadResponseDto>

    /** Trip-owned gross earnings projection (Driver policy). */
    @GET("driver/earnings/summary")
    suspend fun getEarningsSummary(@Query("days") days: Int): Response<DriverEarningsSummaryDto>

    @GET("driver/earnings/daily")
    suspend fun getDailyEarnings(@Query("days") days: Int): Response<DriverDailyEarningsDto>

    /**
     * Per-trip earnings history for the
     * driver's COMPLETED trips only, keyset-paginated newest-first with an
     * opaque cursor (1..100, default 20). All money fields come from the
     * frozen snapshots + recorded facts; never recomputed client-side.
     */
    @GET("driver/earnings/trips")
    suspend fun getEarningsTrips(
        @Query("limit") limit: Int,
        @Query("cursor") cursor: String?
    ): Response<DriverEarningsTripPageDto>

    /**
     * Trip-owned rating aggregate for the Driver income chip.
     * `average` is null exactly when `count` is zero.
     */
    @GET("driver/rating-summary")
    suspend fun getRatingSummary(): Response<DriverRatingSummaryDto>
}
