package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.domain.auth.AuthException
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import retrofit2.Response
import java.time.Instant

/**
 * Single owner of persisted tokens and the refresh rotation.
 *
 * `refreshMutex` serializes refreshes so parallel 401s (and a proactive
 * refresh) cannot race and consume the same single-use refresh token. A
 * caller that lost the race observes a different current access token and
 * reuses it instead of rotating again.
 */
class AuthSessionManager(
    private val tokenStore: AuthTokenStore,
    private val api: ProductionAuthApi,
    private val now: () -> Instant = { Instant.now() }
) {
    private val refreshMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun current(): AuthTokens? = tokenStore.read()

    suspend fun save(tokens: AuthTokens) = tokenStore.save(tokens)

    suspend fun clear() = tokenStore.clear()

    /**
     * Best-effort proactive refresh. Returns null for a network/5xx failure
     * without clearing tokens (the session may still be recoverable); a 401
     * or an expired refresh token clears local state.
     */
    suspend fun refresh(staleAccessToken: String? = null): AuthTokens? = refreshMutex.withLock {
        val stored = tokenStore.read() ?: return@withLock null
        if (staleAccessToken != null && stored.accessToken != staleAccessToken) {
            return@withLock stored
        }
        if (stored.isRefreshExpired(now())) {
            tokenStore.clear()
            return@withLock null
        }

        val response = try {
            api.refresh(RefreshRequestDto(stored.refreshToken))
        } catch (_: Exception) {
            return@withLock null
        }

        if (!response.isSuccessful) {
            if (response.code() == 401 || response.code() == 400) tokenStore.clear()
            return@withLock null
        }

        val body = response.body() ?: return@withLock null
        val refreshed = body.toAuthTokens(fallback = stored) ?: return@withLock null
        tokenStore.save(refreshed)
        refreshed
    }

    /**
     * Refreshes only if [staleAccessToken] is still the current token and
     * returns the replacement access token for an OkHttp retry.
     */
    suspend fun accessTokenAfterUnauthorized(staleAccessToken: String): String? {
        val current = tokenStore.read()
        if (current != null && current.accessToken != staleAccessToken) {
            return current.accessToken
        }
        return refresh(staleAccessToken)?.accessToken
    }

    /** OkHttp authenticators are synchronous; this runs on the network thread. */
    fun accessTokenAfterUnauthorizedBlocking(staleAccessToken: String): String? =
        runBlocking { accessTokenAfterUnauthorized(staleAccessToken) }

    /** Attaches a usable access token, refreshing once when it has expired. */
    suspend fun credentialAccessToken(): String? {
        val stored = tokenStore.read() ?: run {
            runCatching { android.util.Log.w("AuthRefresh", "attach skipped: no stored tokens") }
            return null
        }
        if (!stored.isAccessExpired(now())) return stored.accessToken
        runCatching { android.util.Log.w("AuthRefresh", "access token expired; refreshing before attach") }
        // Expired: refresh, and if the refresh could not produce a token, still attach
        // the expired one so the server's own 401 is the single source of truth and the
        // OkHttp authenticator gets its one chance to rotate.
        return refresh(stored.accessToken)?.accessToken ?: stored.accessToken
    }

    internal fun parseError(response: Response<*>, fallbackCode: String): AuthException {
        val body = response.errorBody()?.string()
        val parsed = runCatching { json.decodeFromString<ApiErrorDto>(body.orEmpty()) }.getOrNull()
        val code = parsed?.code?.takeIf { it.isNotBlank() } ?: when (response.code()) {
            400 -> "INVALID_REQUEST"
            401 -> fallbackCode
            409 -> "ACCOUNT_EXISTS"
            423 -> "ACCOUNT_DISABLED"
            429 -> "TOO_MANY_ATTEMPTS"
            else -> "AUTH_UNAVAILABLE"
        }
        val message = parsed?.message?.takeIf { it.isNotBlank() } ?: when (code) {
            "INVALID_CREDENTIALS" -> "The account identifier or password is invalid."
            "TOO_MANY_ATTEMPTS", "RATE_LIMITED" -> "Too many attempts. Try again later."
            "ACCOUNT_DISABLED" -> "This account is disabled."
            "ACCOUNT_EXISTS" -> "The account already exists."
            else -> "Authentication is unavailable."
        }
        return AuthException(code, message)
    }
}

internal fun TokenResponseDto.toAuthTokens(fallback: AuthTokens? = null): AuthTokens? {
    val accessExpiry = expiresAt.toInstantOrNull() ?: return null
    val refreshExpiry = refreshTokenExpiresAt.toInstantOrNull() ?: return null
    val parsedRole = role.toUserRole() ?: fallback?.role ?: return null
    if (accessToken.isBlank() || refreshToken.isBlank() || accountId.isBlank()) return null
    return AuthTokens(
        accessToken = accessToken,
        refreshToken = refreshToken,
        accessExpiresAt = accessExpiry,
        refreshExpiresAt = refreshExpiry,
        accountId = accountId,
        role = parsedRole,
        driverApproved = driverApproved || approved,
        displayName = displayName ?: fallback?.displayName
    )
}

internal fun String.toUserRole(): UserRole? = when (this) {
    "Rider", UserRole.RIDER.name -> UserRole.RIDER
    "Driver", UserRole.DRIVER.name -> UserRole.DRIVER
    else -> null
}

internal fun String.toInstantOrNull(): Instant? =
    runCatching { Instant.parse(this) }.getOrNull()
