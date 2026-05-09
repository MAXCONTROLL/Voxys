package ru.voxys.demo

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.core.text.HtmlCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.voxys.sdk.ChatMessageDto
import ru.voxys.sdk.VoxysChatSdk
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

private const val LOG_TAG = "VoxysDemo"

data class ChatUiState(
    val isLoading: Boolean = false,
    /** Подгрузка более старых страниц истории (не стартовый bootstrap). */
    val isLoadingOlderHistory: Boolean = false,
    /** Есть ли смысл запрашивать ещё историю (размер последней страницы и наличие курсора `id` в ответе). */
    val historyHasMore: Boolean = true,
    /**
     * Увеличивается только когда нужно промотать список к последним сообщениям
     * (первый экран, отправка, realtime), не при пагинации вверх.
     */
    val scrollToLatestNonce: Long = 0L,
    val isRealtimeConnected: Boolean = false,
    val isOperatorTyping: Boolean = false,
    val lastSocketEvent: String? = null,
    val socketEventCount: Int = 0,
    val currentClientId: Long? = null,
    val draft: String = "",
    val isEmojiPanelVisible: Boolean = false,
    val uploadDemoProgress: Float = 0f,
    val isUploadDemoRunning: Boolean = false,
    val messages: List<ChatUiMessage> = emptyList(),
    val lastError: String? = null
)

data class ChatUiMessage(
    val localId: String = UUID.randomUUID().toString(),
    val serverId: String? = null,
    val serverMessageId: Long? = null,
    val author: MessageAuthor,
    val text: String,
    val createdAt: String? = null,
    /** Со стороны history/send: сообщение оператором прочитано (✓✓). Только для [MessageAuthor.Client]. */
    val isReadOnServer: Boolean? = null,
    val status: MessageStatus = MessageStatus.Sent
)

enum class MessageAuthor {
    Client,
    Operator
}

enum class MessageStatus {
    Sending,
    Sent,
    Failed
}

data class DemoSession(
    val clientId: Long,
    val token: String?,
    val name: String?,
    val phone: String?,
    val transport: String?
)

class DemoSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("voxys_demo_session", Context.MODE_PRIVATE)

    fun load(): DemoSession? {
        val id = prefs.getLong("client_id", -1L)
        if (id <= 0L) return null

        return DemoSession(
            clientId = id,
            token = prefs.getString("token", null),
            name = prefs.getString("name", null),
            phone = prefs.getString("phone", null),
            transport = prefs.getString("transport", null)
        )
    }

    fun save(session: DemoSession) {
        prefs.edit()
            .putLong("client_id", session.clientId)
            .putString("token", session.token)
            .putString("name", session.name)
            .putString("phone", session.phone)
            .putString("transport", session.transport)
            .apply()
    }
}

