package ru.voxys.sdk

import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.delay
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class VoxysApiClient(
    private val config: VoxysConfig
) {
    private val historyTransientStatusCodes = setOf(502, 503, 504)
    private val historyRetryDelaysMs = longArrayOf(0L, 600L, 1_500L)

    @Volatile
    private var sessionBearerToken: String? = null

    private val apiBaseUrl: String = buildString {
        append(config.baseUrl.trimEnd('/'))
        if (config.useDriverPrefix) {
            append("/driver")
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
        coerceInputValues = true
    }

    private fun OkHttpConfig.trustAllCertificatesForDebugOnly() {
        config {
            val trustAllCerts = arrayOf<X509TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
            )

            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, trustAllCerts, SecureRandom())

            sslSocketFactory(sslContext.socketFactory, trustAllCerts[0])
            hostnameVerifier { _, _ -> true }
        }
    }

    private val httpClient = HttpClient(OkHttp) {
        engine {
            if (config.allowInsecureTlsForDebug) {
                trustAllCertificatesForDebugOnly()
            }
        }

        install(ContentNegotiation) {
            json(json)
        }

        install(HttpCookies)

        defaultRequest {
            header(HttpHeaders.Accept, ContentType.Application.Json)

            (sessionBearerToken ?: config.bearerToken)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { token ->
                    val authValue = if (token.startsWith("Bearer ", ignoreCase = true)) {
                        token
                    } else {
                        "Bearer $token"
                    }
                    header(HttpHeaders.Authorization, authValue)
                }

            config.clientNameHeader
                ?.takeIf { it.isNotBlank() }
                ?.let { clientName ->
                    header("Client-Name", clientName.trim())
                }
        }

        if (config.enableVerboseLogging) {
            install(Logging) {
                logger = object : Logger {
                    override fun log(message: String) {
                        Log.d("VoxysHttp", message)
                    }
                }
                level = LogLevel.ALL
            }
        }
    }

    fun setSessionBearerToken(token: String?) {
        sessionBearerToken = token
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    private suspend inline fun <reified T> HttpResponse.bodyOrExplainFailure(): T {
        val requestUrl = call.request.url

        if (!status.isSuccess()) {
            val bodyText = bodyAsText()
            val wwwAuthenticate = headers[HttpHeaders.WWWAuthenticate]
            val authHint = if (wwwAuthenticate.isNullOrBlank()) "" else " WWW-Authenticate: $wwwAuthenticate"
            error("HTTP ${status.value} from $requestUrl. Body: ${bodyText.take(400)}.$authHint")
        }

        if (contentType()?.match(ContentType.Text.Html) == true) {
            val bodyText = bodyAsText()
            error(
                "Server returned HTML instead of JSON from $requestUrl. " +
                    "Проверь baseUrl/useDriverPrefix и Authorization Bearer token. " +
                    "Body: ${bodyText.take(400)}"
            )
        }

        return body()
    }

    suspend fun registerClient(name: String): ClientDto {
        val response = httpClient.post("$apiBaseUrl/api/widget/registration/${config.projectName}") {
            contentType(ContentType.Application.Json)
            setBody(
                RegisterClientRequest(
                    name = name,
                    transport = config.transport,
                    attributes = emptyMap()
                )
            )
        }.bodyOrExplainFailure<ClientDto>()

        response.token
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { setSessionBearerToken(it) }

        return response
    }

    suspend fun sendTextMessage(
        client: ClientDto,
        text: String
    ): ChatMessageDto {
        val normalizedTransport = config.transport
            .trim()
            .takeIf { it.isNotBlank() }
            ?: client.transport
            ?: "voxysWidget"
        val sendClient = client.copy(
            transport = normalizedTransport,
            attributes = null
        )

        return httpClient.post("$apiBaseUrl/api/widget/send") {
            parameter("ProjectName", config.projectName)
            contentType(ContentType.Application.Json)
            setBody(
                SendMessageRequest(
                    clientId = client.id,
                    dialogId = client.id,
                    client = sendClient,
                    direction = 1,
                    transport = normalizedTransport,
                    projectName = config.projectName,
                    text = text
                )
            )
        }.bodyOrExplainFailure()
    }

    /**
     * Помечает сообщения прочитанными (раздел «Передача информации о прочтении» в спецификации SDK).
     * В PDF указан **GET** `/widget/read` с query и телом `{"messageIds":[...]}`; на `sdk.voxys.ru` рабочий контракт — **POST**,
     * query `ProjectName`, `clientId`, тело — **JSON-массив** UUID (см. правки бэка), не объект с полем `messageIds`.
     */
    suspend fun markMessagesRead(clientId: Long, messageIds: List<String>) {
        if (messageIds.isEmpty()) return

        val payload = json.encodeToString(ListSerializer(String.serializer()), messageIds)
        val response = httpClient.post("$apiBaseUrl/api/widget/read") {
            parameter("ProjectName", config.projectName)
            parameter("clientId", clientId.toString())
            contentType(ContentType.Application.Json)
            setBody(payload)
        }

        if (!response.status.isSuccess()) {
            val bodyText = response.bodyAsText()
            error(
                "HTTP ${response.status.value} from ${response.call.request.url}. " +
                    "Body: ${bodyText.take(400)}"
            )
        }
    }

    /**
     * История: **GET** `/api/widget/history`.
     * Query: `userId`, `projectName`, `count`, при догрузке — `id` (курсор: **messageId** числом или **UUID** сообщения, как в JSON-поле `id`).
     * На **sdk.voxys.ru** запрос только с `userId` даёт **500**; рабочий вариант — **`userId` + `name`**
     * (часто `name` совпадает с id клиента в строковом виде, либо отображаемое имя из сессии).
     */
    suspend fun getHistory(
        clientId: Long,
        clientName: String?,
        pageSize: Int? = null,
        beforeCursor: String? = null
    ): List<ChatMessageDto> {
        val count = pageSize ?: config.historyPageSize
        require(count > 0) { "history page size must be positive, got $count" }

        val clientIdString = clientId.toString()
        val normalizedClientName = clientName
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        val identityVariants = buildList {
            add(mapOf("userId" to clientIdString, "name" to clientIdString))
            if (normalizedClientName != null && normalizedClientName != clientIdString) {
                add(mapOf("userId" to clientIdString, "name" to normalizedClientName))
            }
            add(mapOf("userId" to clientIdString))
            add(mapOf("clientId" to clientIdString))
        }

        var lastNonBlankBody: String? = null
        var lastFailure: IllegalStateException? = null

        for ((index, identityParams) in identityVariants.withIndex()) {
            for ((retryIndex, retryDelayMs) in historyRetryDelaysMs.withIndex()) {
                if (retryDelayMs > 0L) {
                    delay(retryDelayMs)
                }

                val response = httpClient.get("$apiBaseUrl/api/widget/history") {
                    parameter("projectName", config.projectName)
                    parameter("count", count)
                    beforeCursor
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { parameter("id", it) }
                    identityParams.forEach { (key, value) ->
                        parameter(key, value)
                    }
                }

                val requestUrl = response.call.request.url
                if (!response.status.isSuccess()) {
                    val bodyText = response.bodyAsText()
                    val statusCode = response.status.value
                    val wwwAuthenticate = response.headers[HttpHeaders.WWWAuthenticate]
                    val authHint = if (wwwAuthenticate.isNullOrBlank()) "" else " WWW-Authenticate: $wwwAuthenticate"
                    val failure = IllegalStateException(
                        "HTTP $statusCode from $requestUrl. Body: ${bodyText.take(400)}.$authHint"
                    )

                    val canRetryTransient =
                        statusCode in historyTransientStatusCodes && retryIndex < historyRetryDelaysMs.lastIndex
                    if (canRetryTransient) {
                        Log.w(
                            "VoxysHttp",
                            "History transient HTTP $statusCode. Retry ${retryIndex + 1}/${historyRetryDelaysMs.size}."
                        )
                        lastFailure = failure
                        continue
                    }

                    lastFailure = failure
                    break
                }

                if (response.contentType()?.match(ContentType.Text.Html) == true) {
                    val bodyText = response.bodyAsText()
                    lastFailure = IllegalStateException(
                        "Server returned HTML instead of JSON from $requestUrl. " +
                            "Проверь baseUrl/useDriverPrefix и Authorization Bearer token. " +
                            "Body: ${bodyText.take(400)}"
                    )
                    break
                }

                val bodyText = response.bodyAsText()
                if (bodyText.isBlank()) {
                    Log.d(
                        "VoxysHttp",
                        "History variant ${index + 1}/${identityVariants.size} returned empty body. url=$requestUrl"
                    )
                    break
                }

                lastNonBlankBody = bodyText
                return parseHistory(bodyText, requestUrl.toString())
            }
        }

        if (lastNonBlankBody != null) {
            return parseHistory(lastNonBlankBody, "history")
        }

        if (lastFailure != null) {
            throw lastFailure
        }

        return emptyList()
    }

    private fun parseHistory(bodyText: String, requestUrl: String): List<ChatMessageDto> {
        val root = runCatching { json.parseToJsonElement(bodyText) }
            .getOrElse {
                error("History parse error from $requestUrl: ${it.message}. Body: ${bodyText.take(400)}")
            }

        return when (root) {
            is JsonArray -> json.decodeFromString<List<ChatMessageDto>>(root.toString())
            is JsonObject -> {
                val messagesElement = root["messages"]
                when (messagesElement) {
                    is JsonArray -> json.decodeFromString<List<ChatMessageDto>>(messagesElement.toString())
                    // Some environments may return the message directly as an object.
                    is JsonObject -> listOf(json.decodeFromString<ChatMessageDto>(messagesElement.toString()))
                    is JsonPrimitive -> emptyList()
                    null -> {
                        // If response itself looks like a single message object, parse it.
                        if (root.containsKey("id") || root.containsKey("messageId")) {
                            listOf(json.decodeFromString<ChatMessageDto>(root.toString()))
                        } else {
                            emptyList()
                        }
                    }
                    else -> emptyList()
                }
            }
            else -> emptyList()
        }
    }
}