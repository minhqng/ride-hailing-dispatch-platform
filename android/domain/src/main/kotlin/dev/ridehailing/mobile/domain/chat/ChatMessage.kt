package dev.ridehailing.mobile.domain.chat

import java.time.Instant

/**
 * Trip-scoped chat sender role. The backend derives this from the
 * authenticated principal and the Trip row; the client never submits it.
 */
enum class ChatSenderRole {
    RIDER,
    DRIVER
}

/**
 * One persisted chat message on an active Trip.
 *
 * [id] is the server-assigned message identity and is the dedupe key across
 * polling pages and send responses.
 */
data class ChatMessage(
    val id: String,
    val tripId: String,
    val senderRole: ChatSenderRole,
    val senderId: String,
    val body: String,
    val createdAt: Instant
)

/**
 * Oldest-to-newest page from `GET /rides/{tripId}/messages`.
 *
 * [nextAfterId] is the cursor for the next poll and is null for an empty page.
 * [otherLastReadMessageId]/[otherLastReadAt] describe where the other
 * participant has read to and drive the "Đã xem" receipt. [unreadCount] is the
 * caller's own unread count as seen by the server at read time.
 */
data class ChatMessagesPage(
    val messages: List<ChatMessage>,
    val nextAfterId: String?,
    val otherLastReadMessageId: String? = null,
    val otherLastReadAt: Instant? = null,
    val unreadCount: Int = 0
)

/** Result of `POST /rides/{tripId}/messages/read`; monotonic server-side. */
data class ChatReadReceipt(
    val lastReadMessageId: String,
    val lastReadAt: Instant,
    val unreadCount: Int
)

/** Result of `GET /rides/{tripId}/messages/unread`. */
data class ChatUnread(
    val unreadCount: Int,
    val lastMessageId: String?
)
