package dev.ridehailing.mobile.domain.auth

/**
 * Domain representation of the application session state.
 * Root role navigation reacts to this state; Android never sets authority locally (RHI-019).
 */
sealed interface SessionState {
    /**
     * No active session found. Root navigates to AuthGraph.
     */
    data object Unauthenticated : SessionState

    /**
     * Active authenticated session with authoritative role retrieved from Identity service.
     */
    data class Authenticated(val role: UserRole) : SessionState
}
