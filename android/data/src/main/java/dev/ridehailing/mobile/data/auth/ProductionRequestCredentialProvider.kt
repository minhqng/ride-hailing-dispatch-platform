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
 * Standard OkHttp 401 authenticator: obtain one replacement access token from
 * [AuthSessionManager] and replay the request exactly once.
 *
 * Bounds, all of which hold the "no auth bypass, no 401 loop" contract:
 * - the auth endpoints are never replayed through a refresh (a 401 there is
 *   terminal, not a rotation signal);
 * - a request that was already replayed is never replayed again, so a server
 *   that keeps answering 401 cannot produce a loop;
 * - a consumed request body is never replayed, because that would transmit a
 *   corrupted payload;
 * - with no usable credential the call fails closed and the caller keeps its
 *   401.
 *
 * A request can also arrive here with no `Authorization` header at all, which
 * is what happens when [ProductionRequestCredentialProvider] could not read the
 * session while the request was being built. That case is still recoverable and
 * is therefore treated exactly like a stale credential: the manager is asked
 * for a usable token and the request is replayed once with it. Every branch
 * reports one [AuthDiagnostics] reason code so "no refresh was attempted" is
 * distinguishable from "the refresh failed" on a device.
 */
class AuthRefreshAuthenticator(
    private val manager: AuthSessionManager,
    private val onDiagnostic: (String) -> Unit = AuthDiagnostics.defaultSink
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        val request = response.request
        fun skip(reason: String): Request? {
            report(reason)
            return null
        }
        if (request.url.encodedPath.startsWith("/auth/")) return skip(AuthDiagnostics.SKIP_AUTH_ENDPOINT)
        if (responseCount(response) >= 2) return skip(AuthDiagnostics.SKIP_ALREADY_RETRIED)
        if (request.body?.isOneShot() == true) return skip(AuthDiagnostics.SKIP_ONE_SHOT_BODY)

        val stale = request.header("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        // null `stale` = the request carried no credential; the manager then
        // reuses the current token or rotates once, and fails closed if it has
        // neither.
        val replacement = manager.accessTokenAfterUnauthorizedBlocking(stale)
            ?: return skip(AuthDiagnostics.SKIP_NO_CREDENTIAL)
        report(AuthDiagnostics.RETRY_WITH_ROTATED_CREDENTIAL)
        return request.newBuilder()
            .header("Authorization", "Bearer $replacement")
            .build()
    }

    private fun report(code: String) = onDiagnostic(code)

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
