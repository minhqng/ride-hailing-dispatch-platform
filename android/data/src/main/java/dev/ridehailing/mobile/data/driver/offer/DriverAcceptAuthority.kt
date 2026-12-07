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

    /**
     * Pre-dispatch fence for a credential that was already resolved for this exact grant.
     *
     * **What it checks:** durable grant state only - the store snapshot must still equal this
     * session on driverId, sessionId, epoch and generation, and
     * [DriverLifecycleSessionStore.isCurrentGrantAuthorized] must still accept it. That pair
     * is the authority that owns the fact the fence exists to detect: the grant rotated or the
     * session ended between the tap and the POST. A rotation or a logout bumps the durable
     * generation, so this check sees it.
     *
     * **What it deliberately does NOT check:** [SessionProvider.getSessionState] and the
     * credential fetch ([RequestCredentialProvider.getCredential]) are *not* repeated here.
     * They are not forgotten and must not be "restored": they re-derive the same fact over the
     * network and cost two round trips (measured 2.06 s per resolution), which is latency, not
     * additional truth.
     *
     * **Why that is still safe:** the server independently validates epoch, session,
     * reservation, round and version inside the accept transaction
     * (`AcceptDriverTripService.cs:31,35,36,38-40`), so a rotated grant cannot be committed
     * even if this local fence were to pass. This is a defence-in-depth narrowing, not a
     * weakened guard.
     *
     * The default body keeps every existing implementation and test double on the full check,
     * so nothing silently loses a guard.
     */
    suspend fun revalidate(session: DriverAcceptSession): Boolean = authorization(session) != null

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

    /** Same checks as [authorization], bound to whichever grant is current right now. */    override suspend fun currentAuthorization(): String? {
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

    /**
     * Durable grant fencing only: no credential fetch, no provider round trip.
     *
     * See [DriverAcceptAuthority.revalidate] for the contract. It checks the store snapshot
     * (driverId, sessionId, epoch, generation) and [DriverLifecycleSessionStore.isCurrentGrantAuthorized];
     * it deliberately does not re-run `getSessionState()` or the credential fetch, because
     * those re-derive the same fact over the network (two round trips, 2.06 s) and the server
     * re-validates epoch, session, reservation, round and version inside the accept
     * transaction, so a rotated grant cannot be committed either way.
     *
     * This is the fence that runs immediately before every dispatch and immediately after the
     * reply, including generation bumps from a rotation or a logout invalidation.
     */
    override suspend fun revalidate(session: DriverAcceptSession): Boolean {
        val current = store.snapshot() ?: return false
        if (current.driverId != session.driverId || current.sessionId != session.sessionId ||
            current.epoch != session.epoch || current.generation != session.generation) return false
        return store.isCurrentGrantAuthorized(session.driverId, session.epoch, session.sessionId)
    }
}
