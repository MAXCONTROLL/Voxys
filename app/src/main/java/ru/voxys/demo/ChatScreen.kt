package ru.voxys.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Если до самых старых среди уже показанных позиций в списке осталось не больше стольких элементов —
 * запросить следующую страницу (только после жеста пользователя — см. [historyOlderPrefetchNestedScrollConnection]).
 */
private const val HistoryPrefetchOldestDistanceItems = 4

/** Снимок условий догрузки (без мутаций), чтобы делать distinctUntilChanged. */
private data class HistoryPrefetchSnapshot(
    val userScrollEligible: Boolean,
    val maxVisibleIndex: Int,
    val totalItemsCount: Int,
    val listIsScrollable: Boolean
)

/**
 * С `reverseLayout=true` после догрузки старых строк индекс «старого края» остаётся в вьюпорте,
 * и условие «мы у самых старых» остаётся истинным → без этого флага запросы идут цепочкой без нового скролла.
 */
private fun historyOlderPrefetchNestedScrollConnection(
    userScrollEligibleForNextOlderPage: MutableState<Boolean>
): NestedScrollConnection =
    object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource
        ): Offset {
            if (source == NestedScrollSource.UserInput) {
                val dy = consumed.y + available.y
                if (dy != 0f) userScrollEligibleForNextOlderPage.value = true
            }
            return Offset.Zero
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    onDraftChange: (String) -> Unit,
    onSendClick: () -> Unit,
    onToggleEmoji: () -> Unit,
    onEmojiClick: (String) -> Unit,
    onStartUploadDemo: () -> Unit,
    onNearOldestLoadedMessages: () -> Unit = {}
) {
    val listState = rememberLazyListState()
    val emptyStateComposition by rememberLottieComposition(
        LottieCompositionSpec.Url(
            "https://raw.githubusercontent.com/airbnb/lottie-android/master/sample/src/main/assets/LottieLogo1.json"
        )
    )
    val emptyStateProgress by animateLottieCompositionAsState(
        composition = emptyStateComposition,
        iterations = LottieConstants.IterateForever
    )
    val uploadDemoComposition by rememberLottieComposition(
        LottieCompositionSpec.Url(
            "https://raw.githubusercontent.com/airbnb/lottie-android/master/sample/src/main/assets/LottieLogo1.json"
        )
    )
    val chatEntries = remember(state.messages) { buildChatListEntries(state.messages) }

    /** Разрешение на следующий запрос «старее» только после пользовательского скролла (не программного). */
    val userEligibleForOlderPage = remember { mutableStateOf(false) }
    val historyOlderPrefetchNested = remember {
        historyOlderPrefetchNestedScrollConnection(userEligibleForOlderPage)
    }

    val latestUiState by rememberUpdatedState(state)

    LaunchedEffect(state.scrollToLatestNonce) {
        if (chatEntries.isNotEmpty()) {
            scrollToLastMessage(listState, chatEntries.size)
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow {
            val eligible = userEligibleForOlderPage.value
            val layout = listState.layoutInfo
            val infos = layout.visibleItemsInfo
            val total = layout.totalItemsCount
            val maxVisibleIndex = infos.maxOfOrNull { it.index } ?: -1
            val scrollableVertically =
                listState.canScrollBackward || listState.canScrollForward
            HistoryPrefetchSnapshot(
                userScrollEligible = eligible,
                maxVisibleIndex = maxVisibleIndex,
                totalItemsCount = total,
                listIsScrollable = scrollableVertically
            )
        }
            .distinctUntilChanged()
            .debounce(120)
            .collectLatest { snap ->
                val s = latestUiState
                if (!s.historyHasMore || s.isLoadingOlderHistory) return@collectLatest
                if (snap.totalItemsCount <= 0 || snap.maxVisibleIndex < 0) return@collectLatest
                if (!snap.listIsScrollable) return@collectLatest
                if (!snap.userScrollEligible) return@collectLatest
                if (snap.maxVisibleIndex < snap.totalItemsCount - HistoryPrefetchOldestDistanceItems) return@collectLatest

                userEligibleForOlderPage.value = false
                onNearOldestLoadedMessages()
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.White,
                titleContentColor = Color(0xFF1A1A1A)
            ),
            title = {
                Text(
                    text = "Voxys Chat ${state.currentClientId?.let { "(id=$it)" } ?: ""}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            actions = {
                val connectionColor = if (state.isRealtimeConnected) Color(0xFF34A853) else Color(0xFFE53935)
                Box(
                    modifier = Modifier
                        .padding(end = 16.dp)
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(connectionColor)
                )
            }
        )

        state.lastError?.let { errorText ->
            Text(
                text = errorText,
                color = Color(0xFFB3261E),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )
        }

        if (state.isOperatorTyping) {
            Text(
                text = "Оператор печатает...",
                color = Color(0xFF6F6F75),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        state.lastSocketEvent?.let { event ->
            Text(
                text = "Socket: $event (#${state.socketEventCount})",
                color = Color(0xFF6F6F75),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
            )
        }

        // Temporarily hidden; keep component for quick re-enable.
        // UploadDemoPanel(
        //     progress = state.uploadDemoProgress,
        //     isRunning = state.isUploadDemoRunning,
        //     composition = uploadDemoComposition,
        //     onStart = onStartUploadDemo
        // )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (state.isLoadingOlderHistory) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .size(22.dp),
                    strokeWidth = 2.dp,
                    color = Color(0xFF3567FF)
                )
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(historyOlderPrefetchNested),
                reverseLayout = true,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = chatEntries,
                    key = { entry ->
                        when (entry) {
                            is ChatListEntry.MessageRow -> entry.message.localId
                            is ChatListEntry.DateRow -> "day-${entry.dayKey}"
                        }
                    },
                    contentType = { entry ->
                        when (entry) {
                            is ChatListEntry.MessageRow -> 1
                            is ChatListEntry.DateRow -> 2
                        }
                    }
                ) { entry ->
                    when (entry) {
                        is ChatListEntry.MessageRow -> MessageBubble(message = entry.message)
                        is ChatListEntry.DateRow -> DateSeparatorRow(entry.label)
                    }
                }
            }

            if (state.messages.isEmpty()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (emptyStateComposition != null) {
                        LottieAnimation(
                            composition = emptyStateComposition,
                            progress = { emptyStateProgress },
                            modifier = Modifier.size(120.dp)
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(36.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (state.isLoading) "Загрузка истории..." else "Сообщений пока нет",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF6F6F75)
                    )
                }
            }
        }

        if (state.isEmojiPanelVisible) {
            EmojiPanel(
                onEmojiClick = onEmojiClick,
                onCloseClick = onToggleEmoji
            )
        }

        HorizontalDivider(Modifier.padding(horizontal = 20.dp))
        MessageInputBar(
            draft = state.draft,
            onDraftChange = onDraftChange,
            onSendClick = onSendClick,
            onToggleEmoji = onToggleEmoji,
            modifier = Modifier
                .navigationBarsPadding()
                .imePadding()
        )
    }
}

