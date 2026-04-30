package ru.voxys.sdk

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class RegisterClientRequest(
    val name: String,
    val transport: String = "mobApp",
    val phone: String? = null,

    @SerialName("assigned_name")
    val assignedName: String? = null,

    @SerialName("external_id")
    val externalId: Long? = null,

    val avatarUrl: String? = null,
    val avatarPreviewUrl: String? = null,
    val integrationPhone: String? = null,
    val attributes: Map<String, String>? = emptyMap()
)

@Serializable
data class ClientDto(
    val id: Long,
    val transport: String? = null,
    val phone: String? = null,
    val name: String? = null,

    @SerialName("assigned_name")
    val assignedName: String? = null,

    @SerialName("external_id")
    val externalId: Long? = null,

    val avatarUrl: String? = null,
    val avatarPreviewUrl: String? = null,
    val integrationPhone: String? = null,

    // У них в ответе иногда приходит [] вместо {}, поэтому JsonElement безопаснее.
    val attributes: JsonElement? = null
)

@Serializable
data class SendMessageRequest(
    val audio: String = "",
    val video: String = "",
    val pdf: String = "",
    val photo: String = "",
    val clientId: Long,
    val dialogId: Long? = null,
    val client: ClientDto,
    val direction: Int = 1,
    val transport: String = "mobApp",
    val projectName: String,
    val text: String,
    val created: String? = null
)

@Serializable
data class ChatMessageDto(
    val operatorId: String? = null,
    val lastOperatorId: String? = null,
    val id: String? = null,
    val sessionId: String? = null,
    val messageId: Long? = null,
    val text: String? = null,
    val transport: String? = null,
    val clientId: Long? = null,
    val dialogId: Long? = null,
    val photo: String? = null,
    val coordinates: String? = null,
    val audio: String? = null,
    val pdf: String? = null,
    val video: String? = null,
    val client: ClientDto? = null,
    val projectName: String? = null,
    val direction: Int? = null,
    val created: String? = null,
    val isRead: Boolean? = null
)