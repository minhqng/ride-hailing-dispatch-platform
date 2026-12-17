package dev.ridehailing.mobile.data.remote.api

import dev.ridehailing.mobile.data.remote.dto.DeviceTokenRequest
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.PUT
import retrofit2.http.Path

/**
 * Retrofit boundary for Notification device registration.
 *
 * Contract (backend Notification service): PUT/DELETE
 * `notifications/installations/{installationId}`, Rider/Driver bearer auth,
 * 204 on success, 400/401/403/409 on failure. [installationId] is a UUID and
 * is the caller's installation identity, never an account identity.
 */
interface NotificationApiService {

    @PUT("notifications/installations/{installation}")
    suspend fun register(
        @Path("installation") installationId: String,
        @Body body: DeviceTokenRequest
    ): Response<Unit>

    @DELETE("notifications/installations/{installation}")
    suspend fun unregister(
        @Path("installation") installationId: String
    ): Response<Unit>
}
