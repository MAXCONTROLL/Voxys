package ru.voxys.sdk

data class VoxysConfig(
    val baseUrl: String = "https://sdk.voxys.ru",
    val projectName: String = "SdkWidget",
    val transport: String = "mobApp"
)