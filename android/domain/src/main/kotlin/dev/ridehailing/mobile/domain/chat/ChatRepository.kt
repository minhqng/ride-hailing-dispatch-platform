package dev.ridehailing.mobile.domain.chat

/**
 * Trip chat port for the owning Rider or the currently assigned Driver.
 *
 * All calls are Active-Trip-only commands/reads. Terminal Trips fail closed
 * with a typed [dev.ridehailing.mobile.domain.error.AppError.Terminal]
 * carrying the `CHAT_CLOSED` wire code.
 */
interface ChatRepository {

    /**
     * Reads a page ordered oldest to newest. [afterId] is exclusive and is the
     * last message id already observed; null starts from the oldest page.
     */
    suspend fun getMessages(
        tripId: String,
        afterId: String? = null,
        limit: Int = DEFAULT_LIMIT
    ): Result<ChatMessagesPage>

    /**
     * Sends a 1..500 character text message.
     *
     * [clientMessageId] is an optional stable idempotency key (<=64 chars).
     * Replaying the same key with the same body returns the original message;
     * the same key with a different body fails with `CHAT_DUPLICATE_KEY`.
     */
    suspend fun sendMessage(
        tripId: String,
        body: String,
        clientMessageId: String? = null
    ): Result<ChatMessage>

    /**
     * Advances the caller's read cursor to [lastMessageId]. The server is
     * idempotent and never moves the cursor backwards.
     */
    suspend fun markRead(tripId: String, lastMessageId: String): Result<ChatReadReceipt>

    /** Reads the caller's unread count for badge display. */
    suspend fun getUnread(tripId: String): Result<ChatUnread>

    companion object {
        const val DEFAULT_LIMIT: Int = 100
    }
}
