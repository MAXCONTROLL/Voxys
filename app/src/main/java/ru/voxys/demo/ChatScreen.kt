package ru.voxys.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    onDraftChange: (String) -> Unit,
    onSendClick: () -> Unit,
    onToggleEmoji: () -> Unit,
    onEmojiClick: (String) -> Unit,
    onStartUploadDemo: () -> Unit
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
    val visualMessages = remember(state.messages) { state.messages.asReversed() }

    LaunchedEffect(state.messages.size) {
        scrollToLastMessage(listState, state.messages.size)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        TopAppBar(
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
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                reverseLayout = true,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = visualMessages,
                    key = { it.localId }
                ) { message ->
                    MessageBubble(message = message)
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

        HorizontalDivider()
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
private fun MessageBubble(message: ChatUiMessage) {
    val isClient = message.author == MessageAuthor.Client
    val bubbleColor = if (isClient) Color(0xFF3D66FF) else Color(0xFFF5F5F7)
    val textColor = if (isClient) Color.White else Color(0xFF1A1A1A)
    val statusColor = if (isClient) Color.White.copy(alpha = 0.85f) else Color(0xFF6F6F75)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isClient) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.82f)
                .clip(RoundedCornerShape(14.dp))
                .background(bubbleColor)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = if (isClient) Alignment.End else Alignment.Start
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
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                message.createdAt?.let { createdAt ->
                    Text(
                        text = createdAt.extractTime(),
                        color = statusColor,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Text(
                    text = message.status.asIndicator(),
                    color = statusColor,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

@Composable
private fun MessageInputBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSendClick: () -> Unit,
    onToggleEmoji: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        IconButton(onClick = { }) {
            Icon(
                imageVector = Icons.Outlined.AttachFile,
                contentDescription = "Attach",
                tint = Color(0xFF8D8E95)
            )
        }

        TextField(
            value = draft,
            onValueChange = onDraftChange,
            placeholder = { Text("Type message...") },
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp, max = 130.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color(0xFFF6F6F8),
                unfocusedContainerColor = Color(0xFFF6F6F8),
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            ),
            shape = RoundedCornerShape(16.dp)
        )

        IconButton(onClick = onToggleEmoji) {
            Icon(
                imageVector = Icons.Outlined.EmojiEmotions,
                contentDescription = "Emoji",
                tint = Color(0xFF8D8E95)
            )
        }

        IconButton(onClick = onSendClick, enabled = draft.isNotBlank()) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = "Send",
                tint = if (draft.isNotBlank()) Color(0xFF3D66FF) else Color(0xFFB0B1B8)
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

private fun MessageStatus.asIndicator(): String = when (this) {
    MessageStatus.Sending -> "..."
    MessageStatus.Sent -> "✓"
    MessageStatus.Failed -> "!"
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
