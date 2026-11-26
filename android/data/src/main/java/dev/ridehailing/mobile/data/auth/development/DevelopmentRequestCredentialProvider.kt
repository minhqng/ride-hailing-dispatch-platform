package dev.ridehailing.mobile.data.auth.development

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
    private val sessionStore: DevelopmentSessionStore
) : RequestCredentialProvider {

    override suspend fun getCredential(): RequestCredential? {
        val session = sessionStore.current() ?: return null
        return RequestCredential(
            headerName = "Authorization",
            headerValue = "Bearer ${session.token}"
        )
    }
}
