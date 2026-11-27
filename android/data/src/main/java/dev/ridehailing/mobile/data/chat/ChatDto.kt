package dev.ridehailing.mobile.data.chat

import kotlinx.serialization.Serializable

/**
 * `POST /rides/{tripId}/messages` request body. [clientMessageId] is the
 * optional idempotency key; omitted from JSON when null by the serializer
 * configuration used by the gateway stack.
 */
@Serializable
data class SendChatMessageRequestDto(
    val body: String,
    val clientMessageId: String? = null
)

/** `POST /rides/{tripId}/messages/read` request body. */
@Serializable
data class MarkChatReadRequestDto(
    val lastMessageId: String
)

/** One server-owned chat message. */
@Serializable
data class ChatMessageDto(
    val id: String,
    val tripId: String,
    val senderRole: String,
    val senderId: String,
    val body: String,
    val createdAt: String
)

/**
 * `GET /rides/{tripId}/messages` page, oldest to newest. The read/unread
 * fields are additive; defaults keep older payload shapes deserializable.
 */
@Serializable
data class ChatMessagesPageDto(
    val items: List<ChatMessageDto> = emptyList(),
    val nextAfterId: String? = null,
    val otherLastReadMessageId: String? = null,
    val otherLastReadAt: String? = null,
    val unreadCount: Int = 0
)

/** `POST /rides/{tripId}/messages/read` response. */
@Serializable
data class ChatReadReceiptDto(
    val lastReadMessageId: String,
    val lastReadAt: String,
    val unreadCount: Int = 0
)

/** `GET /rides/{tripId}/messages/unread` response. */
@Serializable
data class ChatUnreadDto(
    val unreadCount: Int = 0,
    val lastMessageId: String? = null
)
