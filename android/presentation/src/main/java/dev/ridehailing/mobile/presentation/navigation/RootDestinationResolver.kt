package dev.ridehailing.mobile.presentation.navigation

import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole

/**
 * Pure root destination resolver (D-W02-02).
 * Maps authoritative [SessionState] to the corresponding root navigation graph destination.
 *
 * Invariant: Android never decides role authority locally (RHI-019).
 * - Unauthenticated -> AuthGraph
 * - Authenticated(RIDER) -> RiderGraph
 * - Authenticated(DRIVER) -> DriverGraph
 */
object RootDestinationResolver {
    fun resolve(sessionState: SessionState): Any {
        return when (sessionState) {
            is SessionState.Unauthenticated -> AuthGraph
            is SessionState.Authenticated -> when (sessionState.role) {
                UserRole.RIDER -> RiderGraph
                UserRole.DRIVER -> DriverGraph
            }
        }
    }
}
