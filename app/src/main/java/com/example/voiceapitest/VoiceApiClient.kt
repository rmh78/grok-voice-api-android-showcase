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
    audio: AudioEngine = AudioStreamManager(),
) {
    private val audioManager = audio
    private val audioFocus = AudioFocusCoordinator(
        platform = audioFocusPlatform,
        microphoneActive = { audioManager.isCapturing() },
        playbackActive = { audioManager.isPlaybackActive() },
    )

    init {
        audioManager.onPlaybackIdle = { audioFocus.onSignal(AudioFocusSignal.PlaybackEnded) }
    }

    private val sessionLock = Any()

    @Volatile
    private var webSocket: WebSocket? = null

    private var acceptingSocket = false

    private var socketPublished = false

    private val fallbackHandler by lazy { Handler(Looper.getMainLooper()) }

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

    private val _userTranscript = MutableStateFlow("")
    val userTranscript: StateFlow<String> = _userTranscript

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
        val client = OkHttpClient.Builder()
            .webSocketCloseTimeout(60, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url("wss://api.x.ai/v1/realtime?model=grok-voice-3.0")
            .addHeader("Authorization", authorizationHeader)
            .addHeader("OpenAI-Beta", "realtime=v1")
            .build()

        establishSocket { listener -> client.newWebSocket(request, listener) }
    }

    internal fun establishSocket(open: (WebSocketListener) -> WebSocket) {
        audioFocus.onSignal(AudioFocusSignal.SessionStarted)
        synchronized(sessionLock) {
            acceptingSocket = true
            socketPublished = false
            try {
                val created = open(socketListener())
                if (!socketPublished) {
                    webSocket = created
                    socketPublished = true
                }
            } finally {
                acceptingSocket = false
            }
        }
    }

    internal fun bindSocket(socket: WebSocket) {
        adopt(socket)
    }

    internal fun socketListener(): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            publishOpening(webSocket)
            Log.i(LOG_TAG, "onOpen code=${response.code}")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            publishOpening(webSocket)
            if (!isCurrent(webSocket)) return
            onServerEvent(RealtimeProtocol.parse(text), text.length, webSocket)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            publishOpening(webSocket)
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            publishOpening(webSocket)
            onSocketClosed(webSocket, code, reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            publishOpening(webSocket)
            onSocketFailed(webSocket, t)
        }
    }

    internal fun onSocketClosed(socket: WebSocket, code: Int, reason: String) {
        if (!claim(socket)) return
        Log.i(LOG_TAG, "onClosed code=$code reasonChars=${reason.length}")
        releaseSession(close = null)
    }

    internal fun onSocketFailed(socket: WebSocket, error: Throwable) {
        if (!claim(socket)) return
        Log.e(
            LOG_TAG,
            "onFailure type=${error.javaClass.simpleName} messageChars=${error.message?.length ?: 0}",
        )
        releaseSession(close = socket)
    }

    internal fun onServerEvent(
        event: ServerEvent,
        messageChars: Int = 0,
        socket: WebSocket? = null,
    ) {
        if (socket != null && !isCurrent(socket)) return
        when (event) {
            ServerEvent.ConversationCreated -> {
                logEvent(event.type, messageChars)
                _userTranscript.value = ""
                (socket ?: webSocket)?.let { configureSession(it) }
            }
            ServerEvent.SessionUpdated -> {
                logEvent(event.type, messageChars)
                _isConnected.value = true
                _status.value = "Connected"
            }
            ServerEvent.SpeechStarted -> {
                logEvent(event.type, messageChars)
                _status.value = "You are speaking"
                _userTranscript.value = ""
                audioManager.interruptPlayback()
            }
            ServerEvent.SpeechStopped -> {
                logEvent(event.type, messageChars)
                _status.value = "You stopped speaking"
            }
            ServerEvent.InputAudioBufferCommitted -> {
                logEvent(event.type, messageChars)
            }
            ServerEvent.ConversationItemCreated -> {
                logEvent(event.type, messageChars)
                _status.value = "Voice assistant is answering"
            }
            ServerEvent.ResponseCreated -> {
                logEvent(event.type, messageChars)
                audioManager.openPlayback()
            }
            is ServerEvent.ResponseAudioDelta -> {
                if (event.delta.isNotEmpty() && audioManager.playAudio(event.delta)) {
                    audioFocus.onSignal(AudioFocusSignal.PlaybackStarted)
                }
            }
            is ServerEvent.ResponseAudioTranscriptDelta -> {
                _transcript.value += event.delta
            }
            is ServerEvent.InputAudioTranscriptionUpdated -> {
                _userTranscript.value = event.transcript
            }
            is ServerEvent.InputAudioTranscriptionCompleted -> {
                _userTranscript.value = event.transcript
            }
            is ServerEvent.InputAudioTranscriptionDelta -> {
                _userTranscript.value += event.delta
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
            is ServerEvent.Ping -> {
                logEvent(event.type, messageChars)
                val target = socket ?: webSocket
                if (target != null && isCurrent(target)) {
                    target.send(RealtimeProtocol.pong(event.timestamp))
                }
            }
            is ServerEvent.Unknown -> {
                logEvent(event.type, messageChars)
                if (event.type == "response.done") {
                    toolCallBatch.onResponseDone()
                }
            }
        }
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
        releaseSession(takeSocket())
    }

    private fun adopt(socket: WebSocket) {
        audioFocus.onSignal(AudioFocusSignal.SessionStarted)
        synchronized(sessionLock) { webSocket = socket }
    }

    private fun publishOpening(socket: WebSocket) {
        synchronized(sessionLock) {
            if (acceptingSocket && !socketPublished) {
                webSocket = socket
                socketPublished = true
            }
        }
    }

    private fun isCurrent(socket: WebSocket): Boolean = synchronized(sessionLock) {
        webSocket === socket
    }

    private fun claim(socket: WebSocket): Boolean = synchronized(sessionLock) {
        if (webSocket !== socket) {
            false
        } else {
            webSocket = null
            true
        }
    }

    private fun takeSocket(): WebSocket? = synchronized(sessionLock) {
        val current = webSocket
        webSocket = null
        current
    }

    private fun releaseSession(close: WebSocket?) {
        credentialConnect.disconnect()
        toolCallBatch.reset()
        audioManager.stopCapture()
        audioManager.stopPlayback()
        audioFocus.onSignal(AudioFocusSignal.SessionEnded)
        close?.close(1000, "Voice Agent deactivated")
        _isConnected.value = false
        _isSpeakActive.value = false
        _status.value = "Disconnected"
        _userTranscript.value = ""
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
        _userTranscript.value = ""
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
