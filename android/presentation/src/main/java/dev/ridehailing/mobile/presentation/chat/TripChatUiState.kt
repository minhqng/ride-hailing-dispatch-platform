package dev.ridehailing.mobile.presentation.chat

import dev.ridehailing.mobile.domain.chat.ChatMessage
import java.time.Instant

/**
 * Screen state for Trip chat.
 *
 * [Content.isClosed] is server-authoritative: it is set only after the chat
 * endpoint answered `CHAT_CLOSED` (or another terminal error) for this Trip.
 * It keeps the last observed messages visible and disables the composer.
 *
 * [Content.unreadCount] is the caller's server-reported unread count;
 * [Content.otherLastReadMessageId]/[Content.otherLastReadAt] describe the
 * other participant's read cursor for the "Đã xem" receipt.
 */
sealed interface TripChatUiState {

    data object Loading : TripChatUiState

    data class InitialError(val message: String) : TripChatUiState

    data class Content(
        val messages: List<ChatMessage> = emptyList(),
        val draft: String = "",
        val isSending: Boolean = false,
        val sendError: String? = null,
        val pollError: String? = null,
        val isClosed: Boolean = false,
        val unreadCount: Int = 0,
        val otherLastReadMessageId: String? = null,
        val otherLastReadAt: Instant? = null
    ) : TripChatUiState {

        val trimmedDraft: String get() = draft.trim()

        val characterCount: Int get() = trimmedDraft.length

        val exceedsLimit: Boolean get() = characterCount > MAX_MESSAGE_LENGTH

        /** Blank, over-limit, closed and in-flight sends are all disabled. */
        val canSend: Boolean
            get() = !isClosed &&
                !isSending &&
                trimmedDraft.isNotEmpty() &&
                !exceedsLimit

        val isEmpty: Boolean get() = messages.isEmpty() && !isClosed
    }

    companion object {
        const val MAX_MESSAGE_LENGTH: Int = 500
    }
}
