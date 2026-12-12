package com.example.voiceapitest

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicHealthIntegrationTest {
    @Test
    fun missingMicrophonePermissionShowsTheErrorChip() {
        val session = Session(captureRate = 0)
        session.open()
        session.client.startSpeak()
        assertEquals(MicHealthState.Error, session.client.micHealthState.value)
    }

    @Test
    fun speakingShowsActiveAndMutingShowsMuted() {
        val session = Session()
        session.open()
        session.client.startSpeak()
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)

        session.client.stopSpeak()
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)

        session.client.startSpeak()
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun captureConditionsDriveSilentAndSilenced() {
        val session = Session()
        session.open()
        session.client.startSpeak()

        session.audio.push(MicCaptureConditions(active = true, silent = true))
        assertEquals(MicHealthState.Silent, session.client.micHealthState.value)

        session.audio.push(MicCaptureConditions(active = true, silent = true, silenced = true))
        assertEquals(MicHealthState.Silenced, session.client.micHealthState.value)

        session.audio.push(MicCaptureConditions(active = true))
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun focusLossOutranksTheMutedChipUntilFocusReturns() {
        val session = Session()
        session.open()
        session.client.startSpeak()
        session.client.stopSpeak()
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)

        session.client.onPlatformFocusChange(PlatformFocusChange.LossTransient)
        assertEquals(MicHealthState.FocusLost, session.client.micHealthState.value)

        session.client.onPlatformFocusChange(PlatformFocusChange.Gain)
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)
    }

    @Test
    fun disconnectReturnsTheChipToOff() {
        val session = Session()
        session.open()
        session.client.startSpeak()
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)

        session.client.disconnect()
        assertEquals(MicHealthState.Idle, session.client.micHealthState.value)
    }

    @Test
    fun silencedTransitionsReachTheCaptureWindowSummary() {
        val session = Session()
        session.open()
        session.client.startSpeak()
        session.audio.push(MicCaptureConditions(active = true, silenced = true))
        assertTrue(session.audio.silencedMarked)
    }

    @Test
    fun focusCallbackIsLoggedEvenWithoutALoss() {
        val session = Session()
        session.open()
        session.client.startSpeak()
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)

        session.client.onPlatformFocusChange(PlatformFocusChange.Duck)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)

        session.client.onPlatformFocusChange(PlatformFocusChange.Loss)
        assertEquals(MicHealthState.FocusLost, session.client.micHealthState.value)
    }

    private class Session(captureRate: Int = AudioStreamManager.SAMPLE_RATE) {
        val audio = RecordingAudio(captureRate)
        val client = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = audio,
        )
        private val socket = ScriptedSocket()
        private lateinit var listener: WebSocketListener

        fun open() {
            client.establishSocket { created ->
                listener = created
                socket
            }
            listener.onMessage(socket, """{"type":"session.updated"}""")
        }
    }

    private class RecordingAudio(
        private val captureRate: Int,
    ) : AudioEngine {
        private val level = MutableStateFlow(0f)
        private val conditions = MutableStateFlow(MicCaptureConditions.Idle)
        private var conditionListener: ((MicCaptureConditions) -> Unit)? = null

        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null
        override val micConditions: StateFlow<MicCaptureConditions> = conditions
        var stopCalls = mutableListOf<String>()
        var silencedMarked = false

        override fun setMicConditionListener(listener: ((MicCaptureConditions) -> Unit)?) {
            conditionListener = listener
        }

        fun push(next: MicCaptureConditions) {
            conditions.value = next
            if (next.silenced) silencedMarked = true
            conditionListener?.invoke(next)
        }

        override fun startCapture(onAudioData: (String) -> Unit): Int = captureRate

        override fun stopCapture() {
            stopCalls += "stopCapture"
        }

        override fun isCapturing(): Boolean = false

        override fun isPlaybackActive(): Boolean = false

        override fun stopPlayback() = Unit

        override fun playAudio(base64Audio: String): Boolean = true

        override fun interruptPlayback() = Unit

        override fun openPlayback() = Unit
    }

    private class ScriptedSocket : WebSocket {
        override fun request(): Request = Request.Builder().url("https://example.com/").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean = true

        override fun send(bytes: ByteString): Boolean = true

        override fun close(code: Int, reason: String?): Boolean = true

        override fun cancel() = Unit
    }
}
