package dev.ridehailing.mobile.data.auth.development

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST

/**
 * Development-only Identity wire contract. See docs/identity-demo.md.
 * The parent must point this contract at the Identity service's demo port;
 * it is not part of the production API surface.
 */
interface DevelopmentIdentityApi {
    @POST("auth/demo/login")
    suspend fun login(@Body request: DevelopmentLoginRequestDto): Response<DevelopmentLoginResponseDto>

    @GET("auth/demo/session")
    suspend fun session(): Response<DevelopmentSessionResponseDto>

    @POST("auth/demo/logout")
    suspend fun logout(): Response<Unit>
}

@Serializable
data class DevelopmentLoginRequestDto(
    val accountIdentifier: String,
    val password: String
)

@Serializable
data class DevelopmentLoginResponseDto(
    val accountId: String,
    val role: String,
    val sessionToken: String,
    val expiresAt: String
)

@Serializable
data class DevelopmentSessionResponseDto(
    val accountId: String,
    val role: String,
    val expiresAt: String
)