class ChatViewModel(
    private val sdk: VoxysChatSdk,
    private val sessionStore: DemoSessionStore
) : ViewModel() {
    private var typingResetJob: Job? = null

    private val olderHistoryInFlight = AtomicBoolean(false)

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var started = false

    fun start() {
        if (started) return
        started = true

        viewModelScope.launch {
            bootstrap()
        }
    }

    fun onDraftChanged(value: String) {
        _uiState.update { it.copy(draft = value) }
    }

    fun toggleEmojiPanel() {
        _uiState.update { it.copy(isEmojiPanelVisible = !it.isEmojiPanelVisible) }
    }

    fun appendEmoji(emoji: String) {
        _uiState.update { state ->
            state.copy(draft = state.draft + emoji, isEmojiPanelVisible = false)
        }
    }

    /**
     * Вызывать из UI, когда пользователь доскроллил почти до самых старых сообщений
     * ([reverseLayout]: визуально «верх» списка — большие индексы).
     */
    fun loadOlderHistoryIfNeeded() {
        val s = _uiState.value
        if (!s.historyHasMore || s.isLoadingOlderHistory || s.isLoading) return
        if (!olderHistoryInFlight.compareAndSet(false, true)) return

        viewModelScope.launch {
            val messagesBeforeFetch = _uiState.value.messages
                val cursorRequested = messagesBeforeFetch.oldestHistoryCursor()
                try {
                    _uiState.update { it.copy(isLoadingOlderHistory = true) }

                if (cursorRequested == null) {
                    Log.w(
                        LOG_TAG,
                        "Догрузка истории невозможна: у самого старого сообщения в UI нет serverId/messageId. Пагинация отключена."
                    )
                    _uiState.update { it.copy(historyHasMore = false) }
                    return@launch
                }

                val batch = runCatching { sdk.loadHistoryPage(beforeCursor = cursorRequested) }
                    .onFailure { error ->
                        Log.e(LOG_TAG, "Older history page failed", error)
                        _uiState.update {
                            it.copy(lastError = error.message ?: "History load failed")
                        }
                    }
                    .getOrDefault(emptyList())

                if (batch.isEmpty()) {
                    Log.d(LOG_TAG, "History older: cursor=$cursorRequested пустой ответ, пагинация остановлена.")
                    _uiState.update { it.copy(historyHasMore = false) }
                } else {
                    val newInBatch = batch.count { dto ->
                        !messagesBeforeFetch.alreadyHasServerMessage(dto)
                    }
                    logHistoryPageDiagnostics(
                        phase = "older",
                        historyCursor = cursorRequested,
                        batch = batch,
                        newInBatch = newInBatch,
                        uiMessageCountBefore = messagesBeforeFetch.size
                    )
                    if (newInBatch == 0) {
                        Log.w(
                            LOG_TAG,
                            "История: cursor=$cursorRequested вернула только уже известные сообщения " +
                                "(проверьте семантику `Id` на бэкенде или формат ответа). Повторные запросы отключены."
                        )
                        _uiState.update { it.copy(historyHasMore = false) }
                    } else {
                        notifyServerReadReceipts(batch)
                        mergeServerMessages(batch, scrollToLatest = false)
                        if (batch.size < sdk.historyPageSize) {
                            _uiState.update { it.copy(historyHasMore = false) }
                        }
                    }
                }
            } finally {
                _uiState.update { it.copy(isLoadingOlderHistory = false) }
                olderHistoryInFlight.set(false)
            }
        }
    }

    fun startUploadDemo() {
        if (_uiState.value.isUploadDemoRunning) return

        viewModelScope.launch {
            _uiState.update { it.copy(isUploadDemoRunning = true, uploadDemoProgress = 0f) }

            var progress = 0f
            while (progress < 1f) {
                val (minStep, maxStep, pauseMs) = when {
                    progress < 0.55f -> Triple(0.08f, 0.14f, 120L) // fast start
                    progress < 0.85f -> Triple(0.02f, 0.05f, 220L) // medium phase
                    else -> Triple(0.003f, 0.015f, 320L) // slow finish
                }

                val delta = Random.nextDouble(minStep.toDouble(), maxStep.toDouble()).toFloat()
                progress = (progress + delta).coerceAtMost(1f)
                _uiState.update { it.copy(uploadDemoProgress = progress) }
                delay(pauseMs)
            }

            delay(350L)
            _uiState.update { it.copy(isUploadDemoRunning = false) }
        }
    }

    fun sendDraft() {
        val text = _uiState.value.draft.trim()
        if (text.isEmpty()) return

        val pendingMessage = ChatUiMessage(
            author = MessageAuthor.Client,
            text = text,
            isReadOnServer = null,
            status = MessageStatus.Sending
        )

        _uiState.update { state ->
            state.copy(
                draft = "",
                messages = state.messages + pendingMessage,
                scrollToLatestNonce = state.scrollToLatestNonce + 1
            )
        }

        viewModelScope.launch {
            runCatching {
                sdk.sendMessage(text)
            }.onSuccess { serverMessage ->
                val ackMessage = mapServerMessage(serverMessage).copy(
                    localId = pendingMessage.localId,
                    author = MessageAuthor.Client,
                    status = MessageStatus.Sent,
                    isReadOnServer = serverMessage.isRead
                )

                _uiState.update { state ->
                    state.copy(messages = state.messages.replaceByLocalId(pendingMessage.localId, ackMessage))
                }
            }.onFailure { error ->
                Log.e(LOG_TAG, "Send failed", error)
                _uiState.update { state ->
                    state.copy(
                        messages = state.messages.markFailed(pendingMessage.localId),
                        lastError = error.message ?: "Message send failed"
                    )
                }
            }
        }
    }

    private suspend fun bootstrap() {
        _uiState.update { it.copy(isLoading = true, lastError = null) }

        runCatching {
            val restored = sessionStore.load()
            val activeClient = if (restored != null) {
                sdk.restoreSession(
                    clientId = restored.clientId,
                    token = restored.token,
                    name = restored.name,
                    phone = restored.phone,
                    transport = restored.transport
                )
                Log.d(LOG_TAG, "Session restored. clientId=${restored.clientId}")
                sdk.getCurrentClient() ?: error("Session restoration failed")
            } else {
                val registered = sdk.register("Android Test")
                sessionStore.save(
                    DemoSession(
                        clientId = registered.id,
                        token = registered.token,
                        name = registered.name,
                        phone = registered.phone,
                        transport = registered.transport
                    )
                )
                Log.d(LOG_TAG, "Registration success. clientId=${registered.id}")
                registered
            }

            _uiState.update { it.copy(currentClientId = activeClient.id) }

            val history = runCatching { sdk.loadHistoryPage(beforeCursor = null) }
                .onFailure { Log.e(LOG_TAG, "Initial history loading failed", it) }
                .getOrDefault(emptyList())

            val canPaginate = history.size >= sdk.historyPageSize && history.any { it.hasHistoryPaginationCursor() }
            _uiState.update {
                it.copy(historyHasMore = canPaginate)
            }

            logHistoryPageDiagnostics(
                phase = "bootstrap",
                historyCursor = null,
                batch = history,
                newInBatch = 0,
                uiMessageCountBefore = 0
            )

            notifyServerReadReceipts(history)
            mergeServerMessages(history, scrollToLatest = true)
            connectRealtime()
        }.onFailure { error ->
            Log.e(LOG_TAG, "Chat bootstrap failed", error)
            _uiState.update { it.copy(lastError = error.message ?: "Bootstrap failed") }
        }

        _uiState.update { it.copy(isLoading = false) }
    }

    private fun connectRealtime() {
        sdk.connectRealtime(
            onConnected = {
                Log.d(LOG_TAG, "SignalR connected")
                _uiState.update { it.copy(isRealtimeConnected = true) }
            },
            onSocketEvent = { event ->
                Log.d(LOG_TAG, "Socket event: $event")
                _uiState.update { state ->
                    state.copy(
                        lastSocketEvent = event,
                        socketEventCount = state.socketEventCount + 1
                    )
                }
            },
            onMessage = { incoming ->
                viewModelScope.launch {
                    notifyServerReadReceipts(listOf(incoming))
                    mergeServerMessages(listOf(incoming), scrollToLatest = true)
                }
            },
            onTyping = {
                typingResetJob?.cancel()
                _uiState.update { state -> state.copy(isOperatorTyping = true) }
                typingResetJob = viewModelScope.launch {
                    delay(6_000L)
                    _uiState.update { state -> state.copy(isOperatorTyping = false) }
                }
            },
            onError = { error ->
                Log.e(LOG_TAG, "SignalR error", error)
                _uiState.update {
                    it.copy(
                        isRealtimeConnected = false,
                        lastError = error.message ?: "SignalR connection error"
                    )
                }
            }
        )
    }

    /**
     * Сообщает бэкенду, что сообщения оператора показаны клиенту (POST /widget/read).
     */
    private suspend fun notifyServerReadReceipts(messages: List<ChatMessageDto>) {
        val ids = messages.mapNotNull { dto ->
            if (dto.direction != 2) return@mapNotNull null
            if (dto.isRead == true) return@mapNotNull null
            dto.id?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (ids.isEmpty()) return

        runCatching { sdk.markMessagesRead(ids) }
            .onFailure { Log.w(LOG_TAG, "markMessagesRead failed", it) }
    }

    private fun mergeServerMessages(
        serverMessages: List<ChatMessageDto>,
        scrollToLatest: Boolean = true
    ) {
        if (serverMessages.isEmpty()) return

        _uiState.update { state ->
            val merged = state.messages.toMutableList()

            serverMessages.map(::mapServerMessage).forEach { incoming ->
                val existingIndex = merged.indexOfFirst { current ->
                    (incoming.serverMessageId != null && current.serverMessageId == incoming.serverMessageId) ||
                        (incoming.serverId != null && current.serverId == incoming.serverId)
                }

                if (existingIndex >= 0) {
                    val existing = merged[existingIndex]
                    merged[existingIndex] = incoming.copy(
                        localId = existing.localId,
                        isReadOnServer = when {
                            incoming.isReadOnServer == true || existing.isReadOnServer == true -> true
                            incoming.isReadOnServer == false -> false
                            else -> existing.isReadOnServer
                        }
                    )
                } else {
                    merged.add(incoming)
                }
            }

            state.copy(
                messages = merged,
                scrollToLatestNonce = if (scrollToLatest) state.scrollToLatestNonce + 1 else state.scrollToLatestNonce
            )
        }
    }

    private fun mapServerMessage(message: ChatMessageDto): ChatUiMessage {
        val author = if (message.direction == 2) MessageAuthor.Operator else MessageAuthor.Client
        val rawText = message.text.orEmpty()
        val text = rawText.normalizeHtmlToDisplayText()

        if (rawText.isNotBlank() && rawText != text) {
            Log.d(
                LOG_TAG,
                "Incoming message normalized. id=${message.id}, direction=${message.direction}, " +
                    "raw=$rawText, normalized=$text"
            )
        } else if (rawText.isNotBlank()) {
            Log.d(
                LOG_TAG,
                "Incoming message. id=${message.id}, direction=${message.direction}, text=$rawText"
            )
        }

        val isOurMessage = author == MessageAuthor.Client
        return ChatUiMessage(
            serverId = message.id,
            serverMessageId = message.messageId,
            author = author,
            text = text,
            createdAt = message.created,
            isReadOnServer = if (isOurMessage) message.isRead else null,
            status = MessageStatus.Sent
        )
    }

    override fun onCleared() {
        typingResetJob?.cancel()
        sdk.disconnectRealtime()
        super.onCleared()
    }
}

class ChatViewModelFactory(
    private val sdk: VoxysChatSdk,
    private val sessionStore: DemoSessionStore
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ChatViewModel::class.java)) {
            return ChatViewModel(sdk, sessionStore) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}

