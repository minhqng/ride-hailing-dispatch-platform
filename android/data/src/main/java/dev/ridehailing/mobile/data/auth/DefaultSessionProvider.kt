package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState

/**
 * Production baseline session provider for W2.
 * Fails closed to [SessionState.Unauthenticated] until authoritative Identity/auth service
 * is delivered by Member C in W3.
 * Strictly avoids local role forgery (RHI-019).
 */
class DefaultSessionProvider : SessionProvider {
    override suspend fun getSessionState(): SessionState {
        return SessionState.Unauthenticated
    }
}
