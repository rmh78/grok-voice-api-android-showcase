package com.example.voiceapitest

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.voiceapitest.protocol.ToolResult
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

internal data class UiToolCall(
    val name: String,
    val arguments: JSONObject,
    val callId: String,
)

class VoiceSessionViewModel(application: Application) : AndroidViewModel(application) {
    private val session = VoiceSessionOwner<UiToolCall>(disconnect = { client.disconnect() })
    private val client: VoiceApiClient

    init {
        val platform = AndroidAudioFocus(application) { client.onAudioFocusLost() }
        client = VoiceApiClient(
            handleToolCall = { name, args, callId ->
                val delivered = session.dispatch(UiToolCall(name, args, callId))
                if (!delivered) {
                    client.sendToolCallResponse(
                        ToolResult(callId = callId, output = "ui unavailable"),
                    )
                }
            },
            audioFocusPlatform = platform,
        )
    }

    val audioLevel: StateFlow<Float>
        get() = client.audioLevel

    val isConnected: StateFlow<Boolean>
        get() = client.isConnected

    val isSpeakActive: StateFlow<Boolean>
        get() = client.isSpeakActive

    val status: StateFlow<String>
        get() = client.status

    val lastTool: StateFlow<String>
        get() = client.lastTool

    val transcript: StateFlow<String>
        get() = client.transcript

    fun connect() = client.connect()

    fun disconnect() = client.disconnect()

    fun startSpeak() = client.startSpeak()

    fun stopSpeak() = client.stopSpeak()

    internal fun sendToolCallResponse(result: ToolResult) = client.sendToolCallResponse(result)

    internal fun attachUi(handler: (UiToolCall) -> Unit) = session.attach(handler)

    internal fun detachUi(handler: (UiToolCall) -> Unit) = session.detach(handler)

    override fun onCleared() {
        session.onCleared()
    }
}
