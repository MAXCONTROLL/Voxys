package ru.voxys.sdk

data class VoxysConfig(
    val baseUrl: String = "https://sdk.voxys.ru",
    val projectName: String = "SdkWidget",
    val transport: String = "mobApp",
    val useDriverPrefix: Boolean = true,
    val probeAllSignalRHubsForDebug: Boolean = false,
    val bearerToken: String? = null,
    val clientNameHeader: String? = null,
    val allowInsecureTlsForDebug: Boolean = false,
    val enableVerboseLogging: Boolean = false
)