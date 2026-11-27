package dev.ridehailing.mobile.presentation.chat

import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatMessagesPage
import dev.ridehailing.mobile.domain.chat.ChatReadReceipt
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.chat.ChatUnread
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException

/** Shared no-network fake for chat badge tests in screen-owned ViewModels. */
internal class TestChatRepository(
    var onGetUnread: () -> Result<ChatUnread> = {
        Result.success(ChatUnread(unreadCount = 0, lastMessageId = null))
    }
) : ChatRepository {
    var unreadCalls = 0

    override suspend fun getMessages(
        tripId: String,
        afterId: String?,
        limit: Int
    ): Result<ChatMessagesPage> = Result.success(ChatMessagesPage(emptyList(), null))

    override suspend fun sendMessage(
        tripId: String,
        body: String,
        clientMessageId: String?
    ): Result<ChatMessage> = Result.failure(
        AppErrorException(AppError.Conflict("not used in badge tests"))
    )

    override suspend fun markRead(
        tripId: String,
        lastMessageId: String
    ): Result<ChatReadReceipt> = Result.failure(
        AppErrorException(AppError.Conflict("not used in badge tests"))
    )

    override suspend fun getUnread(tripId: String): Result<ChatUnread> {
        unreadCalls++
        return onGetUnread()
    }
}
