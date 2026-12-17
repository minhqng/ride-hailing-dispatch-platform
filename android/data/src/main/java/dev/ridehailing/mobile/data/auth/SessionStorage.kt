package dev.ridehailing.mobile.data.auth

/**
 * Neutral storage seam for session state management.
 *
 * Rules:
 * - Avoids fabricating token, JWT, or cookie schemas while Identity wire contract is pending.
 * - Never stores user passwords or unverified local role claims.
 */
interface SessionStorage {
    suspend fun hasSession(): Boolean
    suspend fun clearSession()
}

/**
 * Production fail-closed session storage seam.
 */
class DefaultSessionStorage : SessionStorage {
    private var isSessionActive: Boolean = false

    override suspend fun hasSession(): Boolean = isSessionActive

    override suspend fun clearSession() {
        isSessionActive = false
    }
}
