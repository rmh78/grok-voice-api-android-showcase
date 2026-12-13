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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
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
    audio: AudioEngine? = null,
    private val voiceLog: VoiceSessionLogger = NoOpVoiceSessionLogger,
    silenceWatcher: (Int) -> RecordingSilenceWatcher = { RecordingSilenceWatcher.None },
    connectDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val credentialDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val emulatorDetector: () -> Boolean = ::isAndroidEmulator,
) {
    private val audioManager = audio ?: AudioStreamManager(
        voiceLog = voiceLog,
        silenceWatcher = silenceWatcher,
    )
    private val micDiagnostics = MicDiagnostics(emit = voiceLog::log)
    private val focusDiagnostics = object : AudioFocusDiagnostics {
        override fun focusRequested(granted: Boolean) {
            micDiagnostics.focusRequested(granted)
            if (!granted) micHealth.setFocusLost(true)
        }

        override fun focusAbandoned() = micDiagnostics.focusAbandoned()
    }
    private val micHealth = MicHealthMonitor()
    private val audioFocus = AudioFocusCoordinator(
        platform = audioFocusPlatform,
        microphoneActive = { audioManager.isCapturing() },
        playbackActive = { audioManager.isPlaybackActive() },
        diagnostics = focusDiagnostics,
    )

    val micHealthState: StateFlow<MicHealthState> = micHealth.state

    private val mutableHalfDuplex = MutableStateFlow(emulatorDetector())

    /** Half duplex drops captured audio while a reply plays; full duplex sends it straight through. */
    val halfDuplexMode: StateFlow<Boolean> = mutableHalfDuplex

    init {
        audioManager.onPlaybackIdle = { audioFocus.onSignal(AudioFocusSignal.PlaybackEnded) }
        audioManager.onPlaybackReleased = { onPlaybackReleased() }
        audioManager.halfDuplex = mutableHalfDuplex.value
        micHealth.setConnected(false)
        audioManager.setMicConditionListener { conditions ->
            micHealth.setConditions(conditions)
            publishSilenced(conditions.silenced)
        }
        audioManager.onCaptureFailed = ::onCaptureFailed
    }

    private val sessionLock = Any()

    @Volatile
    private var webSocket: WebSocket? = null

    private var acceptingSocket = false

    private var socketPublished = false

    private var socketStartedAt = 0L

    private val fallbackHandler by lazy { Handler(Looper.getMainLooper()) }

    private val replies = ReplyTracker()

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
                if (event is ClientEvent.ResponseCreate) requestReply(DUPLEX_REASON_TOOL_FOLLOW_UP)
                sendClient(this, event)
            }
        }
    }

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    private val _isSpeakActive = MutableStateFlow(false)
    val isSpeakActive: StateFlow<Boolean> = _isSpeakActive

    private enum class MicIntent {
        Listen,
        Muted,
    }

    @Volatile
    private var micIntent = MicIntent.Listen

    @Volatile
    private var greetingSent = false

    @Volatile
    private var gateEngaged = false

    /**
     * Set when a transient focus loss paused a capture the user still wants. Cleared by an explicit
     * mute, by a disconnect and by the resume itself, so a later `AUDIOFOCUS_GAIN` can never switch a
     * microphone the user turned off back on.
     */
    @Volatile
    private var resumeAfterFocus = false

    /** Which focus event the session already handled, so the platform's two callbacks cannot repeat it. */
    private enum class FocusState {
        None,
        Suspended,
        Lost,
    }

    @Volatile
    private var focusState = FocusState.None

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    private val _lastTool = MutableStateFlow("")
    val lastTool: StateFlow<String> = _lastTool

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript

    private val _userTranscript = MutableStateFlow("")
    val userTranscript: StateFlow<String> = _userTranscript

    val audioLevel = audioManager.audioLevel

    private val connectScope = CoroutineScope(SupervisorJob() + connectDispatcher)

    private val credentialConnect = CredentialConnect(
        scope = connectScope,
        resolve = { resolveCredential() },
        open = { authorizationHeader -> openSocket(authorizationHeader) },
        onBlocked = { status ->
            _isConnected.value = false
            publishError(status)
        },
    )

    fun connect() {
        greetingSent = false
        micIntent = MicIntent.Listen
        resumeAfterFocus = false
        focusState = FocusState.None
        replies.reset()
        gateEngaged = false
        _lastTool.value = ""
        Log.i(LOG_TAG, "connect")
        micHealth.reset()
        voiceLog.start(SAMPLE_RATE)
        credentialConnect.connect()
    }

    /**
     * Switches between half and full duplex at runtime. Turning half duplex on while a reply plays
     * engages the gate at once, so no captured audio reaches the server for the rest of that reply;
     * turning it off releases the gate.
     */
    fun setHalfDuplexMode(enabled: Boolean) {
        if (mutableHalfDuplex.value == enabled) return
        mutableHalfDuplex.value = enabled
        audioManager.halfDuplex = enabled
        voiceLog.log(
            "duplex.change",
            mapOf("mode" to duplexModeName(enabled), "reply_busy" to replies.isBusy()),
        )
        Log.i(LOG_TAG, "duplex mode=${duplexModeName(enabled)}")
        if (!enabled) {
            liftDuplexGate(DUPLEX_REASON_MODE_DISABLED, needsHalfDuplex = false)
        } else if (audioManager.isPlaybackActive() || replies.isBusy()) {
            engageDuplexGate(DUPLEX_REASON_MODE_ENABLED)
        }
    }

    private fun duplexModeName(enabled: Boolean): String = if (enabled) "half" else "full"

    /**
     * Engages the gate for a reply. The record keeps running: closing and reopening it is a fresh
     * `pcm_prepare` on the emulator, which is where capture dies, so the audio is dropped in software.
     */
    private fun engageDuplexGate(reason: String) {
        if (!mutableHalfDuplex.value || gateEngaged) return
        gateEngaged = true
        applyInputGate()
        voiceLog.log(
            "duplex.pause",
            mapOf(
                "reason" to reason,
                "capture_open" to audioManager.isCapturing(),
                "intent" to micIntentName(micIntent),
            ),
        )
        _isSpeakActive.value = false
        publishStatus(HALF_DUPLEX_PAUSED_STATUS)
    }

    /**
     * Lifts the gate once the sink has drained, stopped and released, so the assistant's own voice is
     * never captured and sent back as barge-in. Everything that would make a lift wrong is re-checked
     * here: the user may have muted, disconnected or hit a focus loss while the reply played.
     */
    private fun liftDuplexGate(reason: String, needsHalfDuplex: Boolean = true) {
        if (!gateEngaged) return
        gateEngaged = false
        applyInputGate()
        val wanted = (!needsHalfDuplex || mutableHalfDuplex.value) &&
            micIntent == MicIntent.Listen &&
            isConnected.value &&
            focusState == FocusState.None
        voiceLog.log(
            "duplex.resume",
            mapOf(
                "reason" to reason,
                "wanted" to wanted,
                "capture_open" to audioManager.isCapturing(),
                "intent" to micIntentName(micIntent),
                "focus" to focusStateName(),
            ),
        )
        if (!wanted) return
        if (audioManager.isCapturing()) publishListening() else openMicrophone()
    }

    /**
     * The single place that decides whether captured audio may leave the app. Half duplex drops it while
     * a reply owns the sink and while the user is muted; full duplex never drops it, so barge-in and the
     * meter behave exactly as before.
     */
    private fun applyInputGate() {
        val gated = mutableHalfDuplex.value &&
            (gateEngaged || micIntent == MicIntent.Muted || focusState == FocusState.Suspended)
        audioManager.inputGated = gated
        micHealth.setPaused(gated)
    }

    private fun onPlaybackReleased() {
        // The release of a superseded reply must not reopen the record under its successor, so the
        // resume is decided by whether any reply is still live, not by which reply just ended.
        val stillBusy = replies.onSinkReleased()
        if (!mutableHalfDuplex.value) return
        if (stillBusy) {
            voiceLog.log("duplex.hold", mapOf("reason" to DUPLEX_REASON_SUPERSEDED_RELEASE))
            return
        }
        liftDuplexGate(DUPLEX_REASON_PLAYBACK_RELEASED)
    }

    /**
     * A `response.create` this client sends. The gate engages here rather than on the server's
     * `response.created`, because a superseded reply's release can land in between.
     */
    private fun requestReply(reason: String) {
        replies.onRequestSent()
        engageDuplexGate(reason)
    }

    private fun beginReply(reason: String) {
        replies.onResponseStarted()
        engageDuplexGate(reason)
    }

    /**
     * A reply reported `response.done`. A text-only reply ends here and has to lift the gate, or the
     * session keeps no microphone until the next mute. A reply whose audio still plays stays live until
     * its release, because capture may only resume once that audio has really been heard.
     */
    private fun finishReply() {
        replies.onResponseFinished()
        if (mutableHalfDuplex.value && !replies.isBusy()) {
            liftDuplexGate(DUPLEX_REASON_REPLY_FINISHED)
        }
    }

    private fun micIntentName(intent: MicIntent): String = when (intent) {
        MicIntent.Listen -> "listen"
        MicIntent.Muted -> "muted"
    }

    private fun focusStateName(): String = when (focusState) {
        FocusState.None -> "none"
        FocusState.Suspended -> "suspended"
        FocusState.Lost -> "lost"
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
        socketStartedAt = System.currentTimeMillis()
        voiceLog.log("ws.connecting")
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
            val openedAt = System.currentTimeMillis()
            voiceLog.log("ws.open", mapOf("ms" to (openedAt - socketStartedAt).coerceAtLeast(0)))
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
        releaseSession(
            close = null,
            by = "server",
            closeCode = code,
            closeReasonChars = reason.length,
        )
    }

    internal fun onSocketFailed(socket: WebSocket, error: Throwable) {
        if (!claim(socket)) return
        Log.e(
            LOG_TAG,
            "onFailure type=${error.javaClass.simpleName} messageChars=${error.message?.length ?: 0}",
        )
        voiceLog.log(
            "error",
            mapOf(
                "where" to "ws",
                "name" to error.javaClass.simpleName,
                "message" to error.message,
            ),
        )
        releaseSession(
            close = socket,
            by = "error",
            closeCode = 1000,
            closeReasonChars = CLOSE_REASON.length,
        )
    }

    internal fun onServerEvent(
        event: ServerEvent,
        messageChars: Int = 0,
        socket: WebSocket? = null,
    ) {
        if (socket != null && !isCurrent(socket)) return
        if (event !is ServerEvent.ResponseAudioDelta) {
            voiceLog.log("server", serverFields(event))
        }
        when (event) {
            ServerEvent.ConversationCreated -> {
                greetingSent = false
                logEvent(event.type, messageChars)
                _userTranscript.value = ""
                _lastTool.value = ""
                (socket ?: webSocket)?.let { configureSession(it) }
            }
            ServerEvent.SessionUpdated -> {
                logEvent(event.type, messageChars)
                _isConnected.value = true
                micHealth.setConnected(true)
                publishStatus("Connected")
                val target = socket ?: webSocket
                val greetingDue = !greetingSent && target != null && isCurrent(target)
                if (greetingDue) {
                    requestReply(DUPLEX_REASON_GREETING)
                }
                ensureListening()
                if (greetingDue) {
                    greetingSent = true
                    sendClient(
                        target,
                        ClientEvent.ResponseCreate(instructions = GREETING_INSTRUCTIONS),
                    )
                }
            }
            ServerEvent.SpeechStarted -> {
                logEvent(event.type, messageChars)
                voiceLog.finishOutput(audioManager.playbackUnderrunCount())
                voiceLog.log("play.stop", mapOf("reason" to "barge-in"))
                publishStatus("You are speaking")
                _userTranscript.value = ""
                audioManager.interruptPlayback()
            }
            ServerEvent.SpeechStopped -> {
                logEvent(event.type, messageChars)
                voiceLog.markSpeechStopped()
                publishStatus("You stopped speaking")
            }
            ServerEvent.InputAudioBufferCommitted -> {
                logEvent(event.type, messageChars)
            }
            ServerEvent.ConversationItemCreated -> {
                logEvent(event.type, messageChars)
                publishStatus("Voice assistant is answering")
            }
            ServerEvent.ResponseCreated -> {
                logEvent(event.type, messageChars)
                voiceLog.markResponseCreated(audioManager.playbackUnderrunCount())
                beginReply(DUPLEX_REASON_RESPONSE_CREATED)
                audioManager.openPlayback()
            }
            is ServerEvent.ResponseAudioDelta -> {
                if (event.delta.isNotEmpty()) {
                    voiceLog.recordOutputDelta(
                        decodedBase64Length(event.delta),
                        audioManager.playbackUnderrunCount(),
                    )
                    replies.onAudioWritten()
                    if (audioManager.playAudio(event.delta)) {
                        audioFocus.onSignal(AudioFocusSignal.PlaybackStarted)
                    }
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
                // A refused reply will never start, so its pending request must not hold the
                // microphone closed for the rest of the session.
                replies.onRequestFailed()
                if (mutableHalfDuplex.value && !replies.isBusy()) {
                    liftDuplexGate(DUPLEX_REASON_REQUEST_FAILED)
                }
                event.message?.let { publishError(it) }
            }
            is ServerEvent.Ping -> {
                logEvent(event.type, messageChars)
                val target = socket ?: webSocket
                if (target != null && isCurrent(target)) {
                    voiceLog.log("client", mapOf("type" to "pong"))
                    target.send(RealtimeProtocol.pong(event.timestamp))
                }
            }
            is ServerEvent.Unknown -> {
                logEvent(event.type, messageChars)
                if (event.type == "response.done") {
                    voiceLog.finishOutput(audioManager.playbackUnderrunCount())
                    toolCallBatch.onResponseDone()
                    audioManager.finishPlayback()
                    // Audio that is already playing reopens the microphone on its release instead, which
                    // is the only signal that its tail has really been heard. finishReply leaves such a
                    // reply live, so this reopens nothing while the sink still holds it.
                    finishReply()
                }
            }
        }
    }

    internal fun onAudioFocusLost() = handleFocusLoss()

    /**
     * Every `OnAudioFocusChangeListener` callback, logged before the loss handler runs. A transient
     * loss pauses capture and remembers that the user still wants to talk; a permanent loss stops the
     * session's audio for good; `AUDIOFOCUS_GAIN` is the only event that may reopen the microphone.
     */
    internal fun onPlatformFocusChange(change: PlatformFocusChange) {
        micDiagnostics.focusCallback(change)
        when (change) {
            PlatformFocusChange.Loss -> handleFocusLoss()
            PlatformFocusChange.LossTransient -> handleFocusSuspend()
            PlatformFocusChange.Gain -> handleFocusGain()
            PlatformFocusChange.Duck,
            PlatformFocusChange.Other,
            -> Unit
        }
    }

    /**
     * A notification, a call or another app took focus temporarily. Capture is stopped so the other
     * app owns the microphone, but the session, the socket and the user's intent to talk all survive:
     * [resumeAfterFocus] is what [handleFocusGain] uses to reopen capture by itself.
     */
    private fun handleFocusSuspend() {
        if (focusState == FocusState.Lost) return
        focusState = FocusState.Suspended
        // The user's intent decides whether this is a pause or a mute: only a session that is really
        // listening is suspended, and only that session resumes on gain. A half-duplex pause is the
        // app's own doing, so it never counts as a suspension the user has to see. The pause itself is
        // kept, because the reply that owns the sink has not released it yet.
        if (!mutableHalfDuplex.value) {
            gateEngaged = false
            micHealth.setPaused(false)
        }
        val wantsMicrophone = micIntent == MicIntent.Listen && isConnected.value &&
            (_isSpeakActive.value || replies.isBusy())
        resumeAfterFocus = wantsMicrophone
        micHealth.setSuspended(wantsMicrophone)
        // Half duplex keeps the record open through a transient loss and drops its audio instead, so the
        // session pays no `pcm_prepare` when focus comes back.
        applyInputGate()
        // Registered before the audio is interrupted: stopping playback makes the engine report
        // `PlaybackEnded`, which must be recognised as part of the suspension and not as the end of
        // the session's audio.
        audioFocus.onSignal(AudioFocusSignal.FocusSuspended)
        interruptAudioForFocus(keepCapture = mutableHalfDuplex.value)
        // The microphone comes back on its own, so the capture intent is deliberately not cleared.
        if (wantsMicrophone) publishStatus(FOCUS_SUSPENDED_STATUS)
    }

    /** Focus came back. Reopens a capture only when the suspension paused one the user still wants. */
    private fun handleFocusGain() {
        val suspended = focusState == FocusState.Suspended
        focusState = FocusState.None
        micHealth.setSuspended(false)
        micHealth.setFocusLost(false)
        val resume = suspended && resumeAfterFocus
        resumeAfterFocus = false
        if (!resume) return
        if (!isConnected.value || micIntent != MicIntent.Listen) return
        applyInputGate()
        if (audioManager.isCapturing()) return
        openMicrophone()
    }

    /**
     * A permanent loss: another app now owns the audio for good, so capture and playback stop, the
     * request is abandoned, and nothing may reopen the microphone except the user tapping Unmute.
     * The second callback the platform sends for the same loss is a no-op.
     */
    private fun handleFocusLoss() {
        if (focusState == FocusState.Lost) return
        focusState = FocusState.Lost
        resumeAfterFocus = false
        micHealth.setSuspended(false)
        micHealth.setPaused(false)
        gateEngaged = false
        replies.reset()
        micHealth.setFocusLost(true)
        val underruns = interruptAudioForFocus()
        micIntent = MicIntent.Muted
        _isSpeakActive.value = false
        voiceLog.markSilenced(false)
        audioFocus.onSignal(AudioFocusSignal.FocusLost)
        publishStatus(FOCUS_LOST_STATUS)
        applyInputGate()
        Log.i(LOG_TAG, "audio focus lost for good underruns=$underruns")
    }

    /**
     * Stops capture and playback for a focus change, and closes the reply that was cut short. Half duplex
     * keeps the record open through a transient loss, because closing it would make the HAL re-prepare
     * the capture stream when focus returns.
     */
    private fun interruptAudioForFocus(keepCapture: Boolean = false): Int {
        val underruns = audioManager.playbackUnderrunCount()
        try {
            if (!keepCapture) audioManager.stopCapture()
            audioManager.stopPlayback()
        } catch (error: RuntimeException) {
            Log.e(LOG_TAG, "audio focus loss stop failed type=${error.javaClass.simpleName}")
        }
        voiceLog.finishOutput(underruns)
        return underruns
    }

    internal fun sendToolCallResponse(result: ToolResult) {
        toolCallBatch.onOutput(result.callId, result.output)
    }

    fun disconnect() {
        Log.i(LOG_TAG, "disconnect")
        val socket = takeSocket()
        releaseSession(
            close = socket,
            by = "client",
            closeCode = if (socket != null) 1000 else null,
            closeReasonChars = if (socket != null) CLOSE_REASON.length else 0,
        )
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

    private fun releaseSession(
        close: WebSocket?,
        by: String,
        closeCode: Int?,
        closeReasonChars: Int,
    ) {
        credentialConnect.disconnect()
        toolCallBatch.reset()
        resumeAfterFocus = false
        focusState = FocusState.None
        replies.reset()
        gateEngaged = false
        micHealth.setPaused(false)
        // The record is closed for good here, so the gate is released too rather than left latched.
        audioManager.inputGated = false
        audioManager.stopCapture()
        val underruns = audioManager.playbackUnderrunCount()
        audioManager.stopPlayback()
        audioFocus.onSignal(AudioFocusSignal.SessionEnded)
        if (closeCode != null) {
            voiceLog.log(
                "ws.close",
                mapOf(
                    "code" to closeCode,
                    "reason_chars" to closeReasonChars,
                    "by" to by,
                ),
            )
        }
        voiceLog.stop(by, underruns)
        close?.close(1000, CLOSE_REASON)
        greetingSent = false
        _isConnected.value = false
        _isSpeakActive.value = false
        micHealth.reset()
        publishSilenced(false)
        publishStatus("Disconnected")
        _userTranscript.value = ""
        _lastTool.value = ""
    }

    fun startSpeak() {
        micIntent = MicIntent.Listen
        focusState = FocusState.None
        // The user just asked for the microphone, so any pending focus resume is superseded by this
        // explicit start; a later AUDIOFOCUS_GAIN must not open a second capture.
        resumeAfterFocus = false
        micHealth.setSuspended(false)
        micHealth.setMuted(false)
        if (mutableHalfDuplex.value) {
            // Half duplex keeps the record open for the session, so an unmute only lifts the gate. A
            // reply that still owns the sink keeps it engaged until its audio has been heard.
            applyInputGate()
            if (audioManager.isCapturing()) {
                publishListening()
            } else {
                openMicrophone()
            }
            return
        }
        // `isSpeakActive` alone is not enough: a focus suspension leaves it true while capture is
        // stopped, so returning here would strand the session and lose the auto-resume.
        if (_isSpeakActive.value && audioManager.isCapturing()) return
        openMicrophone()
    }

    fun stopSpeak() {
        micIntent = MicIntent.Muted
        // An explicit mute is a user decision, so neither a pending focus resume nor a latched capture
        // error may outlive it: the chip follows the mute switch and a later AUDIOFOCUS_GAIN stays quiet.
        resumeAfterFocus = false
        micHealth.setSuspended(false)
        micHealth.setMuted(true)
        micHealth.clearError()
        if (mutableHalfDuplex.value) {
            // Muting drops the audio in software and leaves the record open, so unmuting costs no
            // `pcm_prepare` on the emulator.
            applyInputGate()
            voiceLog.log("duplex.mute", mapOf("capture_open" to audioManager.isCapturing()))
            _isSpeakActive.value = false
            publishStatus("Finished conversation")
            return
        }
        audioManager.stopCapture()
        _isSpeakActive.value = false
        publishStatus("Finished conversation")
        audioFocus.onSignal(AudioFocusSignal.CaptureEnded)
    }

    /**
     * The capture path exhausted its restart budget, so there is no live `AudioRecord` behind
     * [_isSpeakActive] any more. Flipping the flag is what stops the UI from pretending the
     * microphone still streams; the chip keeps showing [MicHealthState.Error] via the latched
     * capture conditions until the next [startSpeak].
     */
    private fun onCaptureFailed() {
        Log.w(LOG_TAG, "Audio capture gave up on the microphone")
        micIntent = MicIntent.Muted
        resumeAfterFocus = false
        micHealth.setSuspended(false)
        micHealth.markError()
        _isSpeakActive.value = false
        publishError(MIC_FAILED_STATUS)
        audioFocus.onSignal(AudioFocusSignal.CaptureStopped)
    }

    private fun ensureListening() {
        if (micIntent != MicIntent.Listen || _isSpeakActive.value) return
        // A session update that lands during a focus suspension must not take the microphone back from
        // the app that currently owns the audio; AUDIOFOCUS_GAIN resumes capture instead.
        if (focusState == FocusState.Suspended) return
        // Half duplex keeps the record open for the whole session, so a reply only gates its audio.
        if (audioManager.isCapturing()) return
        openMicrophone()
    }

    /**
     * Opens the record. Half duplex calls this once per session, not once per reply: every close and
     * reopen makes the emulator's HAL re-prepare the capture stream, and that is the call that fails.
     */
    private fun openMicrophone() {
        val result = audioManager.startCapture { base64Audio ->
            webSocket?.let { socket ->
                sendClient(socket, ClientEvent.InputAudioBufferAppend(base64Audio))
            }
        }
        if (micIntent != MicIntent.Listen) {
            audioManager.stopCapture()
            _isSpeakActive.value = false
            return
        }
        if (result is MicStartResult.Failed) {
            publishError(micFailureMessage(result.reason))
            micHealth.markError()
            _isSpeakActive.value = false
            return
        }
        applyInputGate()
        publishListening()
    }

    /** Marks the session as listening, keeping any condition the engine already reported. */
    private fun publishListening() {
        micHealth.setMuted(false)
        micHealth.setFocusLost(false)
        // Keep whatever the engine already reported during startCapture (early silenced/silent/error)
        // instead of overwriting it with a blank active condition.
        micHealth.setConditions(audioManager.micConditions.value.copy(active = true))
        audioFocus.onSignal(AudioFocusSignal.CaptureStarted)
        _isSpeakActive.value = true
        publishStatus("Ready to speak")
        _transcript.value = ""
        _userTranscript.value = ""
    }

    private fun publishSilenced(silenced: Boolean) {
        voiceLog.markSilenced(silenced)
    }

    private fun configureSession(ws: WebSocket) {
        Log.i(LOG_TAG, "configure session")
        sendClient(ws, ClientEvent.SessionUpdate(SAMPLE_RATE))
    }

    private suspend fun resolveCredential(): RealtimeCredentials.Resolution {
        val started = System.currentTimeMillis()
        try {
            val resolution = resolveVoiceCredential(debugApiKey, bearerTokenProvider, credentialDispatcher)
            logCredential(resolution, System.currentTimeMillis() - started)
            return resolution
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            voiceLog.log(
                "error",
                mapOf(
                    "where" to "token",
                    "name" to error.javaClass.simpleName,
                    "message" to error.message,
                    "ms" to (System.currentTimeMillis() - started),
                ),
            )
            throw error
        }
    }

    private fun logCredential(resolution: RealtimeCredentials.Resolution, ms: Long) {
        when (resolution) {
            is RealtimeCredentials.Resolution.Ready -> voiceLog.log("token.ok", mapOf("ms" to ms))
            is RealtimeCredentials.Resolution.Missing -> voiceLog.log(
                "error",
                mapOf(
                    "where" to "token",
                    "name" to "MissingCredential",
                    "message" to resolution.status,
                    "ms" to ms,
                ),
            )
        }
    }

    private fun sendClient(socket: WebSocket, event: ClientEvent) {
        if (event !is ClientEvent.InputAudioBufferAppend) {
            voiceLog.log("client", clientFields(event))
        }
        socket.send(RealtimeProtocol.encode(event))
    }

    private fun publishStatus(text: String) {
        _status.value = voiceStatus(text, voiceLog.sessionId)
    }

    private fun publishError(text: String) {
        _status.value = voiceError(text, voiceLog.sessionId)
    }

    private fun logEvent(type: String, chars: Int) {
        Log.i(LOG_TAG, "event=$type chars=$chars")
    }

    companion object {
        private const val LOG_TAG = "VoiceApiClient"
        private const val CLOSE_REASON = "Voice Agent deactivated"
        private const val MIC_FAILED_STATUS = "Microphone stopped"
        private const val FOCUS_SUSPENDED_STATUS = "Mic paused by another app"
        private const val FOCUS_LOST_STATUS = "Audio focus taken"
        internal const val HALF_DUPLEX_PAUSED_STATUS = "Mic paused - Grok is speaking"
        internal const val DUPLEX_REASON_GREETING = "greeting"
        internal const val DUPLEX_REASON_RESPONSE_CREATED = "response_created"
        internal const val DUPLEX_REASON_PLAYBACK_RELEASED = "half_duplex_playback"
        internal const val DUPLEX_REASON_REPLY_FINISHED = "reply_finished"
        internal const val DUPLEX_REASON_MODE_ENABLED = "mode_enabled"
        internal const val DUPLEX_REASON_MODE_DISABLED = "mode_disabled"
        internal const val DUPLEX_REASON_UNMUTE_DURING_REPLY = "unmute_during_reply"
        internal const val DUPLEX_REASON_TOOL_FOLLOW_UP = "tool_follow_up"
        internal const val DUPLEX_REASON_SUPERSEDED_RELEASE = "superseded_release"
        internal const val DUPLEX_REASON_REQUEST_FAILED = "request_failed"
        private const val GREETING_INSTRUCTIONS =
            "Begrüße den Nutzer einmal in einem kurzen, natürlichen deutschen Satz als Sprachassistent im Auto. " +
                "Erwähne kurz, dass du Bildschirme wechseln oder den aktuellen Bildschirm analysieren kannst. " +
                "Stelle keine Rückfragen."
    }
}

private fun clientFields(event: ClientEvent): Map<String, Any?> = when (event) {
    is ClientEvent.SessionUpdate -> mapOf(
        "type" to "session.update",
        "target_rate" to event.sampleRate,
    )
    is ClientEvent.InputAudioBufferAppend -> emptyMap()
    is ClientEvent.FunctionCallOutput -> mapOf(
        "type" to "conversation.item.create",
        "call_id" to event.callId,
        "output_chars" to event.output.length,
    )
    is ClientEvent.ResponseCreate -> {
        val instructions = event.instructions
        if (instructions == null) {
            mapOf("type" to "response.create")
        } else {
            mapOf(
                "type" to "response.create",
                "instructions_chars" to instructions.length,
            )
        }
    }
}

private fun serverFields(event: ServerEvent): Map<String, Any?> {
    val fields = linkedMapOf<String, Any?>("type" to event.type)
    when (event) {
        is ServerEvent.ResponseAudioTranscriptDelta -> fields["delta"] = event.delta
        is ServerEvent.InputAudioTranscriptionUpdated -> {
            fields["transcript"] = event.transcript
            event.itemId?.let { fields["item_id"] = it }
        }
        is ServerEvent.InputAudioTranscriptionCompleted -> {
            fields["transcript"] = event.transcript
            event.itemId?.let { fields["item_id"] = it }
        }
        is ServerEvent.InputAudioTranscriptionDelta -> {
            fields["delta"] = event.delta
            event.itemId?.let { fields["item_id"] = it }
        }
        is ServerEvent.Error -> {
            event.errorType?.let { fields["name"] = it }
            event.code?.let { fields["code"] = it }
            event.message?.let { fields["message"] = it }
        }
        is ServerEvent.ResponseFunctionCallArgumentsDone -> {
            fields["name"] = event.name
            fields["call_id"] = event.callId
            fields["arguments_chars"] = event.argumentsJson.length
        }
        is ServerEvent.Ping -> event.timestamp?.let { fields["timestamp"] = it }
        else -> Unit
    }
    return fields
}
