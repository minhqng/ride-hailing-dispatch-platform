package dev.ridehailing.mobile.domain.auth

/**
 * Authoritative result of a successful sign-in or registration.
 *
 * [driverApproved] is server-issued. A Driver account may authenticate while
 * pending operator approval, but the client must not enter driver operations
 * until this flag is true. Never infer it locally from a role or UI choice.
 */
data class AuthSession(
    val accountId: String,
    val role: UserRole,
    val driverApproved: Boolean = true,
    val displayName: String? = null
)

/**
 * Typed authentication failure. [code] mirrors the Identity error code
 * (`INVALID_CREDENTIALS`, `ACCOUNT_DISABLED`, `TOO_MANY_ATTEMPTS`,
 * `ACCOUNT_EXISTS`, `RATE_LIMITED`, `NETWORK_UNAVAILABLE`, ...).
 */
class AuthException(
    val code: String,
    override val message: String
) : Exception(message)

/**
 * Domain port for authentication and session management (docs/04 §W3, docs/05D §7.2 D-W03-03).
 * Extends [SessionProvider] so consumers can query the authoritative session state.
 *
 * The password-based [login] is the production contract. The identifier-only
 * overload is retained as a source-compatible default for older fakes and
 * fails closed in the production repository; it must never reach a live
 * Identity service.
 */
interface AuthRepository : SessionProvider {
    suspend fun login(accountIdentifier: String): Result<UserRole>

    suspend fun login(accountIdentifier: String, password: String): Result<AuthSession> =
        login(accountIdentifier).map { role ->
            AuthSession(accountId = accountIdentifier, role = role)
        }

    suspend fun register(
        accountIdentifier: String,
        password: String,
        role: UserRole,
        displayName: String? = null
    ): Result<AuthSession> = Result.failure(
        AuthException(
            "REGISTRATION_UNAVAILABLE",
            "Registration is unavailable in this build."
        )
    )

    /**
     * True when a Driver session is valid but waiting for an operator
     * approval. Such a session is intentionally reported as
     * [SessionState.Unauthenticated] so navigation and Driver commands stay
     * fail-closed; the Auth screen uses this flag to show the waiting state.
     */
    suspend fun isDriverApprovalPending(): Boolean = false

    /**
     * Reads the authenticated account's own personal information
     * (`GET /auth/session`).
     *
     * Default implementations fail closed: a fixture or legacy repository with
     * no profile contract must report the capability as unavailable rather than
     * let a screen invent a name or phone.
     */
    suspend fun readProfile(): Result<AccountProfile> = Result.failure(
        AuthException("PROFILE_UNAVAILABLE", "Profile information is unavailable in this build.")
    )

    /**
     * Applies one validated personal-information edit to the authenticated
     * account (`PATCH /auth/me`, docs/09 P1-2).
     *
     * The server is the only writer: it re-validates the values, rejects a phone
     * that another account already owns (`PHONE_ALREADY_IN_USE`), keeps the
     * stable account identity, and returns the resulting authoritative profile.
     * A successful result therefore carries the persisted values, never the
     * submitted draft.
     */
    suspend fun updateProfile(update: AccountProfileUpdate): Result<AccountProfile> =
        Result.failure(
            AuthException(
                "PROFILE_UNAVAILABLE",
                "Profile editing is unavailable in this build."
            )
        )

    suspend fun logout()
}
