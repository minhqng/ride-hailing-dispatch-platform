package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlin.coroutines.cancellation.CancellationException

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
 * - Logout also clears non-authoritative recovery/presentation hints when a
 *   cleanup hook is wired. Those hints are device-global, so leaving them
 *   behind would let a later account observe the previous account's recovery
 *   pointer or role hint. The auth repository stays the single owner of
 *   sign-out side effects; presentation callers never clear them directly.
 */
class DefaultAuthRepository(
    private val sessionStorage: SessionStorage = DefaultSessionStorage(),
    private val lifecycleInvalidation: (suspend () -> Unit)? = null,
    private val localStateCleanup: (suspend () -> Unit)? = null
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
        // Attempt every local invalidation even if one fails: stale durable
        // identity and stale recovery hints are independent leak surfaces.
        // Surface the first failure so the caller keeps the UI fenced and
        // offers an explicit retry instead of reporting false success.
        var failure: Exception? = null
        try {
            lifecycleInvalidation?.invoke()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = error
        }
        try {
            localStateCleanup?.invoke()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (failure == null) failure = error
        }
        failure?.let { throw it }
    }
}
