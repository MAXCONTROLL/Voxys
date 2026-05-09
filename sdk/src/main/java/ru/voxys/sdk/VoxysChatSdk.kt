package ru.voxys.sdk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VoxysChatSdk(
    private val config: VoxysConfig = VoxysConfig()
) {

    /** Текущий размер страницы истории из [VoxysConfig.historyPageSize] (одна точка настройки). */
    val historyPageSize: Int get() = config.historyPageSize

    private val apiClient = VoxysApiClient(config)

    private var signalRClient: VoxysSignalRClient? = null
    private var currentClient: ClientDto? = null

    fun restoreSession(client: ClientDto) {
        currentClient = client
        apiClient.setSessionBearerToken(client.token ?: config.bearerToken)
    }

    fun restoreSession(
        clientId: Long,
        token: String?,
        name: String? = null,
        phone: String? = null,
        transport: String? = null
    ) {
        restoreSession(
            ClientDto(
                id = clientId,
                token = token,
                name = name,
                phone = phone,
                transport = transport
            )
        )
    }

    fun getCurrentClient(): ClientDto? = currentClient

    suspend fun register(name: String): ClientDto {
        return withContext(Dispatchers.IO) {
            apiClient.registerClient(name).also {
                currentClient = it
                apiClient.setSessionBearerToken(it.token ?: config.bearerToken)
            }
        }
    }

    suspend fun loadHistory(): List<ChatMessageDto> = loadHistoryPage(beforeCursor = null)

    /**
     * Страница истории: **GET** с query `projectName`, `count`, опционально `id` (курсор: числовой messageId или UUID `id` сообщения).
     * На `sdk.voxys.ru` метод истории не принимает POST (405).
     */
    suspend fun loadHistoryPage(beforeCursor: String? = null, pageSize: Int? = null): List<ChatMessageDto> {
        val client = requireNotNull(currentClient) {
            "Client is not registered. Call register() first."
        }

        return withContext(Dispatchers.IO) {
            apiClient.setSessionBearerToken(client.token ?: config.bearerToken)
            apiClient.getHistory(
                clientId = client.id,
                clientName = client.name,
                pageSize = pageSize,
                beforeCursor = beforeCursor
            )
        }
    }

    suspend fun sendMessage(text: String): ChatMessageDto {
        val client = requireNotNull(currentClient) {
            "Client is not registered. Call register() first."
        }

        return withContext(Dispatchers.IO) {
            apiClient.setSessionBearerToken(client.token ?: config.bearerToken)
            apiClient.sendTextMessage(client, text)
        }
    }

    suspend fun markMessagesRead(messageIds: List<String>) {
        val client = requireNotNull(currentClient) {
            "Client is not registered. Call register() first."
        }
        if (messageIds.isEmpty()) return

        withContext(Dispatchers.IO) {
            apiClient.setSessionBearerToken(client.token ?: config.bearerToken)
            apiClient.markMessagesRead(client.id, messageIds)
        }
    }

    fun connectRealtime(
        onMessage: (ChatMessageDto) -> Unit,
        onTyping: (ChatMessageDto) -> Unit = {},
        onSocketEvent: (String) -> Unit = {},
        onConnected: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        signalRClient?.stop()

        signalRClient = VoxysSignalRClient(
            config = config,
            accessTokenProvider = {
                currentClient?.token ?: config.bearerToken
            },
            onMessage = onMessage,
            onTyping = onTyping,
            onSocketEvent = onSocketEvent,
            onConnected = onConnected,
            onError = onError
        )

        signalRClient?.start()
    }

    fun disconnectRealtime() {
        signalRClient?.stop()
        signalRClient = null
    }
}