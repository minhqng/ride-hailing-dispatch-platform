package dev.ridehailing.mobile.data.routing

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST

/** Authenticated Gateway proxy for the Valhalla `route` action. */
interface RoutingApiService {
    @POST("routing/route")
    suspend fun route(@Body body: ValhallaRouteRequestDto): Response<ValhallaRouteResponseDto>
}
