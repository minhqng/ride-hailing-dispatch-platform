package dev.ridehailing.mobile.data.scheduled

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

/** Rider-authenticated scheduled-ride endpoints on the Trip gateway. */
interface ScheduledRideApiService {
    @POST("rides/scheduled")
    suspend fun createScheduledRide(
        @Body body: CreateScheduledRideRequestDto
    ): Response<ScheduledRideDto>

    @GET("rides/scheduled")
    suspend fun getScheduledRides(): Response<List<ScheduledRideDto>>

    /** Cancellation acknowledgement; the body is not consumed. */
    @POST("rides/scheduled/{scheduledRideId}/cancel")
    suspend fun cancelScheduledRide(
        @Path("scheduledRideId") scheduledRideId: String
    ): Response<ResponseBody>
}
