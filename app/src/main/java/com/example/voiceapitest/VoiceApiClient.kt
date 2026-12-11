package com.example.voiceapitest

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.voiceapitest.AudioStreamManager.Companion.SAMPLE_RATE
import com.example.voiceapitest.protocol.ClientEvent
import com.example.voiceapitest.protocol.RealtimeProtocol
import com.example.voiceapitest.protocol.ServerEvent
import com.example.voiceapitest.protocol.ToolCallBatch
import com.example.voiceapitest.protocol.ToolResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class VoiceApiClient internal constructor(
    private val handleToolCall: (name: String, args: JSONObject, callId: String) -> Unit,
    audioFocusPlatform: AudioFocusPlatform = AudioFocusPlatform.Ignore,
    private val bearerTokenProvider: BearerTokenProvider? = null,
    private val debugApiKey: String = BuildConfig.XAI_API_KEY,
) {
    private val audioManager = AudioStreamManager()
    private val audioFocus = AudioFocusCoordinator(
        platform = audioFocusPlatform,
        microphoneActive = { audioManager.isCapturing() },
        playbackActive = { audioManager.isPlaybackActive() },
    )

    init {
        audioManager.onPlaybackIdle = { audioFocus.onSignal(AudioFocusSignal.PlaybackEnded) }
    }

    private var webSocket: WebSocket? = null

    private val fallbackHandler = Handler(Looper.getMainLooper())

    private val toolCallBatch = ToolCallBatch(
        schedule = { delayMs, action ->
            val runnable = Runnable(action)
            fallbackHandler.postDelayed(runnable, delayMs)
            val cancel: () -> Unit = { fallbackHandler.removeCallbacks(runnable) }
            cancel
        },
    ) { events ->
        webSocket?.apply {
            for (event in events) {
                if (event is ClientEvent.FunctionCallOutput) {
                    Log.i(LOG_TAG, "toolResult callId=${event.callId} chars=${event.output.length}")
                }
                send(RealtimeProtocol.encode(event))
            }
        }
    }

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    private val _isSpeakActive = MutableStateFlow(false)
    val isSpeakActive: StateFlow<Boolean> = _isSpeakActive

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    private val _lastTool = MutableStateFlow("")
    val lastTool: StateFlow<String> = _lastTool

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript

    val audioLevel = audioManager.audioLevel

    private val connectScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val credentialConnect = CredentialConnect(
        scope = connectScope,
        resolve = { resolveVoiceCredential(debugApiKey, bearerTokenProvider) },
        open = { authorizationHeader -> openSocket(authorizationHeader) },
        onBlocked = { status ->
            _isConnected.value = false
            _status.value = status
        },
    )

    fun connect() {
        Log.i(LOG_TAG, "connect")
        credentialConnect.connect()
    }

    private fun openSocket(authorizationHeader: String) {
        audioFocus.onSignal(AudioFocusSignal.SessionStarted)

        val client = OkHttpClient.Builder()
            .webSocketCloseTimeout(60, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url("wss://api.x.ai/v1/realtime?model=grok-voice-3.0")
            .addHeader("Authorization", authorizationHeader)
            .addHeader("OpenAI-Beta", "realtime=v1")
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(LOG_TAG, "onOpen code=${response.code}")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                when (val event = RealtimeProtocol.parse(text)) {
                    ServerEvent.ConversationCreated -> {
                        logEvent(event.type, text.length)
                        configureSession(webSocket)
                    }
                    ServerEvent.SessionUpdated -> {
                        logEvent(event.type, text.length)
                        _isConnected.value = true
                        _status.value = "Connected"
                    }
                    ServerEvent.SpeechStarted -> {
                        logEvent(event.type, text.length)
                        _status.value = "You are speaking"
                    }
                    ServerEvent.SpeechStopped -> {
                        logEvent(event.type, text.length)
                        _status.value = "You stopped speaking"
                    }
                    ServerEvent.InputAudioBufferCommitted -> {
                        logEvent(event.type, text.length)
                        stopSpeak()
                    }
                    ServerEvent.ConversationItemCreated -> {
                        logEvent(event.type, text.length)
                        _status.value = "Voice assistant is answering"
                    }
                    is ServerEvent.ResponseAudioDelta -> {
                        if (event.delta.isNotEmpty()) {
                            audioFocus.onSignal(AudioFocusSignal.PlaybackStarted)
                            audioManager.playAudio(event.delta)
                        }
                    }
                    is ServerEvent.ResponseAudioTranscriptDelta -> {
                        _transcript.value += event.delta
                    }
                    is ServerEvent.ResponseFunctionCallArgumentsDone -> {
                        Log.i(
                            LOG_TAG,
                            "event=${event.type} tool=${event.name} callId=${event.callId} argsChars=${event.argumentsJson.length}",
                        )
                        _lastTool.value = event.name
                        toolCallBatch.onFunctionCall(event.callId)
                        try {
                            handleToolCall(event.name, JSONObject(event.argumentsJson), event.callId)
                        } catch (error: Exception) {
                            Log.e(
                                LOG_TAG,
                                "tool call ${event.callId} failed type=${error.javaClass.simpleName} messageChars=${error.message?.length ?: 0}",
                            )
                            toolCallBatch.onOutput(event.callId, "tool failed: ${error.message}")
                        }
                    }
                    is ServerEvent.Error -> {
                        Log.e(
                            LOG_TAG,
                            "event=${event.type} errorType=${event.errorType} code=${event.code} messageChars=${event.message?.length ?: 0}",
                        )
                        event.message?.let { _status.value = it }
                    }
                    is ServerEvent.Unknown -> {
                        logEvent(event.type, text.length)
                        if (event.type == "response.done") {
                            toolCallBatch.onResponseDone()
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(LOG_TAG, "onFailure type=${t.javaClass.simpleName} messageChars=${t.message?.length ?: 0}")
                stopSpeak()
                disconnect()
            }
        })
    }

    internal fun onAudioFocusLost() {
        try {
            audioManager.stopCapture()
            audioManager.stopPlayback()
        } catch (error: RuntimeException) {
            Log.e(LOG_TAG, "audio focus loss stop failed type=${error.javaClass.simpleName}")
        }
        audioFocus.onSignal(AudioFocusSignal.FocusLost)
    }

    internal fun sendToolCallResponse(result: ToolResult) {
        toolCallBatch.onOutput(result.callId, result.output)
    }

    fun disconnect() {
        Log.i(LOG_TAG, "disconnect")
        credentialConnect.disconnect()
        toolCallBatch.reset()
        audioManager.stopCapture()
        audioManager.stopPlayback()
        audioFocus.onSignal(AudioFocusSignal.SessionEnded)
        webSocket?.close(1000, "Voice Agent deactivated")
        webSocket = null
        _isConnected.value = false
    }

    fun startSpeak() {
        val sampleRate = audioManager.startCapture { base64Audio ->
            webSocket?.send(
                RealtimeProtocol.encode(ClientEvent.InputAudioBufferAppend(base64Audio)),
            )
        }
        if (sampleRate == 0) {
            _status.value = "Microphone permission is missing"
            return
        }
        audioFocus.onSignal(AudioFocusSignal.CaptureStarted)
        _isSpeakActive.value = true
        _status.value = "Ready to speak"
        _lastTool.value = ""
        _transcript.value = ""
    }

    fun stopSpeak() {
        audioManager.stopCapture()
        _isSpeakActive.value = false
        _status.value = "Finished conversation"
        audioFocus.onSignal(AudioFocusSignal.CaptureEnded)
    }

    private fun configureSession(ws: WebSocket) {
        Log.i(LOG_TAG, "configure session")
        ws.send(RealtimeProtocol.encode(ClientEvent.SessionUpdate(SAMPLE_RATE)))
    }

    private fun logEvent(type: String, chars: Int) {
        Log.i(LOG_TAG, "event=$type chars=$chars")
    }

    companion object {
        private const val LOG_TAG = "VoiceApiClient"
    }
}
