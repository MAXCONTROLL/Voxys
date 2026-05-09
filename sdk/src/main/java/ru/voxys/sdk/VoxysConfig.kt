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
    val enableVerboseLogging: Boolean = false,
    /**
     * Второй параллельный WebSocket к тому же хабу (отдельный negotiate / connectionToken).
     * Не отражает кадры основного [HubConnection]: сервер шлёт сообщения на первое соединение —
     * в логах сниффера часто только `type:6` (ping). Включайте только для отладки протокола, не для проверки «приходит ли чат».
     */
    val enableParallelRawWebSocketSniffer: Boolean = false,
    /** Размер страницы истории (`count`). Курсор пагинации — query `id` (числовой messageId или UUID сообщения). */
    val historyPageSize: Int = 25
)