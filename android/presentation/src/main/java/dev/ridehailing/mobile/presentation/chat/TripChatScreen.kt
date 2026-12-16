package dev.ridehailing.mobile.presentation.chat

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.ridehailing.mobile.domain.chat.ChatMessage
import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.OfflineBanner
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.PillShape
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import kotlinx.coroutines.delay

/**
 * Shared Rider/Driver Trip chat screen, restyled in the TỚI visual language:
 * cream sand canvas, navy header, coral accents and rounded white product
 * surfaces.
 *
 * Polling is lifecycle-bound: it runs only while this destination is at least
 * STARTED, and stops when the screen is left or the app is backgrounded.
 */
@Composable
fun TripChatScreen(
    viewModel: TripChatViewModel,
    onNavigateBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.onAction(TripChatUiAction.ChatVisible)
            try {
                while (true) {
                    delay(CHAT_POLL_INTERVAL_MS)
                    viewModel.onAction(TripChatUiAction.Poll)
                }
            } finally {
                viewModel.onAction(TripChatUiAction.ChatHidden)
            }
        }
    }

    TripChatScreenContent(
        uiState = uiState,
        viewerRole = viewModel.viewerRole,
        onAction = viewModel::onAction,
        onNavigateBack = onNavigateBack,
        modifier = modifier
    )
}

