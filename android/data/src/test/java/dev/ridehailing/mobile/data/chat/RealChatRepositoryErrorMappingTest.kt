package dev.ridehailing.mobile.data.chat

import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatMessagesPage
import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import java.time.Instant
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/**
 * No-network proofs that the chat repository preserves the fixed wire contract
 * and normalizes `CHAT_CLOSED`/`CHAT_RATE_LIMITED`/`CHAT_DUPLICATE_KEY` into the
 * existing AppError taxonomy.
 */
class RealChatRepositoryErrorMappingTest {

    private val jsonMediaType = "application/json".toMediaType()

    private fun closedEnvelope() = """
        {"code":"CHAT_CLOSED","message":"Chat is available only while the ride is active.",
         "retryDirective":"REFRESH_RESOURCE","resourceId":"0e0e0f1e-8f6c-4a16-9a5d-4b5f8f06d2c1",
         "correlationId":"c1"}
    """.trimIndent()

    private fun rateLimitedEnvelope() = """
        {"code":"CHAT_RATE_LIMITED","message":"Too many messages; wait before retrying.",
         "retryDirective":"REFRESH_RESOURCE","resourceId":"trip-1","correlationId":"c2"}
    """.trimIndent()

    private fun duplicateKeyEnvelope() = """
        {"code":"CHAT_DUPLICATE_KEY","message":"clientMessageId was already used for a different message body.",
         "retryDirective":"DO_NOT_RETRY","resourceId":"trip-1","correlationId":"c3"}
    """.trimIndent()

    private open class FakeChatApi : ChatApiService {
        override suspend fun getMessages(
            tripId: String,
            afterId: String?,
            limit: Int
        ): Response<ChatMessagesPageDto> = error("not used")

        override suspend fun sendMessage(
            tripId: String,
            body: SendChatMessageRequestDto
        ): Response<ChatMessageDto> = error("not used")

        override suspend fun markRead(
            tripId: String,
            body: MarkChatReadRequestDto
        ): Response<ChatReadReceiptDto> = error("not used")

        override suspend fun getUnread(tripId: String): Response<ChatUnreadDto> =
            error("not used")
    }

    @Test
    fun `read maps CHAT_CLOSED 409 to a terminal error`() = runTest {
        val repository = RealChatRepository(
            object : FakeChatApi() {
                override suspend fun getMessages(
                    tripId: String,
                    afterId: String?,
                    limit: Int
                ): Response<ChatMessagesPageDto> = Response.error(
                    409,
                    closedEnvelope().toResponseBody(jsonMediaType)
                )
            }
        )

        val failure = repository.getMessages("trip-1").exceptionOrNull() as AppErrorException

        assertTrue(failure.error is AppError.Terminal)
        assertEquals("CHAT_CLOSED", failure.wireCode)
    }

    @Test
    fun `send keeps CHAT_RATE_LIMITED retryable and never fabricates a message`() = runTest {
        val repository = RealChatRepository(
            object : FakeChatApi() {
                override suspend fun sendMessage(
                    tripId: String,
                    body: SendChatMessageRequestDto
                ): Response<ChatMessageDto> = Response.error(
                    429,
                    rateLimitedEnvelope().toResponseBody(jsonMediaType)
                )
            }
        )

        val failure = repository.sendMessage("trip-1", "hello")
            .exceptionOrNull() as AppErrorException

        assertTrue(failure.error is AppError.Transient)
        assertEquals("CHAT_RATE_LIMITED", failure.wireCode)
    }

