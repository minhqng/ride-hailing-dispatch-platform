package dev.ridehailing.mobile.data.auth.development

import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.client.DriverSessionHeaders
import dev.ridehailing.mobile.data.remote.client.RequestCredential
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider

/**
 * Attaches the Development-only Identity demo token to outgoing requests.
 *
 * Returns `null` when there is no live session, so the existing
 * CredentialInterceptor leaves the request untouched and fail-closed behavior
 * is preserved after logout or expiry.
 */
class DevelopmentRequestCredentialProvider(
    private val sessionStore: DevelopmentSessionStore,
    private val lifecycleSessionStore: DriverLifecycleSessionStore? = null
) : RequestCredentialProvider {

    override suspend fun getCredential(): RequestCredential? {
        val session = sessionStore.current() ?: return null
        return RequestCredential(
            headerName = "Authorization",
            headerValue = "Bearer ${session.token}"
        )
    }

    override suspend fun getAdditionalHeaders(): Map<String, String> {
        val grant = runCatching { lifecycleSessionStore?.snapshot() }.getOrNull() ?: return emptyMap()
        return mapOf(
            DriverSessionHeaders.EPOCH to grant.epoch.toString(),
            DriverSessionHeaders.SESSION_ID to grant.sessionId
        )
    }
}
