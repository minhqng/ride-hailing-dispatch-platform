package dev.ridehailing.mobile.presentation.chat

import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatSenderRole

/** Copy shown under the viewer's last outgoing message. */
const val READ_RECEIPT_TEXT: String = "Đã xem"

/**
 * Returns [READ_RECEIPT_TEXT] only for the viewer's newest outgoing message
 * when the other participant's read cursor is at or after that message in the
 * observed conversation order. Unknown cursors never fabricate a receipt.
 */
fun readReceiptTextFor(
    messages: List<ChatMessage>,
    viewerRole: ChatSenderRole,
    otherLastReadMessageId: String?,
    messageId: String
): String? {
    if (otherLastReadMessageId == null) return null
    val readIndex = messages.indexOfFirst { it.id == otherLastReadMessageId }
    if (readIndex < 0) return null
    val lastOutgoingIndex = messages.indexOfLast { it.senderRole == viewerRole }
    if (lastOutgoingIndex < 0 || readIndex < lastOutgoingIndex) return null
    return if (messages[lastOutgoingIndex].id == messageId) READ_RECEIPT_TEXT else null
}

/** Chat entry label with the server-derived unread badge count. */
fun chatButtonLabel(unreadCount: Int): String = when {
    unreadCount > 0 -> "Chat ($unreadCount)"
    else -> "Chat"
}
