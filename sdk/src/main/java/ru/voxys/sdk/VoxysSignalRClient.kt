package ru.voxys.sdk

import android.util.Log
import com.microsoft.signalr.HubConnection
import com.microsoft.signalr.HubConnectionBuilder
import io.reactivex.rxjava3.core.Single
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
            if (config.enableVerboseLogging) {
                Log.d("VoxysSignalR", "Connecting ${endpoint.tag}: ${endpoint.url}")
            }
            onSocketEvent("connecting ${endpoint.tag}")

            val connection = createHubConnection(endpoint.url, token)
            activeConnections += connection
            registerAllEvents(connection = connection, hubTag = endpoint.tag)

            connection.onClosed { error ->
                if (error != null) {
                    Log.w("VoxysSignalR", "${endpoint.tag} closed with error", error)
                    onSocketEvent("${endpoint.tag} closed with error")
                    if (endpoint.isPrimaryForMessages) {
                        onError(error)
                    }
                } else {
                    Log.d("VoxysSignalR", "${endpoint.tag} closed")
                    onSocketEvent("${endpoint.tag} closed")
                }
            }

            connection.start()
                .subscribe({
                    Log.d("VoxysSignalR", "${endpoint.tag} connected")
                    onSocketEvent("${endpoint.tag} connected")
                    if (didNotifyConnected.compareAndSet(false, true)) {
                        onConnected()
                    }
                }, { error ->
                    Log.w("VoxysSignalR", "${endpoint.tag} connection error", error)
                    onSocketEvent("${endpoint.tag} connection error")
                    if (endpoint.isPrimaryForMessages) {
                        onError(error)
                    }
                })
        }

        endpoints.firstOrNull { it.isPrimaryForMessages }?.let { primaryEndpoint ->
            startRawSniffer(primaryEndpoint.url, token)
        }
    }

    private fun createHubConnection(hubUrl: String, token: String?): HubConnection {
        val hubBuilder = HubConnectionBuilder.create(hubUrl)

        if (!token.isNullOrBlank()) {
            if (config.enableVerboseLogging) {
                Log.d("VoxysSignalR", "Using access token, length=${token.length}")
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
                if (config.enableVerboseLogging) {
                    Log.d("VoxysSignalR", "[$hubTag/$eventName] payload=$payload")
                }

                runCatching {
                    parseRealtimePayload(payload)
                }.onSuccess { dto ->
                    if (dto != null) {
                        if (config.enableVerboseLogging) {
                            Log.d(
                                "VoxysSignalR",
                                "[$hubTag/$eventName] parsed id=${dto.id}, direction=${dto.direction}, text=${dto.text}"
                            )
                        }
                        consumer(dto)
                    }
                }.onFailure { error ->
                    Log.e("VoxysSignalR", "[$hubTag/$eventName] parse error", error)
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

        if (root is kotlinx.serialization.json.JsonObject) {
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

    private fun startRawSniffer(primaryHubUrl: String, token: String?) {
        if (!config.enableVerboseLogging) return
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
                        Log.w("VoxysSignalRRaw", "Negotiate failed: ${response.code}, body=${body.take(400)}")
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
                        Log.w("VoxysSignalRRaw", "No connectionToken in negotiate: ${body.take(400)}")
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
                            Log.d("VoxysSignalRRaw", "Opened raw socket: $wsUrl")
                            // SignalR JSON protocol handshake.
                            webSocket.send("""{"protocol":"json","version":1}""")
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val chunks = text.split('\u001e').map { it.trim() }.filter { it.isNotEmpty() }
                            if (chunks.isEmpty()) return

                            chunks.forEach { chunk ->
                                Log.d("VoxysSignalRRaw", "IN: $chunk")
                                onSocketEvent("raw-frame")

                                runCatching {
                                    json.parseToJsonElement(chunk).jsonObject["target"]?.jsonPrimitive?.contentOrNull
                                }.getOrNull()?.let { target ->
                                    onSocketEvent("raw-target/$target")
                                }
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            Log.w("VoxysSignalRRaw", "Raw socket failure", t)
                            onSocketEvent("raw-socket-failure")
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            Log.d("VoxysSignalRRaw", "Raw socket closed: code=$code, reason=$reason")
                            onSocketEvent("raw-socket-closed")
                        }
                    })
                }
            } catch (t: Throwable) {
                Log.w("VoxysSignalRRaw", "Unable to start raw sniffer", t)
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
                .onFailure { Log.w("VoxysSignalR", "Stop connection error", it) }
        }
        activeConnections.clear()
        rawSnifferSocket?.close(1000, "stop")
        rawSnifferSocket = null
    }
}