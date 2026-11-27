package dev.ridehailing.mobile.data.chat

import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ChatMapperTest {

    private fun messageDto(
        id: String = "4f4e1d47-2d8e-4c2a-9b75-0f6b9c1a2d31",
        role: String = "DRIVER"
    ) = ChatMessageDto(
        id = id,
        tripId = "0e0e0f1e-8f6c-4a16-9a5d-4b5f8f06d2c1",
        senderRole = role,
        senderId = "driver-9",
        body = "On my way",
        createdAt = "2026-11-27T14:03:11.482Z"
    )

    @Test
    fun `maps every message field from the server payload`() {
        val message = ChatMapper.toDomain(messageDto())

        assertEquals("4f4e1d47-2d8e-4c2a-9b75-0f6b9c1a2d31", message.id)
        assertEquals("0e0e0f1e-8f6c-4a16-9a5d-4b5f8f06d2c1", message.tripId)
        assertEquals(ChatSenderRole.DRIVER, message.senderRole)
        assertEquals("driver-9", message.senderId)
        assertEquals("On my way", message.body)
        assertEquals(Instant.parse("2026-11-27T14:03:11.482Z"), message.createdAt)
    }

    @Test
    fun `page keeps server order and exposes the polling cursor`() {
        val page = ChatMapper.toDomain(
            ChatMessagesPageDto(
                items = listOf(
                    messageDto(id = "m1", role = "RIDER"),
                    messageDto(id = "m2", role = "DRIVER")
                ),
                nextAfterId = "m2"
            )
        )

        assertEquals(listOf("m1", "m2"), page.messages.map { it.id })
        assertEquals(ChatSenderRole.RIDER, page.messages[0].senderRole)
        assertEquals("m2", page.nextAfterId)
    }

    @Test
    fun `empty page has a null cursor`() {
        val page = ChatMapper.toDomain(ChatMessagesPageDto())

        assertEquals(emptyList<Any>(), page.messages)
        assertNull(page.nextAfterId)
    }

    @Test
    fun `page maps other read cursor and caller unread count`() {
        val page = ChatMapper.toDomain(
            ChatMessagesPageDto(
                items = listOf(messageDto(id = "m1", role = "RIDER")),
                nextAfterId = "m1",
                otherLastReadMessageId = "m1",
                otherLastReadAt = "2026-11-27T14:04:12Z",
                unreadCount = 2
            )
        )

        assertEquals("m1", page.otherLastReadMessageId)
        assertEquals(Instant.parse("2026-11-27T14:04:12Z"), page.otherLastReadAt)
        assertEquals(2, page.unreadCount)
    }

    @Test
    fun `absent read fields map to null and zero`() {
        val page = ChatMapper.toDomain(ChatMessagesPageDto())

        assertNull(page.otherLastReadMessageId)
        assertNull(page.otherLastReadAt)
        assertEquals(0, page.unreadCount)
    }

    @Test
    fun `read receipt and unread payloads map their server fields`() {
        val receipt = ChatMapper.toDomain(
            ChatReadReceiptDto(
                lastReadMessageId = "m9",
                lastReadAt = "2026-11-27T14:05:00Z",
                unreadCount = 0
            )
        )
        val unread = ChatMapper.toDomain(
            ChatUnreadDto(unreadCount = 3, lastMessageId = "m12")
        )

        assertEquals("m9", receipt.lastReadMessageId)
        assertEquals(Instant.parse("2026-11-27T14:05:00Z"), receipt.lastReadAt)
        assertEquals(0, receipt.unreadCount)
        assertEquals(3, unread.unreadCount)
        assertEquals("m12", unread.lastMessageId)
    }

    @Test
    fun `unknown sender role fails closed instead of inventing a speaker`() {
        assertThrows(IllegalArgumentException::class.java) {
            ChatMapper.toDomain(messageDto(role = "SYSTEM"))
        }
    }

    @Test
    fun `iso timestamp without offset is parsed as utc`() {
        assertEquals(
            Instant.parse("2026-11-27T14:03:11Z"),
            ChatMapper.parseInstant("2026-11-27T14:03:11")
        )
    }
}
