package dev.ridehailing.mobile.data.remote.api

import dev.ridehailing.mobile.data.remote.dto.DriverStateDto
import dev.ridehailing.mobile.data.remote.dto.GoOfflineRequestDto
import dev.ridehailing.mobile.data.remote.dto.GoOnlineRequestDto
import dev.ridehailing.mobile.data.remote.dto.LocationUploadRequestDto
import dev.ridehailing.mobile.data.remote.dto.LocationUploadResponseDto
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST

/**
 * Retrofit service boundary for Driver endpoints matching the backend W05 contract
 * (DriverEndpoints.cs). Driver identity is never sent; the backend derives it from
 * auth context. Paths are relative to the configured gateway base URL; live gateway
 * routing to the Driver service remains a platform dependency (same as Trip today).
 */
interface DriverApiService {
    @GET("driver/state")
    suspend fun getDriverState(): Response<DriverStateDto>

    @POST("driver/go-online")
    suspend fun goOnline(@Body body: GoOnlineRequestDto): Response<DriverStateDto>

    @POST("driver/go-offline")
    suspend fun goOffline(@Body body: GoOfflineRequestDto): Response<DriverStateDto>

    @POST("driver/location")
    suspend fun uploadLocation(@Body body: LocationUploadRequestDto): Response<LocationUploadResponseDto>
}
