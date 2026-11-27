package dev.ridehailing.mobile.data.auth

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST

/**
 * Production Identity wire contract (`backend/src/Services/Identity`).
 *
 * Login, register and refresh are unauthenticated calls. Logout/session carry
 * an explicit bearer header so this client never depends on the shared
 * credential interceptor (avoiding a refresh loop against auth endpoints).
 */
interface ProductionAuthApi {
    @POST("auth/register")
    suspend fun register(@Body request: RegisterRequestDto): Response<AccountResponseDto>

    @POST("auth/login")
    suspend fun login(@Body request: LoginRequestDto): Response<TokenResponseDto>

    @POST("auth/refresh")
    suspend fun refresh(@Body request: RefreshRequestDto): Response<TokenResponseDto>

    @POST("auth/logout")
    suspend fun logout(@Header("Authorization") authorization: String): Response<Unit>

    @GET("auth/session")
    suspend fun session(@Header("Authorization") authorization: String): Response<SessionResponseDto>
}

@Serializable
data class LoginRequestDto(
    val accountIdentifier: String,
    val password: String
)

@Serializable
data class RegisterRequestDto(
    val accountIdentifier: String,
    val password: String,
    val role: String,
    val displayName: String? = null
)

@Serializable
data class RefreshRequestDto(val refreshToken: String)

@Serializable
data class TokenResponseDto(
    val accessToken: String = "",
    val tokenType: String = "Bearer",
    val expiresAt: String = "",
    val refreshToken: String = "",
    val refreshTokenExpiresAt: String = "",
    val accountId: String = "",
    val role: String = "",
    val driverApproved: Boolean = false,
    val approved: Boolean = false,
    val displayName: String? = null,
    val mfaRequired: Boolean = false,
    val challengeToken: String? = null
)

@Serializable
data class AccountResponseDto(
    val accountId: String = "",
    val role: String = "",
    val approved: Boolean = false,
    val driverApproved: Boolean = false,
    val disabled: Boolean = false,
    val displayName: String? = null,
    val phone: String? = null
)

@Serializable
data class SessionResponseDto(
    val accountId: String = "",
    val role: String = "",
    val driverApproved: Boolean = false,
    val approved: Boolean = false,
    val disabled: Boolean = false,
    val displayName: String? = null,
    val phone: String? = null,
    val expiresAt: String? = null,
    val mfaEnabled: Boolean = false
)

@Serializable
data class ApiErrorDto(
    val code: String = "UNKNOWN",
    val message: String = "Authentication failed."
)
