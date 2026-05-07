package ru.voxys.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.voxys.sdk.VoxysChatSdk
import ru.voxys.sdk.VoxysConfig

class MainActivity : ComponentActivity() {

    private val sdk by lazy {
        VoxysChatSdk(
            config = VoxysConfig(
                baseUrl = "https://sdk.voxys.ru",
                projectName = "SdkWidget",
                transport = "voxysWidget",
                allowInsecureTlsForDebug = true,
                enableVerboseLogging = true
            )
        )
    }

    private val viewModel by viewModels<ChatViewModel> {
        ChatViewModelFactory(
            sdk = sdk,
            sessionStore = DemoSessionStore(this)
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.start()

        setContent {
            val state = viewModel.uiState.collectAsStateWithLifecycle().value

            MaterialTheme {
                Surface {
                    ChatScreen(
                        state = state,
                        onDraftChange = viewModel::onDraftChanged,
                        onSendClick = viewModel::sendDraft,
                        onToggleEmoji = viewModel::toggleEmojiPanel,
                        onEmojiClick = viewModel::appendEmoji,
                        onStartUploadDemo = viewModel::startUploadDemo
                    )
                }
            }
        }
    }
}