    @Test
    fun `send forwards the stable client message id and returns the server message`() = runTest {
        var request: SendChatMessageRequestDto? = null
        val repository = RealChatRepository(
            object : FakeChatApi() {
                override suspend fun sendMessage(
                    tripId: String,
                    body: SendChatMessageRequestDto
                ): Response<ChatMessageDto> {
                    request = body
                    return Response.success(
                        ChatMessageDto(
                            id = "m1",
                            tripId = tripId,
                            senderRole = "RIDER",
                            senderId = "rider-1",
                            body = body.body,
                            createdAt = "2026-11-27T14:03:11Z"
                        )
                    )
                }
            }
        )

        val message: ChatMessage = repository.sendMessage(
            tripId = "trip-1",
            body = "Xin chào",
            clientMessageId = "client-key-1"
        ).getOrThrow()

        assertEquals("Xin chào", request?.body)
        assertEquals("client-key-1", request?.clientMessageId)
        assertEquals("m1", message.id)
        assertEquals(ChatSenderRole.RIDER, message.senderRole)
        assertEquals(Instant.parse("2026-11-27T14:03:11Z"), message.createdAt)
    }

    @Test
    fun `duplicate client message key maps to a non-retryable conflict`() = runTest {
        val repository = RealChatRepository(
            object : FakeChatApi() {
                override suspend fun sendMessage(
                    tripId: String,
                    body: SendChatMessageRequestDto
                ): Response<ChatMessageDto> = Response.error(
                    409,
                    duplicateKeyEnvelope().toResponseBody(jsonMediaType)
                )
            }
        )

        val failure = repository.sendMessage("trip-1", "hello", "client-key-1")
            .exceptionOrNull() as AppErrorException

        assertTrue(failure.error is AppError.Conflict)
        assertEquals(RetryDirective.DO_NOT_RETRY, failure.error.retryDirective)
        assertEquals("CHAT_DUPLICATE_KEY", failure.wireCode)
    }

    @Test
    fun `mark read posts the last message id and maps the receipt`() = runTest {
        var request: MarkChatReadRequestDto? = null
        val repository = RealChatRepository(
            object : FakeChatApi() {
                override suspend fun markRead(
                    tripId: String,
                    body: MarkChatReadRequestDto
                ): Response<ChatReadReceiptDto> {
                    request = body
                    return Response.success(
                        ChatReadReceiptDto(
                            lastReadMessageId = "m7",
                            lastReadAt = "2026-11-27T14:06:00Z",
                            unreadCount = 0
                        )
                    )
                }
            }
        )

        val receipt = repository.markRead("trip-1", "m7").getOrThrow()

        assertEquals("m7", request?.lastMessageId)
        assertEquals("m7", receipt.lastReadMessageId)
        assertEquals(Instant.parse("2026-11-27T14:06:00Z"), receipt.lastReadAt)
        assertEquals(0, receipt.unreadCount)
    }

    @Test
    fun `mark read maps CHAT_CLOSED to terminal`() = runTest {
        val repository = RealChatRepository(
            object : FakeChatApi() {
                override suspend fun markRead(
                    tripId: String,
                    body: MarkChatReadRequestDto
                ): Response<ChatReadReceiptDto> = Response.error(
                    409,
                    closedEnvelope().toResponseBody(jsonMediaType)
                )
            }
        )

        val failure = repository.markRead("trip-1", "m7")
            .exceptionOrNull() as AppErrorException

        assertTrue(failure.error is AppError.Terminal)
        assertEquals("CHAT_CLOSED", failure.wireCode)
    }

    @Test
    fun `unread maps the badge payload`() = runTest {
        val repository = RealChatRepository(
            object : FakeChatApi() {
                override suspend fun getUnread(tripId: String): Response<ChatUnreadDto> =
                    Response.success(ChatUnreadDto(unreadCount = 4, lastMessageId = "m9"))
            }
        )

        val unread = repository.getUnread("trip-1").getOrThrow()

        assertEquals(4, unread.unreadCount)
        assertEquals("m9", unread.lastMessageId)
    }

    @Test
    fun `unread without a latest message keeps a null id`() = runTest {
        val repository = RealChatRepository(
            object : FakeChatApi() {
                override suspend fun getUnread(tripId: String): Response<ChatUnreadDto> =
                    Response.success(ChatUnreadDto(unreadCount = 0, lastMessageId = null))
            }
        )

        val unread = repository.getUnread("trip-1").getOrThrow()

        assertEquals(0, unread.unreadCount)
        assertNull(unread.lastMessageId)
    }
}
