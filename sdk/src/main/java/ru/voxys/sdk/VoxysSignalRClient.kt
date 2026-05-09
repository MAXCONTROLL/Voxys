package ru.voxys.sdk

import android.util.Log
import com.microsoft.signalr.HubConnection
import com.microsoft.signalr.HubConnectionBuilder
import io.reactivex.rxjava3.core.Single
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.logging.HttpLoggingInterceptor
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class VoxysSignalRClient(
    private val config: VoxysConfig,
    private val accessTokenProvider: () -> String?,
    private val onMessage: (ChatMessageDto) -> Unit,
    private val onTyping: (ChatMessageDto) -> Unit = {},
    private val onSocketEvent: (String) -> Unit = {},
    private val onConnected: () -> Unit = {},
    private val onError: (Throwable) -> Unit = {}
) {

    companion object {
        private const val LOG = "VoxysSignalR"
        private const val LOG_RAW = "VoxysSignalRRaw"
    }

    private data class HubEndpoint(
        val url: String,
        val tag: String,
        val isPrimaryForMessages: Boolean
    )

    private val messageEventNames = listOf(
        "SendMessage",
        "ReceiveMessage",
        "Message",
        "NewMessage",
        "OperatorMessage"
    )

    private val typingEventNames = listOf(
        "ClientTyping",
        "Typing",
        "OperatorTyping"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
        coerceInputValues = true
    }

    private val activeConnections = mutableListOf<HubConnection>()
    @Volatile
    private var rawSnifferSocket: WebSocket? = null

    private fun resolveHubUrl(pathSuffix: String): String {
        val base = config.baseUrl.trimEnd('/')
        return if (config.useDriverPrefix) {
            "$base/driver/$pathSuffix"
        } else {
            "$base/$pathSuffix"
        }
    }

    private fun trustAllCertificatesForDebugOnly(okHttpBuilder: OkHttpClient.Builder) {
        val trustAllCerts = arrayOf<X509TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        )

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, trustAllCerts, SecureRandom())

        okHttpBuilder.sslSocketFactory(sslContext.socketFactory, trustAllCerts[0])
        okHttpBuilder.hostnameVerifier { _, _ -> true }
    }

    fun start() {
        stop()

        val token = accessTokenProvider()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.removePrefix("Bearer")
            ?.trim()

        val endpoints = buildHubEndpoints()
        val didNotifyConnected = AtomicBoolean(false)

        endpoints.forEach { endpoint ->
            Log.i(LOG, "Подключение к SignalR: tag=${endpoint.tag} url=${endpoint.url}")
            if (config.enableVerboseLogging) {
                Log.d(LOG, "Connecting ${endpoint.tag}: ${endpoint.url}")
            }
            onSocketEvent("connecting ${endpoint.tag}")

            val connection = createHubConnection(endpoint.url, token)
            activeConnections += connection
            registerAllEvents(connection = connection, hubTag = endpoint.tag)
            Log.i(
                LOG,
                "Подписка на hub с сервера на клиент (имена должны совпасть с бэкендом): " +
                    "сообщения=${messageEventNames.joinToString()}, печать=${typingEventNames.joinToString()}. " +
                    "При реальном событии появится строка «Получен вызов с хаба на клиент». Если её нет при сообщении оператора — сервер не вызывает эти методы на этом соединении."
            )

            connection.onClosed { error ->
                if (error != null) {
                    Log.w(LOG, "${endpoint.tag} closed with error", error)
                    onSocketEvent("${endpoint.tag} closed with error")
                    if (endpoint.isPrimaryForMessages) {
                        onError(error)
                    }
                } else {
                    Log.d(LOG, "${endpoint.tag} closed")
                    onSocketEvent("${endpoint.tag} closed")
                }
            }

            connection.start()
                .subscribe({
                    Log.i(
                        LOG,
                        "SignalR: ${endpoint.tag} — основной transport поднят (connected). " +
                            "Проверка доставки чата: при отправке с операторской ищите в логcat «Получен вызов с хаба на клиент»."
                    )
                    Log.d(LOG, "${endpoint.tag} connected")
                    onSocketEvent("${endpoint.tag} connected")
                    if (didNotifyConnected.compareAndSet(false, true)) {
                        onConnected()
                    }
                }, { error ->
                    Log.w(LOG, "${endpoint.tag} connection error", error)
                    onSocketEvent("${endpoint.tag} connection error")
                    if (endpoint.isPrimaryForMessages) {
                        onError(error)
                    }
                })
        }

        if (config.enableVerboseLogging && config.enableParallelRawWebSocketSniffer) {
            endpoints.firstOrNull { it.isPrimaryForMessages }?.let { primaryEndpoint ->
                Log.w(
                    LOG,
                    "$LOG_RAW: включается второе WebSocket-соединение к хабу (другой connectionId). " +
                        "Только ping в этом логе не означает, что основной клиент не получает invocation — см. тег $LOG."
                )
                startRawSniffer(primaryEndpoint.url, token)
            }
        } else if (config.enableVerboseLogging) {
            Log.i(
                LOG,
                "Параллельный сырой WebSocket ($LOG_RAW) выключен (по умолчанию): это отдельное соединение и вводит в заблуждение. " +
                    "Для включения задайте VoxysConfig.enableParallelRawWebSocketSniffer=true."
            )
        }

        if (!config.enableVerboseLogging) {
            Log.i(
                LOG,
                "Подробные логи SignalR выключены: VoxysConfig.enableVerboseLogging=true (и при необходимости enableParallelRawWebSocketSniffer)."
            )
        }
    }

    private fun createHubConnection(hubUrl: String, token: String?): HubConnection {
        val hubBuilder = HubConnectionBuilder.create(hubUrl)

        if (!token.isNullOrBlank()) {
            if (config.enableVerboseLogging) {
                Log.d(LOG, "Using access token, length=${token.length}")
            }
            hubBuilder.withAccessTokenProvider(
                Single.defer { Single.just(token) }
            )
        }

        if (config.allowInsecureTlsForDebug || config.enableVerboseLogging) {
            hubBuilder.setHttpClientBuilderCallback { okHttpBuilder ->
                if (config.allowInsecureTlsForDebug) {
                    trustAllCertificatesForDebugOnly(okHttpBuilder)
                }

                if (config.enableVerboseLogging) {
                    val interceptor = HttpLoggingInterceptor { message ->
                        Log.d("VoxysSignalRHttp", message)
                    }.apply {
                        level = HttpLoggingInterceptor.Level.BODY
                    }
                    okHttpBuilder.addInterceptor(interceptor)
                }
            }
        }

        return hubBuilder.build()
    }

    private fun registerEvent(
        connection: HubConnection,
        eventName: String,
        hubTag: String,
        consumer: (ChatMessageDto) -> Unit
    ) {
        connection.on(
            eventName,
            { rawMessage ->
                val payload = rawMessage.toString()
                onSocketEvent("$hubTag/$eventName")
                Log.i(LOG, "Получен вызов с хаба на клиент: $hubTag::$eventName (длина payload=${payload.length})")
                if (config.enableVerboseLogging) {
                    Log.d(LOG, "[$hubTag/$eventName] payload=$payload")
                }

                runCatching {
                    parseRealtimePayload(payload)
                }.onSuccess { dto ->
                    if (dto != null) {
                        if (config.enableVerboseLogging) {
                            Log.d(
                                LOG,
                                "[$hubTag/$eventName] parsed id=${dto.id}, direction=${dto.direction}, text=${dto.text}"
                            )
                        }
                        consumer(dto)
                    } else {
                        Log.w(
                            LOG,
                            "[$hubTag/$eventName] событие пришло, но тело не распознано как ChatMessageDto " +
                                "(проверьте формат аргументов на бэке). payload: ${payload.take(400)}"
                        )
                    }
                }.onFailure { error ->
                    Log.e(LOG, "[$hubTag/$eventName] parse error", error)
                    onError(error)
                }
            },
            kotlinx.serialization.json.JsonElement::class.java
        )
    }

    private fun registerAllEvents(connection: HubConnection, hubTag: String) {
        messageEventNames.forEach { eventName ->
            registerEvent(
                connection = connection,
                eventName = eventName,
                hubTag = hubTag,
                consumer = onMessage
            )
        }

        typingEventNames.forEach { eventName ->
            registerEvent(
                connection = connection,
                eventName = eventName,
                hubTag = hubTag,
                consumer = onTyping
            )
        }
    }

    private fun buildHubEndpoints(): List<HubEndpoint> {
        val primary = if (config.useDriverPrefix) {
            mutableListOf(
                Triple("siteWidgetHub", "driver-siteWidgetHub", true)
            )
        } else {
            mutableListOf(
                Triple("siteWidgetHub1", "siteWidgetHub1", true)
            )
        }

        if (config.probeAllSignalRHubsForDebug) {
            if (config.useDriverPrefix) {
                primary += listOf(
                    Triple("siteWidgetHub1", "driver-siteWidgetHub1", false),
                    Triple("siteWidgetHub2", "driver-siteWidgetHub2", false),
                    Triple("siteWidgetHub3", "driver-siteWidgetHub3", false)
                )
            } else {
                primary += listOf(
                    Triple("siteWidgetHub", "siteWidgetHub", false),
                    Triple("siteWidgetHub2", "siteWidgetHub2", false),
                    Triple("siteWidgetHub3", "siteWidgetHub3", false)
                )
            }
        }

        return primary
            .map { (suffix, tag, isPrimaryForMessages) ->
                HubEndpoint(
                    url = resolveHubUrl(suffix),
                    tag = tag,
                    isPrimaryForMessages = isPrimaryForMessages
                )
            }
            .distinctBy { it.url }
    }

    private fun parseRealtimePayload(rawJson: String): ChatMessageDto? {
        // Main expected contract: payload itself is message object.
        runCatching { json.decodeFromString<ChatMessageDto>(rawJson) }
            .getOrNull()
            ?.let { return it }

        val root = json.parseToJsonElement(rawJson)

        if (root is JsonObject) {
            root["message"]?.let { messageElement ->
                return json.decodeFromString<ChatMessageDto>(messageElement.toString())
            }
        }

        if (root is JsonArray) {
            val first = root.firstOrNull() ?: return null
            return json.decodeFromString<ChatMessageDto>(first.toString())
        }

        return null
    }

    /**
     * Краткая расшифровка кадра JSON-протокола SignalR по полю [type]
     * (см. спецификацию Microsoft: 1 = invocation, 6 = ping и т.д.).
     */
    private fun describeSignalRJsonChunk(chunk: String): String {
        val trimmed = chunk.trim()
        if (trimmed == "{}" || trimmed.isEmpty()) return "пустой объект / handshake"
        return runCatching {
            val o = json.parseToJsonElement(trimmed) as? JsonObject
                ?: return@runCatching "не JSON-object"
            val type = o["type"]?.jsonPrimitive?.content?.toIntOrNull()
            val target = o["target"]?.jsonPrimitive?.contentOrNull
            when (type) {
                1 -> "type=1 INVOCATION (сервер вызывает метод на клиенте), target=$target"
                2 -> "type=2 STREAM_ITEM"
                3 -> "type=3 COMPLETION"
                4 -> "type=4 STREAM_INVOCATION"
                6 -> "type=6 PING (keep-alive, не сообщение чата и не typing)"
                7 -> "type=7 CLOSE"
                else -> "type=$type keys=${o.keys.joinToString()} target=$target"
            }
        }.getOrElse { ex -> "не разобрать как JSON: ${ex.message}; preview=${trimmed.take(120)}" }
    }

    private fun startRawSniffer(primaryHubUrl: String, token: String?) {
        if (!config.enableVerboseLogging || !config.enableParallelRawWebSocketSniffer) return
        if (rawSnifferSocket != null) return

        thread(start = true, name = "voxys-raw-signalr-sniffer") {
            try {
                val client = buildRawSnifferClient()
                val negotiateUrl = "$primaryHubUrl/negotiate?negotiateVersion=1"
                val negotiateRequest = Request.Builder()
                    .url(negotiateUrl)
                    .post(ByteArray(0).toRequestBody(null))
                    .apply {
                        if (!token.isNullOrBlank()) {
                            header("Authorization", "Bearer $token")
                        }
                    }
                    .build()

                client.newCall(negotiateRequest).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        Log.w(LOG_RAW, "Negotiate failed: ${response.code}, body=${body.take(400)}")
                        onSocketEvent("raw-negotiate-failed:${response.code}")
                        return@thread
                    }

                    val connectionToken = runCatching {
                        json.parseToJsonElement(body)
                            .jsonObject["connectionToken"]
                            ?.jsonPrimitive
                            ?.contentOrNull
                    }.getOrNull()

                    if (connectionToken.isNullOrBlank()) {
                        Log.w(LOG_RAW, "No connectionToken in negotiate: ${body.take(400)}")
                        onSocketEvent("raw-negotiate-no-token")
                        return@thread
                    }

                    val wsBaseUrl = primaryHubUrl
                        .replaceFirst("https://", "wss://")
                        .replaceFirst("http://", "ws://")
                    val wsUrl = "$wsBaseUrl?id=$connectionToken"

                    val wsRequest = Request.Builder()
                        .url(wsUrl)
                        .apply {
                            if (!token.isNullOrBlank()) {
                                header("Authorization", "Bearer $token")
                            }
                        }
                        .build()

                    rawSnifferSocket = client.newWebSocket(wsRequest, object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            onSocketEvent("raw-socket-open")
                            Log.i(LOG_RAW, "Сырой WebSocket открыт (дубль транспорта для логов). url=$wsUrl")
                            Log.d(LOG_RAW, "Opened raw socket: $wsUrl")
                            // SignalR JSON protocol handshake.
                            webSocket.send("""{"protocol":"json","version":1}""")
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val chunks = text.split('\u001e').map { it.trim() }.filter { it.isNotEmpty() }
                            if (chunks.isEmpty()) return

                            chunks.forEach { chunk ->
                                val summary = describeSignalRJsonChunk(chunk)
                                val type = runCatching {
                                    (json.parseToJsonElement(chunk.trim()) as? JsonObject)
                                        ?.get("type")
                                        ?.jsonPrimitive
                                        ?.content
                                        ?.toIntOrNull()
                                }.getOrNull()
                                when (type) {
                                    6 -> {
                                        Log.d(LOG_RAW, "WS IN: $summary | raw=$chunk")
                                        onSocketEvent("raw-frame-ping")
                                    }
                                    1 -> {
                                        Log.i(LOG_RAW, "WS IN: $summary | raw=${chunk.take(500)}")
                                        onSocketEvent("raw-invocation")
                                    }
                                    else -> {
                                        Log.i(LOG_RAW, "WS IN: $summary | raw=${chunk.take(400)}")
                                        onSocketEvent("raw-frame")
                                    }
                                }

                                runCatching {
                                    json.parseToJsonElement(chunk).jsonObject["target"]?.jsonPrimitive?.contentOrNull
                                }.getOrNull()?.let { target ->
                                    onSocketEvent("raw-target/$target")
                                }
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            Log.w(LOG_RAW, "Raw socket failure", t)
                            onSocketEvent("raw-socket-failure")
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            Log.d(LOG_RAW, "Raw socket closed: code=$code, reason=$reason")
                            onSocketEvent("raw-socket-closed")
                        }
                    })
                }
            } catch (t: Throwable) {
                Log.w(LOG_RAW, "Unable to start raw sniffer", t)
                onSocketEvent("raw-sniffer-error")
            }
        }
    }

    private fun buildRawSnifferClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
        if (config.allowInsecureTlsForDebug) {
            trustAllCertificatesForDebugOnly(builder)
        }
        return builder.build()
    }

    fun stop() {
        activeConnections.forEach { connection ->
            runCatching { connection.stop() }
                .onFailure { Log.w(LOG, "Stop connection error", it) }
        }
        activeConnections.clear()
        rawSnifferSocket?.close(1000, "stop")
        rawSnifferSocket = null
    }
}