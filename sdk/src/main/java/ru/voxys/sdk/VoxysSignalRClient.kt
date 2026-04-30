package ru.voxys.sdk

import android.util.Log
import com.microsoft.signalr.HubConnection
import com.microsoft.signalr.HubConnectionBuilder
import kotlinx.serialization.json.Json

class VoxysSignalRClient(
    private val config: VoxysConfig,
    private val onMessage: (ChatMessageDto) -> Unit,
    private val onConnected: () -> Unit = {},
    private val onError: (Throwable) -> Unit = {}
) {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
        coerceInputValues = true
    }

    private var hubConnection: HubConnection? = null

    fun start() {
        val connection = HubConnectionBuilder
            .create("${config.baseUrl}/siteWidgetHub1")
            .build()

        hubConnection = connection

        connection.on(
            "SendMessage",
            { rawMessage ->
                try {
                    val rawJson = json.encodeToString(
                        kotlinx.serialization.json.JsonElement.serializer(),
                        rawMessage
                    )

                    Log.d("VoxysSignalR", "Raw message: $rawJson")

                    val message = json.decodeFromString<ChatMessageDto>(rawJson)
                    onMessage(message)
                } catch (error: Throwable) {
                    Log.e("VoxysSignalR", "Parse message error", error)
                    onError(error)
                }
            },
            kotlinx.serialization.json.JsonElement::class.java
        )

        connection.start()
            .doOnComplete {
                Log.d("VoxysSignalR", "Connected")
                onConnected()
            }
            .doOnError { error ->
                Log.e("VoxysSignalR", "Connection error", error)
                onError(error)
            }
            .subscribe()
    }

    fun stop() {
        hubConnection?.stop()
        hubConnection = null
    }
}