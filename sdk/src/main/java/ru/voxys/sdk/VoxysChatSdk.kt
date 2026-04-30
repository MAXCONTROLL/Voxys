package ru.voxys.sdk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VoxysChatSdk(
    private val config: VoxysConfig = VoxysConfig()
) {

    private val apiClient = VoxysApiClient(config)

    private var signalRClient: VoxysSignalRClient? = null
    private var currentClient: ClientDto? = null

    suspend fun register(name: String): ClientDto {
        return withContext(Dispatchers.IO) {
            apiClient.registerClient(name).also {
                currentClient = it
            }
        }
    }

    suspend fun loadHistory(): List<ChatMessageDto> {
        val client = requireNotNull(currentClient) {
            "Client is not registered. Call register() first."
        }

        return withContext(Dispatchers.IO) {
            apiClient.getHistory(client.id)
        }
    }

    suspend fun sendMessage(text: String): ChatMessageDto {
        val client = requireNotNull(currentClient) {
            "Client is not registered. Call register() first."
        }

        return withContext(Dispatchers.IO) {
            apiClient.sendTextMessage(client, text)
        }
    }

    fun connectRealtime(
        onMessage: (ChatMessageDto) -> Unit,
        onConnected: () -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ) {
        signalRClient?.stop()

        signalRClient = VoxysSignalRClient(
            config = config,
            onMessage = onMessage,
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