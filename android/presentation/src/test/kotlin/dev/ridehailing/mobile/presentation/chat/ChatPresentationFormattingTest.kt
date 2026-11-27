package dev.ridehailing.mobile.presentation.chat

import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatPresentationFormattingTest {

    @Test
    fun `peer role follows the viewer side of the shared screen`() {
        assertEquals("Tài xế", chatPeerRoleLabel(ChatSenderRole.RIDER))
        assertEquals("Hành khách", chatPeerRoleLabel(ChatSenderRole.DRIVER))
    }

    @Test
    fun `role labels cover both sender roles`() {
        assertEquals("Hành khách", chatRoleLabel(ChatSenderRole.RIDER))
        assertEquals("Tài xế", chatRoleLabel(ChatSenderRole.DRIVER))
        assertEquals("TÀI XẾ", chatPeerRoleBadge(ChatSenderRole.RIDER))
        assertEquals("HÀNH KHÁCH", chatPeerRoleBadge(ChatSenderRole.DRIVER))
    }

    @Test
    fun `unread badge only shows positive counts and caps at 99 plus`() {
        assertNull(unreadBadgeText(0))
        assertNull(unreadBadgeText(-2))
        assertEquals("1", unreadBadgeText(1))
        assertEquals("99", unreadBadgeText(99))
        assertEquals("99+", unreadBadgeText(100))
    }

    @Test
    fun `timestamps render as a zero-padded 24-hour clock in the given zone`() {
        val instant = Instant.parse("2026-11-27T14:03:00Z")
        assertEquals(
            "21:03",
            formatChatTimestamp(instant, ZoneId.of("Asia/Ho_Chi_Minh"))
        )
        assertEquals(
            "00:05",
            formatChatTimestamp(
                Instant.parse("2026-11-27T00:05:00Z"),
                ZoneId.of("UTC")
            )
        )
    }

    @Test
    fun `header status reflects only real screen states`() {
        assertEquals("Đang kết nối…", chatHeaderStatusText(TripChatUiState.Loading))
        assertEquals(
            "Không thể tải",
            chatHeaderStatusText(TripChatUiState.InitialError("offline"))
        )
        assertEquals(
            "Chuyến đang hoạt động",
            chatHeaderStatusText(TripChatUiState.Content())
        )
        assertEquals(
            "Chuyến đã kết thúc",
            chatHeaderStatusText(TripChatUiState.Content(isClosed = true))
        )
    }
}
