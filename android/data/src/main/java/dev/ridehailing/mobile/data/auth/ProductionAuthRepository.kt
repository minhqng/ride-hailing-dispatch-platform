package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.domain.auth.AccountProfile
import dev.ridehailing.mobile.domain.auth.AccountProfileUpdate
import dev.ridehailing.mobile.domain.auth.AuthException
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.AuthSession
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/**
 * Production [AuthRepository] backed by the Identity service.
 *
 * Behaviour:
 * - Login and registration persist only server-issued access/refresh tokens.
 * - Session restore validates the refresh lifetime and refreshes once when
 *   the access token has expired, so process death does not force a password.
 * - A pending Driver is reported as [SessionState.Unauthenticated] on
 *   purpose: navigation and driver commands stay fail-closed while the Auth
 *   screen shows the waiting-for-approval state.
 * - Logout revokes the server session, clears tokens, then runs the lifecycle
 *   and recovery cleanup hooks in the same order as the previous owner.
 */
class ProductionAuthRepository(
    private val api: ProductionAuthApi,
    private val manager: AuthSessionManager,
    private val lifecycleInvalidation: (suspend () -> Unit)? = null,
    private val localStateCleanup: (suspend () -> Unit)? = null,
    private val preClearCleanup: (suspend () -> Unit)? = null,
    private val now: () -> Instant = { Instant.now() }
) : AuthRepository {

    override suspend fun getSessionState(): SessionState {
        val tokens = manager.current() ?: return SessionState.Unauthenticated
        if (tokens.isRefreshExpired(now())) {
            manager.clear()
            return SessionState.Unauthenticated
        }

        var effective = if (tokens.isAccessExpired(now())) {
            manager.refresh(tokens.accessToken) ?: return SessionState.Unauthenticated
        } else {
            tokens
        }

        // Validate the live session so a revoked/disabled account cannot keep
        // navigating on an unexpired signed token. A transport failure falls
        // back to the signed token (offline tolerance).
        var validation = probeSession(effective.accessToken)
        if (validation?.code() == 401) {
            // A 401 here only says the presented access token was not accepted;
            // it is not proof that the session is revoked. The probe path is
            // under /auth/, which the transport authenticator deliberately
            // skips so a refresh can never recurse, so this is the only place
            // that can recover an access token rejected at a boundary the
            // expiry check did not predict (clock skew, a token that expired in
            // flight, or a rotation the process never observed). Attempt the
            // single sanctioned rotation and judge the retried answer: clearing
            // here instead would destroy a session whose refresh credential is
            // still valid, which no later request can undo.
            val rotated = manager.refresh(effective.accessToken)
                ?: return SessionState.Unauthenticated
            effective = rotated
            validation = probeSession(effective.accessToken)
            if (validation?.code() == 401) {
                // The rotation produced a credential the server also refuses, so
                // the session really is gone: fail closed.
                manager.clear()
                return SessionState.Unauthenticated
            }
        }
        val session = validation?.takeIf { it.isSuccessful }?.body()
        if (session != null) {
            if (session.disabled) {
                manager.clear()
                return SessionState.Unauthenticated
            }
            val role = session.role.toUserRole() ?: effective.role
            val approved = session.driverApproved || session.approved
            if (role == UserRole.DRIVER && !approved) {
                return SessionState.Unauthenticated
            }
            if (role == UserRole.DRIVER && !effective.driverApproved) {
                // The already-issued access token still carries the stale
                // driverApproved=false claim. Rotate once so subsequent Driver
                // requests present an approved token; fail closed if the
                // refresh cannot complete.
                val refreshed = manager.refresh(effective.accessToken)
                    ?: return SessionState.Unauthenticated
                return SessionState.Authenticated(refreshed.role)
            }
            return SessionState.Authenticated(role)
        }

        // Offline/5xx: trust only the signed token; a pending Driver still
        // stays fail-closed because approval cannot be confirmed.
        if (effective.role == UserRole.DRIVER && !effective.driverApproved) {
            return SessionState.Unauthenticated
        }
        return SessionState.Authenticated(effective.role)
    }

    /**
     * Live-session probe. Returns null for a transport failure, which callers
     * treat as offline tolerance rather than as a verdict on the session.
     */
    private suspend fun probeSession(accessToken: String): retrofit2.Response<SessionResponseDto>? = try {
        api.session("Bearer $accessToken")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /**
     * Bearer for authenticated profile calls. Mirrors [getSessionState]: the
     * stored access token is used as-is and rotated only when it has expired, so
     * a profile read/write never starts a refresh loop of its own.
     */
    private suspend fun activeBearer(): String? {
        val tokens = manager.current() ?: return null
        if (tokens.isRefreshExpired(now())) return null
        val effective = if (tokens.isAccessExpired(now())) {
            manager.refresh(tokens.accessToken) ?: return null
        } else {
            tokens
        }
        return effective.accessToken
    }

    override suspend fun readProfile(): Result<AccountProfile> = try {
        val bearer = activeBearer()
            ?: return Result.failure(
                AuthException("UNAUTHENTICATED", "The session is missing or expired.")
            )
        val response = api.session("Bearer $bearer")
        if (!response.isSuccessful) {
            Result.failure(manager.parseError(response, "PROFILE_UNAVAILABLE"))
        } else {
            val body = response.body()
                ?: return Result.failure(
                    AuthException("INVALID_RESPONSE", "Profile read returned no account.")
                )
            if (body.disabled) {
                Result.failure(AuthException("ACCOUNT_DISABLED", "This account is disabled."))
            } else {
                Result.success(body.toProfile("PROFILE_UNAVAILABLE"))
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(
            AuthException(
                "NETWORK_UNAVAILABLE",
                error.message ?: "The identity service is unavailable."
            )
        )
    }

    override suspend fun updateProfile(update: AccountProfileUpdate): Result<AccountProfile> {
        if (!update.hasChanges) {
            return Result.failure(
                AuthException("INVALID_REQUEST", "There is nothing to update.")
            )
        }
        // The wire body must distinguish "omit" from "clear", which a nullable
        // data-class default cannot express once defaults are elided. Building
        // the object explicitly keeps an absent field absent and an explicit
        // clear a real JSON null.
        val body = buildJsonObject {
            if (update.displayName != null) {
                put("displayName", JsonPrimitive(update.displayName))
            } else if (update.clearDisplayName) {
                put("displayName", JsonNull)
            }
            if (update.phone != null) {
                put("phone", JsonPrimitive(update.phone))
            } else if (update.clearPhone) {
                put("phone", JsonNull)
            }
        }
        return try {
            var bearer = activeBearer()
                ?: return Result.failure(
                    AuthException("UNAUTHENTICATED", "The session is missing or expired.")
                )
            var response = api.updateProfile("Bearer $bearer", body)
            if (response.code() == 401) {
                // Same single sanctioned rotation as the session probe: a 401
                // says the presented token was refused, not that the session is
                // gone. Fail closed if the retried credential is refused too.
                val rotated = manager.refresh(
                    manager.current()?.accessToken ?: return Result.failure(
                        AuthException("UNAUTHENTICATED", "The session is missing or expired.")
                    )
                ) ?: return Result.failure(
                    AuthException("UNAUTHENTICATED", "The session has ended; sign in again.")
                )
                bearer = rotated.accessToken
                response = api.updateProfile("Bearer $bearer", body)
            }
            if (!response.isSuccessful) {
                return Result.failure(manager.parseError(response, "PROFILE_UPDATE_FAILED"))
            }
            val account = response.body()
                ?: return Result.failure(
                    AuthException("INVALID_RESPONSE", "Profile update returned no account.")
                )
            Result.success(account.toProfile("PROFILE_UPDATE_FAILED"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(
                AuthException(
                    "NETWORK_UNAVAILABLE",
                    error.message ?: "The identity service is unavailable."
                )
            )
        }
    }

    override suspend fun isDriverApprovalPending(): Boolean {
        val tokens = manager.current() ?: return false
        return tokens.role == UserRole.DRIVER &&
            !tokens.driverApproved &&
            !tokens.isRefreshExpired(now())
    }

    override suspend fun login(accountIdentifier: String): Result<UserRole> =
        Result.failure(
            AuthException(
                "PASSWORD_REQUIRED",
                "A password is required to sign in."
            )
        )

    override suspend fun login(
        accountIdentifier: String,
        password: String
    ): Result<AuthSession> {
        if (accountIdentifier.isBlank() || password.isBlank()) {
            return Result.failure(
                AuthException("INVALID_REQUEST", "Enter your account and password.")
            )
        }
        val response = try {
            api.login(LoginRequestDto(accountIdentifier.trim(), password))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return Result.failure(
                AuthException(
                    "NETWORK_UNAVAILABLE",
                    error.message ?: "The authentication service is unavailable."
                )
            )
        }
        if (!response.isSuccessful) {
            return Result.failure(manager.parseError(response, "INVALID_CREDENTIALS"))
        }
        val body = response.body()
            ?: return Result.failure(
                AuthException("INVALID_RESPONSE", "Sign-in returned no session.")
            )
        if (body.mfaRequired) {
            return Result.failure(
                AuthException("MFA_REQUIRED", "This account requires a verification code.")
            )
        }
        val tokens = body.toAuthTokens()
            ?: return Result.failure(
                AuthException("INVALID_RESPONSE", "Sign-in returned an invalid session.")
            )
        manager.save(tokens)
        return Result.success(tokens.toSession())
    }

    override suspend fun register(
        accountIdentifier: String,
        password: String,
        role: UserRole,
        displayName: String?
    ): Result<AuthSession> {
        val identifier = accountIdentifier.trim()
        val trimmedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
        if (identifier.isBlank() || password.isBlank()) {
            return Result.failure(
                AuthException("INVALID_REQUEST", "Enter your account and password.")
            )
        }
        if (password.length < 8) {
            return Result.failure(
                AuthException("INVALID_REQUEST", "Password must contain at least 8 characters.")
            )
        }
        val response = try {
            api.register(
                RegisterRequestDto(
                    accountIdentifier = identifier,
                    password = password,
                    role = if (role == UserRole.DRIVER) "Driver" else "Rider",
                    displayName = trimmedName
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return Result.failure(
                AuthException(
                    "NETWORK_UNAVAILABLE",
                    error.message ?: "The authentication service is unavailable."
                )
            )
        }
        if (!response.isSuccessful) {
            return Result.failure(manager.parseError(response, "REGISTRATION_FAILED"))
        }

        // The register endpoint creates the account; a normal login then
        // issues the first token pair, including the driver approval flag.
        return login(identifier, password)
    }

    override suspend fun logout() {
        var tokens = manager.current()
        if (tokens != null && tokens.isAccessExpired(now())) {
            // Revocation needs a live bearer. Refresh once when possible so
            // an expired access token does not leave the server session open.
            tokens = manager.refresh(tokens.accessToken) ?: tokens
        }
        // FCM unregistration is authenticated; it must run while the bearer
        // still exists. Failures are best effort and never block sign-out.
        try {
            preClearCleanup?.invoke()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
        if (tokens != null) {
            try {
                api.logout("Bearer ${tokens.accessToken}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Local credentials must not survive a sign-out attempt even
                // when the server is unreachable; the server session expires.
            }
        }
        manager.clear()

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

private fun SessionResponseDto.toProfile(fallbackCode: String): AccountProfile =
    profileFrom(
        fallbackCode = fallbackCode,
        accountId = accountId,
        role = role,
        displayName = displayName,
        phone = phone,
        approved = approved,
        driverApproved = driverApproved,
        disabled = disabled
    )

private fun AccountResponseDto.toProfile(fallbackCode: String): AccountProfile =
    profileFrom(
        fallbackCode = fallbackCode,
        accountId = accountId,
        role = role,
        displayName = displayName,
        phone = phone,
        approved = approved,
        driverApproved = driverApproved,
        disabled = disabled
    )

private fun profileFrom(
    fallbackCode: String,
    accountId: String,
    role: String,
    displayName: String?,
    phone: String?,
    approved: Boolean,
    driverApproved: Boolean,
    disabled: Boolean
): AccountProfile {
    val parsedRole = role.toUserRole()
        ?: throw AuthException(fallbackCode, "The identity service returned an unknown role.")
    return AccountProfile(
        accountId = accountId,
        role = parsedRole,
        displayName = displayName?.takeIf { it.isNotBlank() },
        phone = phone?.takeIf { it.isNotBlank() },
        approved = approved || driverApproved,
        disabled = disabled
    )
}

private fun AuthTokens.toSession() = AuthSession(
    accountId = accountId,
    role = role,
    driverApproved = driverApproved,
    displayName = displayName
)
