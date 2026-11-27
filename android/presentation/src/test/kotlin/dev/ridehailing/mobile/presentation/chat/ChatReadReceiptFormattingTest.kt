package dev.ridehailing.mobile.presentation.chat

import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatReadReceiptFormattingTest {

    private fun message(id: String, role: ChatSenderRole, second: Long) = ChatMessage(
        id = id,
        tripId = "trip-1",
        senderRole = role,
        senderId = if (role == ChatSenderRole.RIDER) "rider-1" else "driver-1",
        body = "message $id",
        createdAt = Instant.parse("2026-11-27T14:03:${second.toString().padStart(2, '0')}Z")
    )

    private val conversation = listOf(
        message("m1", ChatSenderRole.RIDER, 1),
        message("m2", ChatSenderRole.DRIVER, 2),
        message("m3", ChatSenderRole.RIDER, 3)
    )

    @Test
    fun `receipt shows only under the last outgoing message read at or after it`() {
        assertEquals(
            "Đã xem",
            readReceiptTextFor(
                messages = conversation,
                viewerRole = ChatSenderRole.RIDER,
                otherLastReadMessageId = "m3",
                messageId = "m3"
            )
        )
        // The earlier outgoing message is not the last one.
        assertNull(
            readReceiptTextFor(
                messages = conversation,
                viewerRole = ChatSenderRole.RIDER,
                otherLastReadMessageId = "m3",
                messageId = "m1"
            )
        )
    }

    @Test
    fun `receipt is hidden when the other cursor is before the last outgoing message`() {
        assertNull(
            readReceiptTextFor(
                messages = conversation,
                viewerRole = ChatSenderRole.RIDER,
                otherLastReadMessageId = "m2",
                messageId = "m3"
            )
        )
    }

    @Test
    fun `unknown or absent read cursor never fabricates a receipt`() {
        assertNull(
            readReceiptTextFor(
                messages = conversation,
                viewerRole = ChatSenderRole.RIDER,
                otherLastReadMessageId = "not-in-page",
                messageId = "m3"
            )
        )
        assertNull(
            readReceiptTextFor(
                messages = conversation,
                viewerRole = ChatSenderRole.RIDER,
                otherLastReadMessageId = null,
                messageId = "m3"
            )
        )
    }

    @Test
    fun `driver viewer sees the receipt on their own last outgoing message`() {
        assertEquals(
            "Đã xem",
            readReceiptTextFor(
                messages = conversation,
                viewerRole = ChatSenderRole.DRIVER,
                otherLastReadMessageId = "m3",
                messageId = "m2"
            )
        )
    }

    @Test
    fun `chat button label includes the unread count only when positive`() {
        assertEquals("Chat", chatButtonLabel(0))
        assertEquals("Chat (3)", chatButtonLabel(3))
        assertEquals("Chat", chatButtonLabel(-1))
    }
}