@Composable
private fun UploadDemoPanel(
    progress: Float,
    isRunning: Boolean,
    composition: LottieComposition?,
    onStart: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF6F6F8))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Фейковая загрузка файла (debug)",
                style = MaterialTheme.typography.bodyMedium
            )
            Button(onClick = onStart, enabled = !isRunning) {
                Text(if (isRunning) "Идет..." else "Запустить")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.size(72.dp),
                    color = Color(0xFF3D66FF),
                    trackColor = Color(0xFFDDE3FF)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text("Compose ${(progress * 100).toInt()}%")
            }

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (composition != null) {
                    LottieAnimation(
                        composition = composition,
                        progress = { progress },
                        modifier = Modifier.size(72.dp)
                    )
                } else {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(72.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text("Lottie ${(progress * 100).toInt()}%")
            }
        }
    }
}

@Composable
private fun DateSeparatorRow(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp),
            color = Color(0xFF1A1A1A).copy(alpha = 0.5f)
        )
    }
}

@Composable
private fun MessageBubble(message: ChatUiMessage) {
    val isClient = message.author == MessageAuthor.Client
    val configuration = LocalConfiguration.current
    val listHorizontalPaddingDp = 10.dp
    val rawContentMax = configuration.screenWidthDp.dp - listHorizontalPaddingDp
    val contentAvailable = rawContentMax.coerceAtLeast(0.dp)
    val maxBubbleWidth = (contentAvailable * 0.82f).coerceAtLeast(120.dp)
    val maxMessageTextWidth = (maxBubbleWidth - 28.dp).coerceAtLeast(56.dp)

    val bubbleColor =
        if (isClient) Color(0xFF3567FF) else Color(0x081A1A1A)
    val textColor = if (isClient) Color.White else Color(0xFF1A1A1A)
    val statusColor = if (isClient) Color.White.copy(alpha = 0.85f) else Color(0xFF6F6F75)
    val bubbleShape = RoundedCornerShape(
        topStart = 12.dp,
        topEnd = 12.dp,
        bottomEnd = if (isClient) 4.dp else 12.dp,
        bottomStart = if (isClient) 12.dp else 4.dp
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isClient) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = maxBubbleWidth)
                .width(IntrinsicSize.Max)
                .wrapContentWidth(
                    align = if (isClient) Alignment.End else Alignment.Start
                )
                .wrapContentHeight()
                .clip(bubbleShape)
                .background(bubbleColor)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = if (isClient) "You" else "Operator",
                color = textColor.copy(alpha = 0.9f),
                style = MaterialTheme.typography.labelSmall
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = message.text.ifBlank { " " },
                color = textColor,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Start,
                modifier = Modifier.widthIn(max = maxMessageTextWidth)
            )
            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                message.createdAt?.let { createdAt ->
                    Text(
                        text = createdAt.extractTime(),
                        color = statusColor,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                if (isClient) {
                    ClientReceiptStatus(message = message, statusColor = statusColor)
                }
            }
        }
    }
}

