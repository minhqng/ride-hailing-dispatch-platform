package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole

/**
 * Production implementation of [AuthRepository] (D-W03-03, D-W03-04).
 *
 * Rules:
 * - Fails closed to [SessionState.Unauthenticated] while Member C's Identity wire contract is pending.
 * - Strictly avoids local role fabrication (RHI-019).
 * - User-facing error message describes the unavailable capability truthfully without leaking internal team schedules.
 * - Logout (docs/00 §524) clears the local session and, when a durable
 *   Driver lifecycle session store is wired, invalidates its lifecycle
 *   generation (D-W09-05 account-switch boundary) so stale account callbacks
 *   can no longer acquire a command identity. It never mutates Trip or
 *   Driver business state.
 */
class DefaultAuthRepository(
    private val sessionStorage: SessionStorage = DefaultSessionStorage(),
    private val lifecycleInvalidation: (suspend () -> Unit)? = null
) : AuthRepository {

    override suspend fun getSessionState(): SessionState {
        return SessionState.Unauthenticated
    }

    override suspend fun login(accountIdentifier: String): Result<UserRole> {
        return Result.failure(
            Exception("Authentication service is currently unavailable.")
        )
    }

    override suspend fun logout() {
        sessionStorage.clearSession()
        lifecycleInvalidation?.invoke()
    }
}
