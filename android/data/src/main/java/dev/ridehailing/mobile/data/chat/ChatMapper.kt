package dev.ridehailing.mobile.data.chat

import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatMessagesPage
import dev.ridehailing.mobile.domain.chat.ChatReadReceipt
import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import dev.ridehailing.mobile.domain.chat.ChatUnread
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Pure wire-to-domain mapping for Trip chat.
 *
 * Unknown sender roles and unparsable timestamps fail loudly instead of being
 * coerced into a fabricated speaker or time.
 */
object ChatMapper {

    fun toDomain(dto: ChatMessageDto): ChatMessage = ChatMessage(
        id = dto.id,
        tripId = dto.tripId,
        senderRole = parseSenderRole(dto.senderRole),
        senderId = dto.senderId,
        body = dto.body,
        createdAt = parseInstant(dto.createdAt)
    )

    fun toDomain(dto: ChatMessagesPageDto): ChatMessagesPage = ChatMessagesPage(
        messages = dto.items.map(::toDomain),
        nextAfterId = dto.nextAfterId?.takeIf { it.isNotBlank() },
        otherLastReadMessageId = dto.otherLastReadMessageId?.takeIf { it.isNotBlank() },
        otherLastReadAt = dto.otherLastReadAt?.let(::parseInstant),
        unreadCount = dto.unreadCount
    )

    fun toDomain(dto: ChatReadReceiptDto): ChatReadReceipt = ChatReadReceipt(
        lastReadMessageId = dto.lastReadMessageId,
        lastReadAt = parseInstant(dto.lastReadAt),
        unreadCount = dto.unreadCount
    )

    fun toDomain(dto: ChatUnreadDto): ChatUnread = ChatUnread(
        unreadCount = dto.unreadCount,
        lastMessageId = dto.lastMessageId?.takeIf { it.isNotBlank() }
    )

    fun parseSenderRole(raw: String): ChatSenderRole = when (raw.trim().uppercase()) {
        "RIDER" -> ChatSenderRole.RIDER
        "DRIVER" -> ChatSenderRole.DRIVER
        else -> throw IllegalArgumentException("Unknown chat sender role: $raw")
    }

    /** Accepts the .NET serializer's ISO-8601 UTC variants. */
    fun parseInstant(raw: String): Instant {
        val value = raw.trim()
        return runCatching { OffsetDateTime.parse(value).toInstant() }
            .recoverCatching { Instant.parse(value) }
            .recoverCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC) }
            .getOrElse { throw IllegalArgumentException("Invalid ISO-8601 timestamp: $raw", it) }
    }
}
