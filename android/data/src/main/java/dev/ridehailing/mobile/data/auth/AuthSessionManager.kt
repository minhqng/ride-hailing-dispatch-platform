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
 *
 * [onDiagnostic] receives one bounded reason code per lifecycle decision
 * ([AuthDiagnostics]); it never receives token material, so an operator can
 * tell "no refresh was attempted" from "the refresh failed" without the log
 * ever carrying a credential. [now] stays the last parameter so every existing
 * `AuthSessionManager(store, api) { clock }` call keeps binding its trailing
 * lambda to the clock rather than to this sink.
 */
class AuthSessionManager(
    private val tokenStore: AuthTokenStore,
    private val api: ProductionAuthApi,
    private val onDiagnostic: (String) -> Unit = AuthDiagnostics.defaultSink,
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
        val stored = tokenStore.read()
        if (stored == null) {
            report(AuthDiagnostics.REFRESH_NO_SESSION)
            return@withLock null
        }
        if (staleAccessToken != null && stored.accessToken != staleAccessToken) {
            return@withLock stored
        }
        if (stored.isRefreshExpired(now())) {
            tokenStore.clear()
            report(AuthDiagnostics.REFRESH_CREDENTIAL_EXPIRED)
            return@withLock null
        }

        val response = try {
            api.refresh(RefreshRequestDto(stored.refreshToken))
        } catch (_: Exception) {
            report(AuthDiagnostics.REFRESH_TRANSPORT_FAILED)
            return@withLock null
        }

        if (!response.isSuccessful) {
            if (response.code() == 401 || response.code() == 400) tokenStore.clear()
            report(AuthDiagnostics.refreshRejected(response.code()))
            return@withLock null
        }

        val body = response.body()
        if (body == null) {
            report(AuthDiagnostics.REFRESH_UNUSABLE_RESPONSE)
            return@withLock null
        }
        val refreshed = body.toAuthTokens(fallback = stored)
        if (refreshed == null) {
            report(AuthDiagnostics.REFRESH_UNUSABLE_RESPONSE)
            return@withLock null
        }
        tokenStore.save(refreshed)
        report(AuthDiagnostics.REFRESH_ROTATED)
        refreshed
    }

    /**
     * Refreshes only if [staleAccessToken] is still the current token and
     * returns the replacement access token for an OkHttp retry.
     *
     * A null [staleAccessToken] means the request reached the server with no
     * `Authorization` header at all, which happens when the credential provider
     * could not read the session while the request was being built
     * ([credentialAccessToken] returns null, e.g. on a token-store read
     * failure). The server's 401 for that request is recoverable: any usable
     * token is strictly better than none, so the current token is reused when it
     * is still valid and the single sanctioned rotation runs when it is not.
     * Reusing before rotating is what keeps a burst of such 401s from spending
     * the single-use refresh token more than once.
     */
    suspend fun accessTokenAfterUnauthorized(staleAccessToken: String?): String? {
        val current = tokenStore.read()
        if (staleAccessToken == null) {
            if (current == null) {
                report(AuthDiagnostics.REFRESH_NO_SESSION)
                return null
            }
            if (!current.isAccessExpired(now())) return current.accessToken
            // Passing the observed token keeps the rotation de-duplicated by the
            // mutex: a concurrent caller that already rotated wins the staleness
            // comparison inside refresh() and costs no second rotation.
            return refresh(current.accessToken)?.accessToken
        }
        if (current != null && current.accessToken != staleAccessToken) {
            return current.accessToken
        }
        return refresh(staleAccessToken)?.accessToken
    }

    /** OkHttp authenticators are synchronous; this runs on the network thread. */
    fun accessTokenAfterUnauthorizedBlocking(staleAccessToken: String?): String? =
        runBlocking { accessTokenAfterUnauthorized(staleAccessToken) }

    /** Attaches a usable access token, refreshing once when it has expired. */
    suspend fun credentialAccessToken(): String? {
        val stored = tokenStore.read() ?: run {
            report(AuthDiagnostics.ATTACH_NO_SESSION)
            return null
        }
        if (!stored.isAccessExpired(now())) return stored.accessToken
        report(AuthDiagnostics.ATTACH_EXPIRED_REFRESHING)
        // Expired: refresh, and if the refresh could not produce a token, still attach
        // the expired one so the server's own 401 is the single source of truth and the
        // OkHttp authenticator gets its one chance to rotate.
        val refreshed = refresh(stored.accessToken)?.accessToken
        if (refreshed == null) {
            report(AuthDiagnostics.ATTACH_EXPIRED_FALLBACK)
            return stored.accessToken
        }
        return refreshed
    }

    private fun report(code: String) = onDiagnostic(code)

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
