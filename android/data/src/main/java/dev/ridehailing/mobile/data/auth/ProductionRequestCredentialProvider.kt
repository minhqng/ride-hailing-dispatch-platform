package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.client.DriverSessionHeaders
import dev.ridehailing.mobile.data.remote.client.RequestCredential
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/**
 * Attaches the current production bearer token. Expired access tokens are
 * refreshed once before the request; a server-side 401 is handled by
 * [AuthRefreshAuthenticator].
 */
class ProductionRequestCredentialProvider(
    private val manager: AuthSessionManager,
    private val lifecycleSessionStore: DriverLifecycleSessionStore? = null
) : RequestCredentialProvider {

    override suspend fun getCredential(): RequestCredential? {
        val token = manager.credentialAccessToken() ?: return null
        return RequestCredential("Authorization", "Bearer $token")
    }

    override suspend fun getAdditionalHeaders(): Map<String, String> {
        val grant = runCatching { lifecycleSessionStore?.snapshot() }.getOrNull() ?: return emptyMap()
        return mapOf(
            DriverSessionHeaders.EPOCH to grant.epoch.toString(),
            DriverSessionHeaders.SESSION_ID to grant.sessionId
        )
    }
}

/**
 * Standard OkHttp 401 authenticator: refresh the single-use refresh token and
 * replay the request exactly once. It deliberately ignores auth endpoints and
 * non-replayable bodies and gives up after one retry to avoid loops.
 */
class AuthRefreshAuthenticator(
    private val manager: AuthSessionManager
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        val request = response.request
        // Bounded diagnostic: which reason, if any, stops the single refresh attempt.
        // Never logs token material, headers or bodies.
        fun skip(reason: String): Request? {
            runCatching { android.util.Log.w("AuthRefresh", "refresh skipped: $reason") }
            return null
        }
        if (request.url.encodedPath.startsWith("/auth/")) return skip("auth-endpoint")
        if (responseCount(response) >= 2) return skip("already-retried")
        if (request.body?.isOneShot() == true) return skip("one-shot-body")

        val stale = request.header("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val replacement = manager.accessTokenAfterUnauthorizedBlocking(stale)
            ?: return skip("refresh-returned-null")
        runCatching { android.util.Log.w("AuthRefresh", "refresh produced a replacement token") }
        return request.newBuilder()
            .header("Authorization", "Bearer $replacement")
            .build()
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}
