package ru.voxys.sdk

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.DEFAULT
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class VoxysApiClient(
    private val config: VoxysConfig
) {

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
            trustAllCertificatesForDebugOnly()
        }

        install(ContentNegotiation) {
            json(
                Json {
                    ignoreUnknownKeys = true
                    explicitNulls = false
                    isLenient = true
                    coerceInputValues = true
                }
            )
        }

        install(Logging) {
            logger = Logger.DEFAULT
            level = LogLevel.ALL
        }
    }

    suspend fun registerClient(name: String): ClientDto {
        return httpClient.post("${config.baseUrl}/driver/api/widget/registration/${config.projectName}") {
            contentType(ContentType.Application.Json)
            setBody(
                RegisterClientRequest(
                    name = name,
                    transport = config.transport,
                    attributes = emptyMap()
                )
            )
        }.body()
    }

    suspend fun sendTextMessage(
        client: ClientDto,
        text: String
    ): ChatMessageDto {
        return httpClient.post("${config.baseUrl}/api/widget/send") {
            parameter("ProjectName", config.projectName)
            contentType(ContentType.Application.Json)
            setBody(
                SendMessageRequest(
                    clientId = client.id,
                    dialogId = client.id,
                    client = client.copy(
                        transport = client.transport ?: config.transport
                    ),
                    direction = 1,
                    transport = config.transport,
                    projectName = config.projectName,
                    text = text
                )
            )
        }.body()
    }

    suspend fun getHistory(
        clientId: Long,
        count: Int = 25
    ): List<ChatMessageDto> {
        return httpClient.get("${config.baseUrl}/api/widget/history") {
            parameter("projectName", config.projectName)
            parameter("userId", clientId)
            parameter("count", count)
        }.body()
    }
}