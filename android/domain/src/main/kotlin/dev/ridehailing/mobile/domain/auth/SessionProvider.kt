package dev.ridehailing.mobile.domain.auth

/**
 * Domain port for retrieving the current session state.
 * Implemented by data layer / authentication repository (W3).
 * In W2, a fail-closed unauthenticated implementation is used in production,
 * and test fakes are provided for role resolution tests.
 */
interface SessionProvider {
    suspend fun getSessionState(): SessionState
}
