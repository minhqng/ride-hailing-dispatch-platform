package dev.ridehailing.mobile.domain.auth

/**
 * Domain port for retrieving the current session state.
 * Implemented by data layer / authentication repository.
 * A fail-closed unauthenticated implementation is used when no session exists,
 * and test fakes are provided for role resolution tests.
 */
interface SessionProvider {
    suspend fun getSessionState(): SessionState
}
