package com.example.voiceapitest

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.voiceapitest.protocol.ToolResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

internal fun disconnectVoiceSessionOnStop(
    isChangingConfigurations: Boolean,
    disconnect: () -> Unit,
) {
    if (!isChangingConfigurations) {
        disconnect()
    }
}

internal data class UiToolCall(
    val name: String,
    val arguments: JSONObject,
    val callId: String,
)

class VoiceSessionViewModel @JvmOverloads constructor(
    application: Application,
    bearerTokenProvider: BearerTokenProvider? = null,
) : AndroidViewModel(application) {
    private val dumpParent = SupervisorJob()
    private val dumpScope = CoroutineScope(dumpParent + Dispatchers.Default)
    private val readers = CurrentReader()
    private var binding: UiBinding? = null
    private val session = VoiceSessionOwner<UiToolCall>(
        disconnect = { client.disconnect() },
        onUndelivered = { call ->
            client.sendToolCallResponse(ToolResult(call.callId, UiTreeDumpJob.UNAVAILABLE))
        },
    )
    private val voiceLog = voiceSessionLogger(application.filesDir, BuildConfig.DEBUG)
    private val client: VoiceApiClient
    private val dumps: UiTreeDumpJob

    init {
        val focus = AndroidAudioFocus(
            context = application,
            onLoss = { client.onAudioFocusLost() },
            onFocusChange = { change -> client.onPlatformFocusChange(change) },
        )
        client = VoiceApiClient(
            handleToolCall = { name, args, callId ->
                session.dispatch(UiToolCall(name, args, callId))
            },
            audioFocusPlatform = focus,
            bearerTokenProvider = bearerTokenProvider,
            voiceLog = voiceLog,
            silenceWatcher = { audioSessionId ->
                recordingSilenceWatcher(application, audioSessionId)
            },
        )
        dumps = UiTreeDumpJob(
            scope = dumpScope,
            awaitDump = { readers.read() },
            send = { client.sendToolCallResponse(it) },
        )
    }

    val audioLevel: StateFlow<Float>
        get() = client.audioLevel

    val isConnected: StateFlow<Boolean>
        get() = client.isConnected

    val isSpeakActive: StateFlow<Boolean>
        get() = client.isSpeakActive

    val micHealth: StateFlow<MicHealthState>
        get() = client.micHealthState

    val halfDuplex: StateFlow<Boolean>
        get() = client.halfDuplexMode

    val status: StateFlow<String>
        get() = client.status

    val lastTool: StateFlow<String>
        get() = client.lastTool

    val transcript: StateFlow<String>
        get() = client.transcript

    val userTranscript: StateFlow<String>
        get() = client.userTranscript

    fun connect() = client.connect()

    fun disconnect() = client.disconnect()

    fun startSpeak() = client.startSpeak()

    fun stopSpeak() = client.stopSpeak()

    fun setHalfDuplex(enabled: Boolean) = client.setHalfDuplexMode(enabled)

    internal fun sendToolCallResponse(result: ToolResult) = client.sendToolCallResponse(result)

    internal fun trackUiTree(callId: String) = dumps.start(callId)

    internal fun attachUi(handler: (UiToolCall) -> Unit, readTree: suspend () -> String?) {
        val wrapped: (UiToolCall) -> Unit = { call ->
            try {
                handler(call)
            } catch (error: Exception) {
                client.sendToolCallResponse(
                    ToolResult(call.callId, "tool failed: ${error.message}"),
                )
            }
        }
        binding = UiBinding(handler, wrapped)
        readers.attach(readTree)
        session.attach(wrapped)
    }

    internal fun detachUi(handler: (UiToolCall) -> Unit, readTree: suspend () -> String?) {
        readers.detach(readTree)
        val current = binding
        if (current != null && current.source === handler) {
            session.detach(current.wrapped)
            binding = null
        }
    }

    override fun onCleared() {
        dumps.abandon()
        dumpParent.cancel()
        session.onCleared()
        voiceLog.close()
    }

    private class UiBinding(
        val source: (UiToolCall) -> Unit,
        val wrapped: (UiToolCall) -> Unit,
    )
}
