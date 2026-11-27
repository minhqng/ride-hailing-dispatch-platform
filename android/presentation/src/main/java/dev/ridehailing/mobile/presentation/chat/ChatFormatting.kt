package dev.ridehailing.mobile.presentation.chat

import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Compact chat clock; the chat lives inside one active ride. */
internal fun formatChatTimestamp(
    createdAt: Instant,
    zoneId: ZoneId = ZoneId.systemDefault()
): String = CHAT_TIME_FORMATTER.format(createdAt.atZone(zoneId))

/** Human role label, used for the header and the chat entry point. */
internal fun chatRoleLabel(role: ChatSenderRole): String = when (role) {
    ChatSenderRole.RIDER -> "Hành khách"
    ChatSenderRole.DRIVER -> "Tài xế"
}

/** The participant on the other side of this shared screen. */
internal fun chatPeerRoleLabel(viewerRole: ChatSenderRole): String =
    chatRoleLabel(
        if (viewerRole == ChatSenderRole.RIDER) {
            ChatSenderRole.DRIVER
        } else {
            ChatSenderRole.RIDER
        }
    )

/** Compact uppercase badge for the peer role in the navy header. */
internal fun chatPeerRoleBadge(viewerRole: ChatSenderRole): String =
    chatPeerRoleLabel(viewerRole).uppercase()

/** Positive unread counts only; large counts stay compact. */
internal fun unreadBadgeText(unreadCount: Int): String? = when {
    unreadCount <= 0 -> null
    unreadCount > MAX_UNREAD_BADGE -> "$MAX_UNREAD_BADGE+"
    else -> unreadCount.toString()
}

/** Server-backed header status line; never invents a connection state. */
internal fun chatHeaderStatusText(uiState: TripChatUiState): String = when (uiState) {
    is TripChatUiState.Loading -> "Đang kết nối…"
    is TripChatUiState.InitialError -> "Không thể tải"
    is TripChatUiState.Content ->
        if (uiState.isClosed) "Chuyến đã kết thúc" else "Chuyến đang hoạt động"
}

private val CHAT_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

private const val MAX_UNREAD_BADGE = 99