private val InputBarIconGap = 12.dp

@Composable
private fun MessageInputBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSendClick: () -> Unit,
    onToggleEmoji: () -> Unit,
    modifier: Modifier = Modifier
) {
    val attachInteractions = remember { MutableInteractionSource() }
    val emojiInteractions = remember { MutableInteractionSource() }
    val cameraInteractions = remember { MutableInteractionSource() }
    val sendInteractions = remember { MutableInteractionSource() }
    val canSend = draft.isNotBlank()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp,  end= 20.dp, top = 6.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.paper_clip_ic),
            contentDescription = "Attach",
            modifier = Modifier
                .size(20.dp)
                .clickable(
                    interactionSource = attachInteractions,
                    indication = null,
                    role = Role.Button,
                    onClick = { }
                ),
            tint = Color.Unspecified
        )

        Spacer(modifier = Modifier.width(InputBarIconGap))

        val inputTextStyle = MaterialTheme.typography.bodyLarge
        BasicTextField(
            value = draft,
            onValueChange = onDraftChange,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp, max = 130.dp),
            textStyle = inputTextStyle.copy(color = Color(0xFF1A1A1A)),
            cursorBrush = SolidColor(Color(0xFF3567FF)),
            maxLines = 5,
            minLines = 1,
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .padding(horizontal = 0.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "Typing message...",
                            style = inputTextStyle,
                            color = Color(0xFF8D8E95)
                        )
                    }
                    innerTextField()
                }
            }
        )

        Spacer(modifier = Modifier.width(InputBarIconGap))

        Row(
            horizontalArrangement = Arrangement.spacedBy(InputBarIconGap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.emoji_ic),
                contentDescription = "Emoji",
                modifier = Modifier
                    .size(16.dp)
                    .clickable(
                        interactionSource = emojiInteractions,
                        indication = null,
                        role = Role.Button,
                        onClick = onToggleEmoji
                    ),
                tint = Color.Unspecified
            )

            Icon(
                painter = painterResource(R.drawable.camera_ic),
                contentDescription = "Camera",
                modifier = Modifier
                    .size(16.dp)
                    .clickable(
                        interactionSource = cameraInteractions,
                        indication = null,
                        role = Role.Button,
                        onClick = { }
                    ),
                tint = Color.Unspecified
            )

            Icon(
                painter = painterResource(
                    if (canSend) R.drawable.send_message_ic else R.drawable.send_message_disabled_ic
                ),
                contentDescription = "Send",
                modifier = Modifier
                    .size(24.dp)
                    .clickable(
                        interactionSource = sendInteractions,
                        indication = null,
                        enabled = canSend,
                        role = Role.Button,
                        onClick = onSendClick
                    ),
                tint = Color.Unspecified
            )
        }
    }
}

@Composable
private fun EmojiPanel(
    onEmojiClick: (String) -> Unit,
    onCloseClick: () -> Unit
) {
    val emojis = remember {
        listOf(
            "😀", "😁", "😂", "🤣", "😊", "😍", "😘", "😎",
            "🤔", "😢", "😭", "😡", "👍", "🙏", "🔥", "🎉",
            "❤️", "💙", "👏", "👀", "✅", "🤝", "💬", "📎"
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFFF7F7FA))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Close emoji panel",
                tint = Color(0xFF8D8E95),
                modifier = Modifier
                    .size(18.dp)
                    .clickable { onCloseClick() }
            )
        }

        emojis.chunked(8).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                row.forEach { emoji ->
                    Text(
                        text = emoji,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier
                            .padding(4.dp)
                            .clickable { onEmojiClick(emoji) }
                    )
                }
            }
        }
    }
}

private suspend fun scrollToLastMessage(listState: LazyListState, size: Int) {
    if (size > 0) {
        listState.animateScrollToItem(0)
    }
}

@Composable
private fun ClientReceiptStatus(message: ChatUiMessage, statusColor: Color) {
    when (message.status) {
        MessageStatus.Sending -> Text(
            text = "…",
            color = statusColor,
            style = MaterialTheme.typography.labelSmall
        )
        MessageStatus.Failed -> Text(
            text = "!",
            color = statusColor,
            style = MaterialTheme.typography.labelSmall
        )
        MessageStatus.Sent -> {
            val read = message.isReadOnServer == true
            Icon(
                painter = painterResource(
                    if (read) R.drawable.two_checks_ic else R.drawable.one_check_ic
                ),
                contentDescription = if (read) {
                    "Сообщение прочитано"
                } else {
                    "Сообщение доставлено"
                },
                modifier = Modifier.size(20.dp),
                tint = Color.White
            )
        }
    }
}

private fun String.extractTime(): String {
    val value = trim()
    val tIndex = value.indexOf('T')
    return if (tIndex >= 0 && value.length >= tIndex + 6) {
        value.substring(tIndex + 1, tIndex + 6)
    } else if (value.length >= 5) {
        value.takeLast(5)
    } else {
        value
    }
}
