package dev.ridehailing.mobile.data.auth.development

import dev.ridehailing.mobile.domain.auth.UserRole
import java.time.Instant

/**
 * A locally held session issued by the Development-only Identity demo.
 *
 * This is not a production session model: the token is an opaque bearer token
 * issued by `POST /auth/demo/login`, the role was derived by that service, and
 * the store is intentionally simple. Do not reuse this type for production
 * identity policy.
 */
data class DevelopmentIdentitySession(
    val accountId: String,
    val role: UserRole,
    val token: String,
    val expiresAt: Instant
) {
    fun isExpired(now: Instant = Instant.now()): Boolean = !expiresAt.isAfter(now)
}

/**
 * Storage seam shared by [DevelopmentAuthRepository] and
 * [DevelopmentRequestCredentialProvider] so both observe the same token.
 *
 * The default implementation is in-memory: a process death signs the demo user
 * out and requires a new login. A parent that needs process-death recovery may
 * provide a DataStore-backed implementation without changing either consumer.
 */
interface DevelopmentSessionStore {
    suspend fun current(): DevelopmentIdentitySession?
    suspend fun save(session: DevelopmentIdentitySession)
    suspend fun clear()
}

class InMemoryDevelopmentSessionStore : DevelopmentSessionStore {
    private var session: DevelopmentIdentitySession? = null

    override suspend fun current(): DevelopmentIdentitySession? = synchronized(this) {
        val active = session ?: return null
        if (active.isExpired()) {
            session = null
            null
        } else {
            active
        }
    }

    override suspend fun save(session: DevelopmentIdentitySession) = synchronized(this) {
        this.session = session
    }

    override suspend fun clear() = synchronized(this) {
        session = null
    }
}
