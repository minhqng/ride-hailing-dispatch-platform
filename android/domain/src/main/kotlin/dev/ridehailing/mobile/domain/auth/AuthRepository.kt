package dev.ridehailing.mobile.domain.auth

/**
 * Domain port for authentication and session management (docs/04 §W3, docs/05D §7.2 D-W03-03).
 * Extends [SessionProvider] so consumers can query the authoritative session state.
 * Real implementation depends on Member C Identity wire contracts.
 */
interface AuthRepository : SessionProvider {
    suspend fun login(accountIdentifier: String): Result<UserRole>
    suspend fun logout()
}
