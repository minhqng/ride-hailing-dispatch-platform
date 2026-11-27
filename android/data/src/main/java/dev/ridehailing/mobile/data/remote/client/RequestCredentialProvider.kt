package dev.ridehailing.mobile.data.remote.client

/**
 * Neutral abstraction seam for HTTP request credential attachment (D-W03-01).
 *
 * Rules:
 * - Does NOT assume Bearer, JWT, cookie, or specific authorization schemes.
 * - When Member C's Identity contract is missing, [NoOpRequestCredentialProvider] performs
 *   no-op credential application, ensuring production networking remains fail-closed.
 */
interface RequestCredentialProvider {
    suspend fun getCredential(): RequestCredential?

    /**
     * Additional non-secret request headers bound to the current grant. The
     * Driver backend validates these against the server-owned session so an
     * Identity token (which carries no Driver session claims) cannot act on a
     * superseded device session. Empty for providers without a grant.
     */
    suspend fun getAdditionalHeaders(): Map<String, String> = emptyMap()
}

/** Wire names for the server-owned Driver grant carried alongside Authorization. */
object DriverSessionHeaders {
    const val EPOCH = "X-Driver-Session-Epoch"
    const val SESSION_ID = "X-Driver-Session-Id"
}

data class RequestCredential(
    val headerName: String,
    val headerValue: String
)

/**
 * Production fail-closed implementation when Identity contract is pending from Member C.
 */
class NoOpRequestCredentialProvider : RequestCredentialProvider {
    override suspend fun getCredential(): RequestCredential? = null
}
