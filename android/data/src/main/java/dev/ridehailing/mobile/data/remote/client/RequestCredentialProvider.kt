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