private fun logHistoryPageDiagnostics(
    phase: String,
    historyCursor: String?,
    batch: List<ChatMessageDto>,
    newInBatch: Int,
    uiMessageCountBefore: Int
) {
    val newInfo = if (phase == "bootstrap") {
        "первая страница (все строки новые для пустого списка)"
    } else {
        "newInBatch=$newInBatch (0 = все id уже были в UI до запроса)"
    }
    val cursorPart = historyCursor?.let { "cursor=$it" } ?: "cursor=null"
    Log.d(
        LOG_TAG,
        "History[$phase] $cursorPart uiMsgsBefore=$uiMessageCountBefore " +
            "batchSize=${batch.size} $newInfo"
    )
    batch.forEachIndexed { idx, dto ->
        val raw = dto.text.orEmpty().replace("\n", " ").trim()
        val shortText = if (raw.length > 48) raw.take(48) + "…" else raw
        Log.d(
            LOG_TAG,
            "History[$phase]   [$idx] id=${dto.id} messageId=${dto.messageId} dir=${dto.direction} " +
                "created=${dto.created} text=$shortText"
        )
    }
}

/**
 * Курсор для GET history `id`: предпочтительно числовой [ChatUiMessage.serverMessageId], иначе UUID/строка [ChatUiMessage.serverId].
 */
