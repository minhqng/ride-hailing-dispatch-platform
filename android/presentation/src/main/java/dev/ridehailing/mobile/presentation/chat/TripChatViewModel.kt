package dev.ridehailing.mobile.presentation.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder for the shared Rider/Driver Trip chat screen.
 *
 * Rules:
 * - The initial page is read once; polling only fetches messages strictly
 *   after the last observed cursor and is triggered by the visible screen.
 * - Messages are deduped by server id, so a send echo, a repeated poll page
 *   and overlapping polls can never render the same message twice.
 * - The newest message is marked read only while the screen is visible and
 *   only when the newest id changed (or after re-entering the screen), never
 *   on every poll.
 * - A composed message keeps one stable `clientMessageId` across retries so
 *   the backend can replay the original message instead of creating another.
 * - Terminal answers (`CHAT_CLOSED`) move to an honest closed state, keep the
 *   last observed conversation and disable the composer.
 * - A failed send preserves the draft and exposes a typed error with retry.
 * - No optimistic message is inserted: only the server-returned message is
 *   displayed.
 */
class TripChatViewModel(
    val tripId: String,
    val viewerRole: ChatSenderRole,
    private val chatRepository: ChatRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow<TripChatUiState>(TripChatUiState.Loading)
    val uiState: StateFlow<TripChatUiState> = _uiState.asStateFlow()

    private var nextAfterId: String? = null
    private var loadInFlight = false
    private var pollInFlight = false

    private var isVisible = false
    private var readInFlight = false
    private var lastMarkedReadMessageId: String? = null
    private var lastReadAttemptedMessageId: String? = null

    private var pendingClientMessageId: String? = null
    private var pendingClientMessageBody: String? = null

    init {
        loadInitial()
    }

    class Factory(
        private val tripId: String,
        private val viewerRole: ChatSenderRole,
        private val chatRepository: ChatRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(TripChatViewModel::class.java)) {
                "TripChatViewModel.Factory can only create TripChatViewModel."
            }
            return TripChatViewModel(
                tripId = tripId,
                viewerRole = viewerRole,
                chatRepository = chatRepository
            ) as T
        }
    }

    fun onAction(action: TripChatUiAction) {
        when (action) {
            TripChatUiAction.RetryLoad -> loadInitial()
            TripChatUiAction.Poll -> poll()
            is TripChatUiAction.DraftChanged -> updateDraft(action.value)
            TripChatUiAction.Send, TripChatUiAction.RetrySend -> send()
            TripChatUiAction.ChatVisible -> onChatVisible()
            TripChatUiAction.ChatHidden -> isVisible = false
        }
    }

    private fun onChatVisible() {
        isVisible = true
        // Allow one fresh attempt per visibility session even if a previous
        // markRead for the same newest message failed.
        lastReadAttemptedMessageId = null
        maybeMarkRead()
    }

    private fun loadInitial() {
        if (loadInFlight) return
        loadInFlight = true
        _uiState.value = TripChatUiState.Loading
        viewModelScope.launch {
            val result = chatRepository.getMessages(
                tripId = tripId,
                afterId = null,
                limit = ChatRepository.DEFAULT_LIMIT
            )
            loadInFlight = false
            val page = result.getOrNull()
            if (page != null) {
                nextAfterId = page.nextAfterId ?: page.messages.lastOrNull()?.id
                _uiState.value = TripChatUiState.Content(
                    messages = mergeMessages(emptyList(), page.messages),
                    unreadCount = page.unreadCount,
                    otherLastReadMessageId = page.otherLastReadMessageId,
                    otherLastReadAt = page.otherLastReadAt
                )
                maybeMarkRead()
                return@launch
            }
            val error = result.exceptionOrNull()
            if (error.isChatClosed()) {
                nextAfterId = null
                _uiState.value = TripChatUiState.Content(isClosed = true)
            } else {
                _uiState.value = TripChatUiState.InitialError(
                    message = error.chatMessage("Không thể tải trò chuyện.")
                )
            }
        }
    }

    private fun poll() {
        val current = _uiState.value as? TripChatUiState.Content ?: return
        if (current.isClosed || pollInFlight) return
        pollInFlight = true
        viewModelScope.launch {
            val result = chatRepository.getMessages(
                tripId = tripId,
                afterId = nextAfterId,
                limit = ChatRepository.DEFAULT_LIMIT
            )
            pollInFlight = false
            val latest = _uiState.value as? TripChatUiState.Content ?: return@launch
            if (latest.isClosed) return@launch
            val page = result.getOrNull()
            if (page != null) {
                nextAfterId = page.nextAfterId ?: page.messages.lastOrNull()?.id ?: nextAfterId
                _uiState.value = latest.copy(
                    messages = mergeMessages(latest.messages, page.messages),
                    pollError = null,
                    unreadCount = page.unreadCount,
                    otherLastReadMessageId = page.otherLastReadMessageId,
                    otherLastReadAt = page.otherLastReadAt
                )
                maybeMarkRead()
                return@launch
            }
            val error = result.exceptionOrNull()
            if (error.isChatClosed()) {
                _uiState.value = latest.copy(isClosed = true, pollError = null)
            } else {
                _uiState.value = latest.copy(
                    pollError = error.chatMessage("Không thể cập nhật tin nhắn mới.")
                )
            }
        }
    }

    private fun updateDraft(value: String) {
        val current = _uiState.value as? TripChatUiState.Content ?: return
        if (current.isClosed) return
        _uiState.value = current.copy(draft = value, sendError = null)
    }

    private fun send() {
        val current = _uiState.value as? TripChatUiState.Content ?: return
        if (!current.canSend) return
        val body = current.trimmedDraft
        val clientMessageId = clientMessageIdFor(body)
        _uiState.value = current.copy(isSending = true, sendError = null)
        viewModelScope.launch {
            val result = chatRepository.sendMessage(tripId, body, clientMessageId)
            val latest = _uiState.value as? TripChatUiState.Content ?: return@launch
            if (latest.isClosed) return@launch
            val message = result.getOrNull()
            if (message != null) {
                clearPendingKeyFor(body, clientMessageId)
                _uiState.value = latest.copy(
                    messages = mergeMessages(latest.messages, listOf(message)),
                    draft = if (latest.trimmedDraft == body) "" else latest.draft,
                    isSending = false,
                    sendError = null
                )
                maybeMarkRead()
                return@launch
            }
            val error = result.exceptionOrNull()
            if (error.isChatClosed()) {
                _uiState.value = latest.copy(
                    isSending = false,
                    isClosed = true,
                    sendError = null
                )
            } else {
                if (error.isDuplicateClientMessageKey()) {
                    // Reusing this key with a different body can never succeed.
                    // Drop it so an explicit retry gets a fresh key.
                    if (pendingClientMessageId == clientMessageId) {
                        pendingClientMessageId = null
                        pendingClientMessageBody = null
                    }
                }
                _uiState.value = latest.copy(
                    isSending = false,
                    sendError = error.chatMessage(
                        "Không gửi được tin nhắn. Kiểm tra kết nối và thử lại."
                    )
                )
            }
        }
    }

    /**
     * Reuses the key only while retrying the exact same composed body. Editing
     * the draft creates a new message identity.
     */
    private fun clientMessageIdFor(body: String): String {
        val existing = pendingClientMessageId
        if (existing != null && pendingClientMessageBody == body) return existing
        return UUID.randomUUID().toString().also {
            pendingClientMessageId = it
            pendingClientMessageBody = body
        }
    }

    private fun clearPendingKeyFor(body: String, clientMessageId: String) {
        if (pendingClientMessageId == clientMessageId && pendingClientMessageBody == body) {
            pendingClientMessageId = null
            pendingClientMessageBody = null
        }
    }

    private fun maybeMarkRead() {
        if (!isVisible || readInFlight) return
        val current = _uiState.value as? TripChatUiState.Content ?: return
        if (current.isClosed) return
        val newest = current.messages.lastOrNull() ?: return
        if (newest.id == lastMarkedReadMessageId) return
        if (newest.id == lastReadAttemptedMessageId) return
        lastReadAttemptedMessageId = newest.id
        readInFlight = true
        viewModelScope.launch {
            val result = chatRepository.markRead(tripId, newest.id)
            readInFlight = false
            val latest = _uiState.value as? TripChatUiState.Content ?: return@launch
            if (latest.isClosed) return@launch
            val receipt = result.getOrNull()
            if (receipt != null) {
                lastMarkedReadMessageId = receipt.lastReadMessageId
                _uiState.value = latest.copy(unreadCount = receipt.unreadCount)
            } else if (result.exceptionOrNull().isChatClosed()) {
                _uiState.value = latest.copy(isClosed = true)
            }
            // Other read failures stay silent: the next new message or a
            // re-entry into the visible screen retries once, never per poll.
        }
    }

    private fun Throwable?.isChatClosed(): Boolean {
        val failure = this as? AppErrorException ?: return false
        return failure.wireCode == CHAT_CLOSED_CODE || failure.error is AppError.Terminal
    }

    private fun Throwable?.isDuplicateClientMessageKey(): Boolean =
        (this as? AppErrorException)?.wireCode == CHAT_DUPLICATE_KEY_CODE

    private fun Throwable?.chatMessage(fallback: String): String {
        val failure = this as? AppErrorException
        return failure?.error?.message?.takeIf { it.isNotBlank() }
            ?: this?.message?.takeIf { it.isNotBlank() }
            ?: fallback
    }

    private fun mergeMessages(
        existing: List<ChatMessage>,
        incoming: List<ChatMessage>
    ): List<ChatMessage> {
        if (incoming.isEmpty()) return existing
        val byId = LinkedHashMap<String, ChatMessage>(existing.size + incoming.size)
        existing.forEach { byId[it.id] = it }
        incoming.forEach { byId[it.id] = it }
        return byId.values.sortedWith(
            compareBy<ChatMessage>({ it.createdAt }, { it.id })
        )
    }

    private companion object {
        const val CHAT_CLOSED_CODE = "CHAT_CLOSED"
        const val CHAT_DUPLICATE_KEY_CODE = "CHAT_DUPLICATE_KEY"
    }
}