@Composable
fun TripChatScreenContent(
    uiState: TripChatUiState,
    viewerRole: ChatSenderRole,
    onAction: (TripChatUiAction) -> Unit,
    onNavigateBack: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val content = uiState as? TripChatUiState.Content
    // The navy header sits under the status bar; the composer stays on a
    // light surface, so only the status-bar icons flip to light.
    ChatSystemBars()

    MaterialTheme(colorScheme = ToiChatColorScheme) {
        AppScaffold(
            modifier = modifier,
            containerColor = ToiBrand.Sand,
            topBar = {
                ChatTopBar(
                    viewerRole = viewerRole,
                    statusText = chatHeaderStatusText(uiState),
                    statusColor = chatHeaderStatusColor(uiState),
                    unreadCount = content?.unreadCount ?: 0,
                    onNavigateBack = onNavigateBack
                )
            }
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // AppScaffold's default insets already include the keyboard
                    // (safeDrawing), so contentPadding lifts the composer. A second
                    // imePadding() doubled the inset and pushed the input off screen.
                    .padding(contentPadding)
            ) {
                when (uiState) {
                    is TripChatUiState.Loading -> LoadingState(
                        message = "Đang tải trò chuyện…",
                        modifier = Modifier.fillMaxSize()
                    )
                    is TripChatUiState.InitialError -> ErrorState(
                        title = "Không thể tải trò chuyện",
                        message = uiState.message,
                        retryText = "Thử lại",
                        onRetryClick = { onAction(TripChatUiAction.RetryLoad) },
                        modifier = Modifier.fillMaxSize()
                    )
                    is TripChatUiState.Content -> ChatContent(
                        state = uiState,
                        viewerRole = viewerRole,
                        onAction = onAction
                    )
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.ChatContent(
    state: TripChatUiState.Content,
    viewerRole: ChatSenderRole,
    onAction: (TripChatUiAction) -> Unit
) {
    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        when {
            state.messages.isNotEmpty() -> MessageList(
                messages = state.messages,
                viewerRole = viewerRole,
                otherLastReadMessageId = state.otherLastReadMessageId,
                modifier = Modifier.fillMaxSize().testTag("chat_message_list")
            )
            state.isClosed -> ChatStateBody(
                icon = Icons.Rounded.Lock,
                title = "Chuyến đã kết thúc",
                message = "Trò chuyện chỉ khả dụng khi chuyến đang hoạt động.",
                testTag = "chat_closed_state",
                modifier = Modifier.fillMaxSize()
            )
            else -> ChatStateBody(
                icon = Icons.Rounded.ChatBubbleOutline,
                title = "Chưa có tin nhắn",
                message = "Hãy bắt đầu trò chuyện với " +
                    if (viewerRole == ChatSenderRole.RIDER) "tài xế." else "hành khách.",
                testTag = "chat_empty_state",
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    val pollError = state.pollError
    if (!state.isClosed && pollError != null) {
        OfflineBanner(
            message = pollError,
            modifier = Modifier
                .padding(horizontal = Spacing.medium)
                .padding(bottom = Spacing.small)
                .testTag("chat_poll_error")
        )
    }

    when {
        state.isClosed && state.messages.isNotEmpty() -> ClosedChatFooter()
        state.isClosed -> Unit
        else -> ChatComposer(state = state, onAction = onAction)
    }
}

@Composable
private fun MessageList(
    messages: List<ChatMessage>,
    viewerRole: ChatSenderRole,
    otherLastReadMessageId: String?,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(
            horizontal = Spacing.medium,
            vertical = Spacing.medium
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items = messages, key = { it.id }) { message ->
            MessageBubble(
                message = message,
                mine = message.senderRole == viewerRole,
                readReceiptText = readReceiptTextFor(
                    messages = messages,
                    viewerRole = viewerRole,
                    otherLastReadMessageId = otherLastReadMessageId,
                    messageId = message.id
                )
            )
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    mine: Boolean,
    readReceiptText: String?
) {
    val bubbleStyle = chatBubbleStyleFor(message.senderRole)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_message_${message.id}"),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier.widthIn(max = 300.dp),
            horizontalAlignment = if (mine) Alignment.End else Alignment.Start
        ) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 20.dp,
                    topEnd = 20.dp,
                    bottomStart = if (mine) 20.dp else 6.dp,
                    bottomEnd = if (mine) 6.dp else 20.dp
                ),
                color = bubbleStyle.container,
                contentColor = bubbleStyle.content,
                border = bubbleStyle.border
            ) {
                Text(
                    text = message.body,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
            Row(
                modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatChatTimestamp(message.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.testTag("chat_timestamp_${message.id}")
                )
                if (readReceiptText != null) {
                    Text(
                        text = readReceiptText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = ChatCoralInk,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .testTag("chat_read_receipt_${message.id}")
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatComposer(
    state: TripChatUiState.Content,
    onAction: (TripChatUiAction) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_composer"),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = Color.White,
        contentColor = ToiBrand.Navy,
        shadowElevation = 16.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.medium)
                .padding(top = 12.dp, bottom = 10.dp)
        ) {
            if (state.sendError != null) {
                SendErrorRow(state = state, onAction = onAction)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = { onAction(TripChatUiAction.DraftChanged(it)) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_input"),
                    enabled = !state.isSending,
                    placeholder = { Text("Nhập tin nhắn…") },
                    singleLine = true,
                    isError = state.exceedsLimit,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ToiBrand.Coral,
                        unfocusedBorderColor = ToiBrand.Line,
                        disabledBorderColor = ToiBrand.Line,
                        focusedContainerColor = ToiBrand.Sand,
                        unfocusedContainerColor = ToiBrand.Sand,
                        disabledContainerColor = ToiBrand.Sand,
                        focusedTextColor = ToiBrand.Navy,
                        unfocusedTextColor = ToiBrand.Navy,
                        disabledTextColor = ToiBrand.Muted,
                        cursorColor = ToiBrand.Coral,
                        focusedPlaceholderColor = ToiBrand.Muted,
                        unfocusedPlaceholderColor = ToiBrand.Muted,
                        disabledPlaceholderColor = ToiBrand.Muted
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (state.canSend) onAction(TripChatUiAction.Send)
                        }
                    )
                )
                Spacer(modifier = Modifier.width(Spacing.small))
                FilledIconButton(
                    onClick = { onAction(TripChatUiAction.Send) },
                    enabled = state.canSend,
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("chat_send_button"),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = ToiBrand.Coral,
                        contentColor = Color.White,
                        disabledContainerColor = if (state.isSending) {
                            ToiBrand.Coral.copy(alpha = 0.72f)
                        } else {
                            ToiBrand.Line
                        },
                        disabledContentColor = if (state.isSending) {
                            Color.White
                        } else {
                            ToiBrand.Muted
                        }
                    )
                ) {
                    if (state.isSending) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(20.dp)
                                .clearAndSetSemantics {},
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Gửi tin nhắn",
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
            val helperText = when {
                state.exceedsLimit ->
                    "Tối đa ${TripChatUiState.MAX_MESSAGE_LENGTH} ký tự."
                state.draft.isNotEmpty() ->
                    "${state.characterCount}/${TripChatUiState.MAX_MESSAGE_LENGTH}"
                else -> null
            }
            if (helperText != null) {
                Text(
                    text = helperText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state.exceedsLimit) {
                        MaterialTheme.colorScheme.error
                    } else {
                        ToiBrand.Muted
                    },
                    textAlign = TextAlign.End,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, end = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun SendErrorRow(
    state: TripChatUiState.Content,
    onAction: (TripChatUiAction) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = Spacing.small)
            .testTag("chat_send_error"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = state.sendError.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .weight(1f)
                .padding(start = 6.dp)
        )
        TextButton(
            onClick = { onAction(TripChatUiAction.RetrySend) },
            enabled = state.canSend,
            contentPadding = PaddingValues(horizontal = 8.dp),
            colors = ButtonDefaults.textButtonColors(
                contentColor = ToiBrand.Navy,
                disabledContentColor = ToiBrand.Muted
            )
        ) {
            Text(
                text = "Thử lại",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ChatTopBar(
    viewerRole: ChatSenderRole,
    statusText: String,
    statusColor: Color,
    unreadCount: Int,
    onNavigateBack: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp),
        color = ToiBrand.Navy,
        contentColor = Color.White,
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    start = Spacing.small,
                    end = Spacing.medium,
                    top = Spacing.small,
                    bottom = 14.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onNavigateBack,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .testTag("chat_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Quay lại",
                    tint = Color.White
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Trò chuyện",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.width(Spacing.small))
                    ChatRolePill(viewerRole = viewerRole)
                }
                Row(
                    modifier = Modifier.padding(top = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(color = statusColor, shape = CircleShape)
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
            val badgeText = unreadBadgeText(unreadCount)
            if (badgeText != null) {
                ChatUnreadBadge(text = badgeText)
            }
        }
    }
}

@Composable
private fun ChatRolePill(viewerRole: ChatSenderRole) {
    Surface(
        shape = PillShape,
        color = ToiBrand.Coral.copy(alpha = 0.20f),
        contentColor = ToiBrand.TealBright
    ) {
        Text(
            text = chatPeerRoleBadge(viewerRole),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun ChatUnreadBadge(text: String) {
    Surface(
        modifier = Modifier.testTag("chat_unread_badge"),
        shape = PillShape,
        color = ToiBrand.Amber,
        contentColor = ToiBrand.Navy
    ) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 26.dp, minHeight = 26.dp)
                .padding(horizontal = 7.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ChatStateBody(
    icon: ImageVector,
    title: String,
    message: String,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .padding(Spacing.large)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .background(color = ToiBrand.Mint, shape = CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ToiBrand.Coral,
                modifier = Modifier.size(28.dp)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = Spacing.medium)
                .semantics { heading() }
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = ToiBrand.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

@Composable
private fun ClosedChatFooter() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.medium, vertical = Spacing.small)
            .testTag("chat_closed_banner"),
        shape = RoundedCornerShape(18.dp),
        color = ToiBrand.Navy,
        contentColor = Color.White
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(Color.White.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = ToiBrand.Amber,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.padding(start = 10.dp)) {
                Text(
                    text = "Chuyến đã kết thúc",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "Trò chuyện đã đóng.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.70f)
                )
            }
        }
    }
}

/**
 * The header sits under the status bar, so keep its icons light while this
 * screen is composed and restore the previous appearance on exit.
 */
@Composable
private fun ChatSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val controller = view.context.findActivity()?.window?.let {
            WindowCompat.getInsetsController(it, view)
        }
        val oldStatus = controller?.isAppearanceLightStatusBars
        val oldNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = true
        onDispose {
            controller?.let { c ->
                if (oldStatus != null) c.isAppearanceLightStatusBars = oldStatus
                if (oldNav != null) c.isAppearanceLightNavigationBars = oldNav
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private data class ChatBubbleStyle(
    val container: Color,
    val content: Color,
    val border: BorderStroke?
)

/**
 * Role identity follows the sender, not the viewer: riders get the warm peach
 * bubble, drivers the deep navy one. Alignment still marks the viewer's side.
 */
private fun chatBubbleStyleFor(role: ChatSenderRole): ChatBubbleStyle =
    if (role == ChatSenderRole.RIDER) {
        ChatBubbleStyle(
            container = ToiBrand.Mint,
            content = ToiBrand.Navy,
            border = BorderStroke(1.dp, ToiBrand.Coral.copy(alpha = 0.26f))
        )
    } else {
        ChatBubbleStyle(
            container = ToiBrand.Navy,
            content = Color.White,
            border = null
        )
    }

private fun chatHeaderStatusColor(uiState: TripChatUiState): Color = when (uiState) {
    is TripChatUiState.Loading -> ToiBrand.Amber
    is TripChatUiState.InitialError -> ChatErrorInk
    is TripChatUiState.Content ->
        if (uiState.isClosed) ChatClosedDot else ToiBrand.OnlineBright
}

/** Dark coral reserved for small confirming text on the sand canvas. */
private val ChatCoralInk = Color(0xFFB23A1B)

private val ChatClosedDot = Color(0xFF8F96A3)

private val ChatErrorInk = Color(0xFFFF9E92)

/**
 * Light-only TỚI chat scheme. Design-system theme files are shared with other
 * owners, so the cream/ink/coral remap stays scoped to this screen.
 */
private val ToiChatColorScheme = LightColorScheme.copy(
    primary = ToiBrand.Coral,
    onPrimary = ToiBrand.Navy,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = ToiBrand.Navy,
    // White message text on the outgoing bubble: BrandCoral is 3.10:1 and
    // fails AA, ToiBrand.Teal (the deep action coral) is 5.54:1.
    secondary = ToiBrand.Teal,
    onSecondary = Color.White,
    secondaryContainer = ToiBrand.Mint,
    onSecondaryContainer = ToiBrand.Navy,
    tertiary = Color(0xFF8A5A00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFF0D5),
    onTertiaryContainer = Color(0xFF553500),
    background = ToiBrand.Sand,
    onBackground = ToiBrand.Navy,
    surface = Color.White,
    onSurface = ToiBrand.Navy,
    surfaceVariant = Color(0xFFF1ECE4),
    onSurfaceVariant = ToiBrand.Muted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF4EFE8),
    surfaceContainerHigh = Color(0xFFEDE6DD),
    surfaceContainerHighest = Color(0xFFE6DED3),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line,
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFFE3DD),
    onErrorContainer = Color(0xFF6E1A0B)
)

private const val CHAT_POLL_INTERVAL_MS = 2_000L
