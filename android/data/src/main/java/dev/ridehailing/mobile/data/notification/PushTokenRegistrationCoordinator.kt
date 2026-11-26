package dev.ridehailing.mobile.data.notification

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Binds this installation's current push token to the Notification authority.
 *
 * Call [register] after login and whenever a token becomes available, and
 * [unregister] before clearing local session state on logout. Calls are
 * serialized by a [Mutex], so concurrent login/token events cannot interleave
 * PUT and DELETE. Registration is idempotent in-process: a token already
 * accepted by [DeviceTokenRegistrar] is not sent again, while a changed token
 * is PUT as a refresh. Failed registrations are not cached, so the next
 * [register] retries them.
 *
 * A missing or blank token is a local no-op (success, no HTTP request): absence
 * of a provider token is not an authorization failure and must not block login.
 *
 * The token is never logged or included in a failure message. This class has no
 * Firebase dependency.
 */
class PushTokenRegistrationCoordinator(
    private val installationId: String,
    private val tokenSource: PushTokenSource,
    private val registrar: DeviceTokenRegistrar
) {
    private val mutex = Mutex()
    private var registeredToken: String? = null

    /** Registers or refreshes the provider's current token. */
    suspend fun register(): Result<Unit> = mutex.withLock {
        val token = tokenSource.currentToken()
        if (token.isNullOrBlank()) Result.success(Unit) else registerLocked(token)
    }

    /**
     * Handles a token reported by the provider (for example
     * `FirebaseMessagingService.onNewToken`) without another [currentToken] read.
     */
    suspend fun onTokenRefresh(token: String?): Result<Unit> {
        if (token.isNullOrBlank()) return Result.success(Unit)
        return mutex.withLock { registerLocked(token) }
    }

    /**
     * Unregisters this installation for the signed-in account. Always sends
     * DELETE (idempotent by backend contract), because a previous process may
     * have registered a token this instance never saw; only a successful
     * unregister clears the duplicate-token guard.
     */
    suspend fun unregister(): Result<Unit> = mutex.withLock {
        registrar.unregister(installationId).also { result ->
            if (result.isSuccess) registeredToken = null
        }
    }

    private suspend fun registerLocked(token: String): Result<Unit> {
        if (token == registeredToken) return Result.success(Unit)
        return registrar.register(installationId, token).also { result ->
            if (result.isSuccess) registeredToken = token
        }
    }
}
