package dev.ridehailing.mobile.presentation.chat

import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatMessagesPage
import dev.ridehailing.mobile.domain.chat.ChatReadReceipt
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import dev.ridehailing.mobile.domain.chat.ChatUnread
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TripChatViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun message(
        id: String,
        body: String = "message $id",
        role: ChatSenderRole = ChatSenderRole.DRIVER,
        second: Long = 0L
    ) = ChatMessage(
        id = id,
        tripId = "trip-1",
        senderRole = role,
        senderId = if (role == ChatSenderRole.DRIVER) "driver-1" else "rider-1",
        body = body,
        createdAt = Instant.parse("2026-11-27T14:03:${second.toString().padStart(2, '0')}Z")
    )

    private class FakeChatRepository : ChatRepository {
        var getCalls = 0
        var sendCalls = 0
        val requestedAfterIds = mutableListOf<String?>()
        val sentBodies = mutableListOf<String>()
        val sentClientMessageIds = mutableListOf<String?>()
        val markedReadIds = mutableListOf<String>()
        var getUnreadCalls = 0

        var onGet: (afterId: String?) -> Result<ChatMessagesPage> = {
            Result.success(ChatMessagesPage(emptyList(), null))
        }
        var onSend: (String) -> Result<ChatMessage> = { body ->
            Result.success(
                ChatMessage(
                    id = "sent",
                    tripId = "trip-1",
                    senderRole = ChatSenderRole.RIDER,
                    senderId = "rider-1",
                    body = body,
                    createdAt = Instant.parse("2026-11-27T14:03:30Z")
                )
            )
        }
        var onMarkRead: (String) -> Result<ChatReadReceipt> = { messageId ->
            Result.success(
                ChatReadReceipt(
                    lastReadMessageId = messageId,
                    lastReadAt = Instant.parse("2026-11-27T14:04:00Z"),
                    unreadCount = 0
                )
            )
        }
        var onGetUnread: () -> Result<ChatUnread> = {
            Result.success(ChatUnread(unreadCount = 0, lastMessageId = null))
        }

        override suspend fun getMessages(
            tripId: String,
            afterId: String?,
            limit: Int
        ): Result<ChatMessagesPage> {
            getCalls++
            requestedAfterIds.add(afterId)
            return onGet(afterId)
        }

        override suspend fun sendMessage(
            tripId: String,
            body: String,
            clientMessageId: String?
        ): Result<ChatMessage> {
            sendCalls++
            sentBodies.add(body)
            sentClientMessageIds.add(clientMessageId)
            return onSend(body)
        }

        override suspend fun markRead(
            tripId: String,
            lastMessageId: String
        ): Result<ChatReadReceipt> {
            markedReadIds.add(lastMessageId)
            return onMarkRead(lastMessageId)
        }

        override suspend fun getUnread(tripId: String): Result<ChatUnread> {
            getUnreadCalls++
            return onGetUnread()
        }
    }

    @Test
    fun `initial load renders the oldest-to-newest page`() = runTest {
        val repo = FakeChatRepository()
        repo.onGet = {
            Result.success(
                ChatMessagesPage(
                    messages = listOf(message("m1", second = 1), message("m2", second = 2)),
                    nextAfterId = "m2"
                )
            )
        }

        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        val state = viewModel.uiState.value as TripChatUiState.Content
        assertEquals(listOf("m1", "m2"), state.messages.map { it.id })
        assertFalse(state.canSend)
        assertEquals(listOf<String?>(null), repo.requestedAfterIds)
    }

    @Test
    fun `poll uses the cursor and never duplicates a message by id`() = runTest {
        val repo = FakeChatRepository()
        repo.onGet = {
            Result.success(
                ChatMessagesPage(
                    messages = listOf(message("m1", second = 1)),
                    nextAfterId = "m1"
                )
            )
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        repo.onGet = {
            Result.success(
                ChatMessagesPage(
                    messages = listOf(message("m1", second = 1), message("m2", second = 2)),
                    nextAfterId = "m2"
                )
            )
        }
        viewModel.onAction(TripChatUiAction.Poll)
        advanceUntilIdle()
        viewModel.onAction(TripChatUiAction.Poll)
        advanceUntilIdle()

        val state = viewModel.uiState.value as TripChatUiState.Content
        assertEquals(listOf("m1", "m2"), state.messages.map { it.id })
        assertEquals("m1", repo.requestedAfterIds[1])
        assertEquals("m2", repo.requestedAfterIds[2])
        assertEquals(3, repo.getCalls)
    }

    @Test
    fun `send trims the body, appends only the server message and clears the draft`() = runTest {
        val repo = FakeChatRepository()
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        viewModel.onAction(TripChatUiAction.DraftChanged("  Xin chào  "))
        val draftState = viewModel.uiState.value as TripChatUiState.Content
        assertTrue(draftState.canSend)

        viewModel.onAction(TripChatUiAction.Send)
        advanceUntilIdle()

        val state = viewModel.uiState.value as TripChatUiState.Content
        assertEquals(listOf("Xin chào"), repo.sentBodies)
        assertEquals(1, state.messages.size)
        assertEquals("Xin chào", state.messages.single().body)
        assertEquals("", state.draft)
        assertNull(state.sendError)
        assertFalse(state.isSending)
    }

    @Test
    fun `blank and over-limit drafts cannot be sent`() = runTest {
        val repo = FakeChatRepository()
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        viewModel.onAction(TripChatUiAction.DraftChanged("   "))
        assertFalse((viewModel.uiState.value as TripChatUiState.Content).canSend)

        viewModel.onAction(TripChatUiAction.DraftChanged("a".repeat(501)))
        val overLimit = viewModel.uiState.value as TripChatUiState.Content
        assertFalse(overLimit.canSend)
        assertTrue(overLimit.exceedsLimit)

        viewModel.onAction(TripChatUiAction.Send)
        advanceUntilIdle()
        assertEquals(0, repo.sendCalls)

        viewModel.onAction(TripChatUiAction.DraftChanged("a".repeat(500)))
        assertTrue((viewModel.uiState.value as TripChatUiState.Content).canSend)
    }

    @Test
    fun `failed send keeps the draft and retry sends it again`() = runTest {
        val repo = FakeChatRepository()
        var fail = true
        repo.onSend = { body ->
            if (fail) {
                Result.failure(
                    AppErrorException(AppError.NetworkUnavailable())
                )
            } else {
                Result.success(message("m1", body = body, role = ChatSenderRole.RIDER, second = 4))
            }
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        viewModel.onAction(TripChatUiAction.DraftChanged("hello"))
        viewModel.onAction(TripChatUiAction.Send)
        advanceUntilIdle()

        val failed = viewModel.uiState.value as TripChatUiState.Content
        assertEquals("hello", failed.draft)
        assertFalse(failed.isSending)
        assertTrue(failed.sendError != null)
        assertTrue(failed.messages.isEmpty())

        fail = false
        viewModel.onAction(TripChatUiAction.RetrySend)
        advanceUntilIdle()

        val retried = viewModel.uiState.value as TripChatUiState.Content
        assertEquals(listOf("hello", "hello"), repo.sentBodies)
        assertEquals("m1", retried.messages.single().id)
        assertEquals("", retried.draft)
        assertNull(retried.sendError)
    }

    @Test
    fun `initial failure exposes retry and a successful retry replaces it`() = runTest {
        val repo = FakeChatRepository()
        var fail = true
        repo.onGet = {
            if (fail) {
                Result.failure(AppErrorException(AppError.NetworkUnavailable()))
            } else {
                Result.success(
                    ChatMessagesPage(
                        messages = listOf(message("m1", second = 1)),
                        nextAfterId = "m1"
                    )
                )
            }
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is TripChatUiState.InitialError)

        fail = false
        viewModel.onAction(TripChatUiAction.RetryLoad)
        advanceUntilIdle()

        val state = viewModel.uiState.value as TripChatUiState.Content
        assertEquals(listOf("m1"), state.messages.map { it.id })
        assertEquals(2, repo.getCalls)
    }

    @Test
    fun `CHAT_CLOSED disables input, keeps history and stops polling`() = runTest {
        val repo = FakeChatRepository()
        repo.onGet = {
            Result.success(
                ChatMessagesPage(
                    messages = listOf(message("m1", second = 1)),
                    nextAfterId = "m1"
                )
            )
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        repo.onGet = {
            Result.failure(
                AppErrorException(
                    error = AppError.Terminal("Chat is available only while the ride is active."),
                    wireCode = "CHAT_CLOSED"
                )
            )
        }
        viewModel.onAction(TripChatUiAction.Poll)
        advanceUntilIdle()

        val closed = viewModel.uiState.value as TripChatUiState.Content
        assertTrue(closed.isClosed)
        assertFalse(closed.canSend)
        assertEquals(listOf("m1"), closed.messages.map { it.id })

        val callsAtClose = repo.getCalls
        viewModel.onAction(TripChatUiAction.Poll)
        viewModel.onAction(TripChatUiAction.DraftChanged("ignored"))
        viewModel.onAction(TripChatUiAction.Send)
        advanceUntilIdle()

        assertEquals(callsAtClose, repo.getCalls)
        assertEquals(0, repo.sendCalls)
        assertTrue((viewModel.uiState.value as TripChatUiState.Content).isClosed)
    }

    @Test
    fun `terminal send failure closes the chat and preserves messages`() = runTest {
        val repo = FakeChatRepository()
        repo.onGet = {
            Result.success(
                ChatMessagesPage(
                    messages = listOf(message("m1", second = 1)),
                    nextAfterId = "m1"
                )
            )
        }
        repo.onSend = {
            Result.failure(
                AppErrorException(
                    error = AppError.Terminal("Chat is available only while the ride is active."),
                    wireCode = "CHAT_CLOSED"
                )
            )
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        viewModel.onAction(TripChatUiAction.DraftChanged("late"))
        viewModel.onAction(TripChatUiAction.Send)
        advanceUntilIdle()

        val state = viewModel.uiState.value as TripChatUiState.Content
        assertTrue(state.isClosed)
        assertFalse(state.canSend)
        assertEquals("late", state.draft)
        assertEquals(listOf("m1"), state.messages.map { it.id })
    }

    @Test
    fun `visible chat marks the newest message read once and never per poll`() = runTest {
        val repo = FakeChatRepository()
        repo.onGet = {
            Result.success(
                ChatMessagesPage(
                    messages = listOf(message("m1", second = 1)),
                    nextAfterId = "m1",
                    unreadCount = 2
                )
            )
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()
        assertEquals(0, repo.markedReadIds.size)

        viewModel.onAction(TripChatUiAction.ChatVisible)
        advanceUntilIdle()

        assertEquals(listOf("m1"), repo.markedReadIds)
        assertEquals(0, (viewModel.uiState.value as TripChatUiState.Content).unreadCount)

        viewModel.onAction(TripChatUiAction.Poll)
        advanceUntilIdle()
        viewModel.onAction(TripChatUiAction.Poll)
        advanceUntilIdle()

        assertEquals(listOf("m1"), repo.markedReadIds)
    }

    @Test
    fun `read metadata from a poll drives the receipt without duplicating messages`() = runTest {
        val repo = FakeChatRepository()
        repo.onGet = {
            Result.success(
                ChatMessagesPage(
                    messages = listOf(
                        message("m1", role = ChatSenderRole.RIDER, second = 1),
                        message("m2", role = ChatSenderRole.DRIVER, second = 2)
                    ),
                    nextAfterId = "m2",
                    otherLastReadMessageId = "m1",
                    unreadCount = 1
                )
            )
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        val state = viewModel.uiState.value as TripChatUiState.Content
        assertEquals(listOf("m1", "m2"), state.messages.map { it.id })
        assertEquals("m1", state.otherLastReadMessageId)
        assertEquals("Đã xem", readReceiptTextFor(
            messages = state.messages,
            viewerRole = ChatSenderRole.RIDER,
            otherLastReadMessageId = state.otherLastReadMessageId,
            messageId = "m1"
        ))
    }

    @Test
    fun `retry reuses one stable client message id and a replay never adds a bubble`() = runTest {
        val repo = FakeChatRepository()
        var attempt = 0
        repo.onSend = { body ->
            attempt++
            if (attempt == 1) {
                Result.failure(AppErrorException(AppError.NetworkUnavailable()))
            } else {
                Result.success(
                    message("m1", body = body, role = ChatSenderRole.RIDER, second = 4)
                )
            }
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        viewModel.onAction(TripChatUiAction.DraftChanged("hello"))
        viewModel.onAction(TripChatUiAction.Send)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value is TripChatUiState.Content)

        viewModel.onAction(TripChatUiAction.RetrySend)
        advanceUntilIdle()

        assertEquals(2, repo.sentClientMessageIds.size)
        val firstKey = repo.sentClientMessageIds[0]
        assertTrue(!firstKey.isNullOrBlank())
        assertEquals(firstKey, repo.sentClientMessageIds[1])
        var state = viewModel.uiState.value as TripChatUiState.Content
        assertEquals(listOf("m1"), state.messages.map { it.id })
        assertEquals("", state.draft)

        // A poll that replays the same server message must not duplicate it.
        repo.onGet = {
            Result.success(
                ChatMessagesPage(
                    messages = listOf(
                        message("m1", body = "hello", role = ChatSenderRole.RIDER, second = 4)
                    ),
                    nextAfterId = "m1"
                )
            )
        }
        viewModel.onAction(TripChatUiAction.Poll)
        advanceUntilIdle()

        state = viewModel.uiState.value as TripChatUiState.Content
        assertEquals(listOf("m1"), state.messages.map { it.id })
    }

    @Test
    fun `duplicate key conflict does not close the room and retry gets a new key`() = runTest {
        val repo = FakeChatRepository()
        var attempt = 0
        repo.onSend = { body ->
            attempt++
            if (attempt == 1) {
                Result.failure(
                    AppErrorException(
                        error = AppError.Conflict(
                            message = "clientMessageId was already used for a different message body.",
                            retryDirective = dev.ridehailing.mobile.domain.error.RetryDirective.DO_NOT_RETRY
                        ),
                        wireCode = "CHAT_DUPLICATE_KEY"
                    )
                )
            } else {
                Result.success(
                    message("m2", body = body, role = ChatSenderRole.RIDER, second = 5)
                )
            }
        }
        val viewModel = TripChatViewModel("trip-1", ChatSenderRole.RIDER, repo)
        advanceUntilIdle()

        viewModel.onAction(TripChatUiAction.DraftChanged("hello"))
        viewModel.onAction(TripChatUiAction.Send)
        advanceUntilIdle()
        val failed = viewModel.uiState.value as TripChatUiState.Content
        assertFalse(failed.isClosed)
        assertTrue(failed.sendError != null)

        viewModel.onAction(TripChatUiAction.RetrySend)
        advanceUntilIdle()

        val state = viewModel.uiState.value as TripChatUiState.Content
        assertFalse(state.isClosed)
        assertEquals(2, repo.sentClientMessageIds.size)
        assertTrue(repo.sentClientMessageIds[0] != repo.sentClientMessageIds[1])
        assertEquals(listOf("m2"), state.messages.map { it.id })
    }
}
