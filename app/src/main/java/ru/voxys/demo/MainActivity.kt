package ru.voxys.demo

import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import ru.voxys.sdk.VoxysChatSdk
import ru.voxys.sdk.VoxysConfig

class MainActivity : AppCompatActivity() {

    private val sdk = VoxysChatSdk(
        config = VoxysConfig(
            baseUrl = "https://sdk.voxys.ru",
            projectName = "Test Name",
            transport = "mobApp"
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            runCatching {
                Log.d("VoxysDemo", "Start registration")

                val client = sdk.register(name = "Android Test")
                Log.d("VoxysDemo", "Registration success. clientId=${client.id}")

                val history = sdk.loadHistory()
                Log.d("VoxysDemo", "History loaded. size=${history.size}")
                history.forEach {
                    Log.d("VoxysDemo", "History message: ${it.text}")
                }

                val sentMessage = sdk.sendMessage("Тестовое сообщение из Android SDK")
                Log.d("VoxysDemo", "Message sent. id=${sentMessage.id}, messageId=${sentMessage.messageId}")

                sdk.connectRealtime(
                    onConnected = {
                        Log.d("VoxysDemo", "SignalR connected")
                    },
                    onMessage = { message ->
                        Log.d("VoxysDemo", "New realtime message: ${message.text}")
                    },
                    onError = { error ->
                        Log.e("VoxysDemo", "SignalR error", error)
                    }
                )

            }.onFailure { error ->
                Log.e("VoxysDemo", "Backend test failed", error)
            }
        }
    }

    override fun onDestroy() {
        sdk.disconnectRealtime()
        super.onDestroy()
    }
}