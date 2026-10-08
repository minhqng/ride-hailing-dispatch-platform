package dev.ridehailing.mobile.data.remote.client

import java.util.UUID

/**
 * Seam for providing request correlation identifiers (docs/01 §1.2, D-W03-01).
 * Allows client-side correlation propagation without hardcoding unverified cross-service header names.
 */
interface CorrelationIdProvider {
    val headerName: String
    fun getCorrelationId(): String?
}

/**
 * Default UUID-based correlation ID provider.
 * Uses X-Correlation-Id as the standard transport seam while backend contracts finalize.
 */
class DefaultCorrelationIdProvider(
    override val headerName: String = DEFAULT_HEADER_NAME
) : CorrelationIdProvider {

    override fun getCorrelationId(): String {
        return UUID.randomUUID().toString()
    }

    companion object {
        const val DEFAULT_HEADER_NAME = "X-Correlation-Id"
    }
}
