package dev.ridehailing.mobile.data.auth.development

import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * Development-only [AuthRepository] backed by the Identity demo endpoints.
 *
 * Scope and limits (see docs/identity-demo.md):
 * - only constructed by [DevelopmentIdentityDemo], which refuses non-debug transport;
 * - the role always comes from the Identity response, never from local UI state (RHI-019);
 * - logout revokes the server-side demo session, clears the local token, then runs
 *   the existing lifecycle/recovery invalidation hooks in the same order as
 *   DefaultAuthRepository;
 * - a transient `/auth/demo/session` failure keeps the server-issued local
 *   session so a demo does not lose its place on a brief backend restart. A
 *   `401` always clears it.
 */
class DevelopmentAuthRepository internal constructor(
    private val api: DevelopmentIdentityApi,
    private val sessionStore: DevelopmentSessionStore,
    demoPassword: String,
    private val lifecycleInvalidation: (suspend () -> Unit)? = null,
    private val localStateCleanup: (suspend () -> Unit)? = null
) : AuthRepository {

    private val demoPassword: String = demoPassword.also {
        require(it.isNotBlank()) { "A Development identity demo password must be configured." }
    }

    override suspend fun getSessionState(): SessionState {
        val stored = sessionStore.current() ?: return SessionState.Unauthenticated
        return try {
            val response = api.session()
            when {
                response.code() == 401 -> {
                    sessionStore.clear()
                    SessionState.Unauthenticated
                }
                response.isSuccessful -> {
                    val body = response.body()
                    val role = body?.role?.toUserRole()
                    if (body == null || role == null) {
                        sessionStore.clear()
                        SessionState.Unauthenticated
                    } else {
                        sessionStore.save(
                            stored.copy(
                                accountId = body.accountId,
                                role = role,
                                expiresAt = parseExpiry(body.expiresAt) ?: stored.expiresAt
                            )
                        )
                        SessionState.Authenticated(role)
                    }
                }
                // The token was issued by Identity and has not expired locally.
                // Keep it across a transient demo-service failure; the next
                // session call reconciles the authoritative role or a 401.
                else -> SessionState.Authenticated(stored.role)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            SessionState.Authenticated(stored.role)
        }
    }

    override suspend fun login(accountIdentifier: String): Result<UserRole> =
        loginWithPassword(accountIdentifier, demoPassword)

    /**
     * Explicit variant for callers that collect the demo password themselves.
     * The normal [AuthRepository.login] uses the development password supplied
     * when the demo was composed.
     */
    suspend fun loginWithPassword(accountIdentifier: String, password: String): Result<UserRole> {
        if (accountIdentifier.isBlank() || password.isBlank()) {
            return Result.failure(DevelopmentIdentityException("A demo account and password are required."))
        }
        return try {
            val response = api.login(DevelopmentLoginRequestDto(accountIdentifier, password))
            if (!response.isSuccessful) {
                return Result.failure(DevelopmentIdentityException(
                    "Development sign-in failed (HTTP ${response.code()})."
                ))
            }
            val body = response.body()
                ?: return Result.failure(DevelopmentIdentityException(
                    "Development sign-in returned no session."
                ))
            val role = body.role.toUserRole()
                ?: return Result.failure(DevelopmentIdentityException(
                    "Development sign-in returned an unsupported role."
                ))
            val expiresAt = parseExpiry(body.expiresAt)
                ?: return Result.failure(DevelopmentIdentityException(
                    "Development sign-in returned an invalid expiry."
                ))
            if (body.sessionToken.isBlank() || !expiresAt.isAfter(Instant.now())) {
                return Result.failure(DevelopmentIdentityException(
                    "Development sign-in returned a session that is already invalid."
                ))
            }
            sessionStore.save(
                DevelopmentIdentitySession(
                    accountId = body.accountId,
                    role = role,
                    token = body.sessionToken,
                    expiresAt = expiresAt
                )
            )
            Result.success(role)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    override suspend fun logout() {
        // Send the revocation while the credential provider can still read the
        // token. Local sign-out then proceeds even if the demo service is down;
        // the server-side session expires at its issued lifetime in that case.
        if (sessionStore.current() != null) {
            try {
                api.logout()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Local credentials must not survive a sign-out attempt.
            }
        }
        sessionStore.clear()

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

    private fun parseExpiry(value: String): Instant? =
        runCatching { Instant.parse(value) }.getOrNull()
}

private fun String.toUserRole(): UserRole? = when (this) {
    "Rider" -> UserRole.RIDER
    "Driver" -> UserRole.DRIVER
    else -> null
}

class DevelopmentIdentityException(message: String) : Exception(message)
