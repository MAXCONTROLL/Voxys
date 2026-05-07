package ru.voxys.sdk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VoxysChatSdk(
    private val config: VoxysConfig = VoxysConfig()
) {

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

    suspend fun loadHistory(): List<ChatMessageDto> {
        val client = requireNotNull(currentClient) {
            "Client is not registered. Call register() first."
        }

        return withContext(Dispatchers.IO) {
            apiClient.setSessionBearerToken(client.token ?: config.bearerToken)
            apiClient.getHistory(
                clientId = client.id,
                clientName = client.name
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