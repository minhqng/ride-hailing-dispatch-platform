package dev.ridehailing.mobile.data.driver.offer

import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession

/** Captures the credential for this exact grant, rather than attaching a later account's token. */
interface DriverAcceptAuthority {
    suspend fun authorization(session: DriverAcceptSession): String?
    /** Credential for the current authenticated grant only; never for a selected or remembered session. */
    suspend fun currentAuthorization(): String? = null
    fun addInvalidationListener(listener: () -> Unit): () -> Unit = {}
}

class LifecycleDriverAcceptAuthority(
    private val sessions: SessionProvider,
    private val store: DriverLifecycleSessionStore,
    private val credentials: RequestCredentialProvider
) : DriverAcceptAuthority {
    override suspend fun authorization(session: DriverAcceptSession): String? {
        val authenticatedDriver = SessionState.Authenticated(UserRole.DRIVER)
        if (sessions.getSessionState() != authenticatedDriver) return null

        val current = store.snapshot() ?: return null
        if (current.driverId != session.driverId || current.sessionId != session.sessionId ||
            current.epoch != session.epoch || current.generation != session.generation ||
            !store.isCurrentGrantAuthorized(session.driverId, session.epoch, session.sessionId)) return null

        val credential = credentials.getCredential() ?: return null
        // The supported server ingress uses Authorization; no actor/session header is invented.
        if (!credential.headerName.equals("Authorization", ignoreCase = true) || credential.headerValue.isBlank()) return null
        if (store.snapshot() != current || sessions.getSessionState() != authenticatedDriver ||
            !store.isCurrentGrantAuthorized(session.driverId, session.epoch, session.sessionId)) return null
        return credential.headerValue
    }

    /** Same checks as [authorization], bound to whichever grant is current right now. */
    override suspend fun currentAuthorization(): String? {
        val authenticatedDriver = SessionState.Authenticated(UserRole.DRIVER)
        if (sessions.getSessionState() != authenticatedDriver) return null

        val current = store.snapshot() ?: return null
        if (!store.isCurrentGrantAuthorized(current.driverId, current.epoch, current.sessionId)) return null

        val credential = credentials.getCredential() ?: return null
        if (!credential.headerName.equals("Authorization", ignoreCase = true) || credential.headerValue.isBlank()) return null
        if (store.snapshot() != current || sessions.getSessionState() != authenticatedDriver ||
            !store.isCurrentGrantAuthorized(current.driverId, current.epoch, current.sessionId)) return null
        return credential.headerValue
    }

    override fun addInvalidationListener(listener: () -> Unit): () -> Unit = store.addInvalidationListener { listener() }
}