private fun List<ChatUiMessage>.oldestHistoryCursor(): String? {
    if (isEmpty()) return null
    val withCursor = filter { it.serverMessageId != null || !it.serverId.isNullOrBlank() }
    if (withCursor.isEmpty()) return null
    val oldest = withCursor.minWithOrNull(
        compareBy<ChatUiMessage>(
            { it.createdAt ?: "9999-12-31T23:59:59.999Z" },
            { it.localId }
        )
    ) ?: return null
    return oldest.serverMessageId?.toString()
        ?: oldest.serverId?.trim()?.takeIf { it.isNotEmpty() }
}

private fun ChatMessageDto.hasHistoryPaginationCursor(): Boolean =
    messageId != null || !id.isNullOrBlank()

private fun List<ChatUiMessage>.alreadyHasServerMessage(dto: ChatMessageDto): Boolean =
    any { current ->
        (dto.messageId != null && current.serverMessageId == dto.messageId) ||
            (dto.id?.trim().orEmpty().isNotEmpty() && current.serverId == dto.id)
    }

private fun List<ChatUiMessage>.replaceByLocalId(localId: String, updated: ChatUiMessage): List<ChatUiMessage> {
    val mutable = toMutableList()
    val index = mutable.indexOfFirst { it.localId == localId }
    if (index >= 0) {
        mutable[index] = updated
    }
    return mutable
}

private fun List<ChatUiMessage>.markFailed(localId: String): List<ChatUiMessage> =
    map { message ->
        if (message.localId == localId) {
            message.copy(status = MessageStatus.Failed)
        } else {
            message
        }
    }

private fun String.normalizeHtmlToDisplayText(): String {
    if (isBlank()) return this
    val hasHtmlLikeContent = contains('<') && contains('>')
    if (!hasHtmlLikeContent) return trim()

    val normalizedHtml = this
        .replace("<br>", "<br/>", ignoreCase = true)
        .replace("<br />", "<br/>", ignoreCase = true)

    return HtmlCompat.fromHtml(normalizedHtml, HtmlCompat.FROM_HTML_MODE_LEGACY)
        .toString()
        .trim()
}
