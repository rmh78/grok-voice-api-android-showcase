package com.example.voiceapitest

import com.example.voiceapitest.protocol.ServerEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTurnTest {
    @Test
    fun sessionUpdatedStartsCaptureOnce() {
        val audio = FakeAudio()
        val client = client(audio)

        client.onServerEvent(ServerEvent.SessionUpdated)

        assertTrue(client.isConnected.value)
        assertTrue(client.isSpeakActive.value)
        assertTrue(audio.isCapturing())
        assertEquals(1, audio.startCaptureCount)
    }

    @Test
    fun muteHoldsUntilSpeak() {
        val audio = FakeAudio()
        val client = client(audio)
        client.onServerEvent(ServerEvent.SessionUpdated)

        client.stopSpeak()

        assertTrue(client.isConnected.value)
        assertFalse(client.isSpeakActive.value)
        assertFalse(audio.isCapturing())

        client.onServerEvent(ServerEvent.SessionUpdated)

        assertTrue(client.isConnected.value)
        assertFalse(client.isSpeakActive.value)
        assertFalse(audio.isCapturing())
        assertEquals(1, audio.startCaptureCount)

        client.startSpeak()

        assertTrue(client.isSpeakActive.value)
        assertTrue(audio.isCapturing())
        assertEquals(2, audio.startCaptureCount)
    }

    @Test
    fun missingPermissionKeepsTheConnection() {
        val audio = FakeAudio()
        audio.sampleRate = 0
        val client = client(audio)

        client.onServerEvent(ServerEvent.SessionUpdated)

        assertTrue(client.isConnected.value)
        assertFalse(client.isSpeakActive.value)
        assertEquals("Microphone permission is missing", client.status.value)

        audio.sampleRate = AudioStreamManager.SAMPLE_RATE
        client.startSpeak()

        assertTrue(client.isSpeakActive.value)
        assertTrue(client.isConnected.value)
    }

    @Test
    fun responseTurnAndSpeechStartedLeaveCaptureRunning() {
        val audio = FakeAudio()
        val client = client(audio)
        client.onServerEvent(ServerEvent.SessionUpdated)

        client.onServerEvent(ServerEvent.ResponseCreated)
        client.onServerEvent(ServerEvent.Unknown("response.done"))
        client.onServerEvent(ServerEvent.SpeechStarted)

        assertTrue(client.isSpeakActive.value)
        assertTrue(audio.isCapturing())
        assertEquals(1, audio.startCaptureCount)
    }

    private fun client(audio: AudioEngine): VoiceApiClient = VoiceApiClient(
        handleToolCall = { _, _, _ -> },
        debugApiKey = "",
        audio = audio,
    )

    private class FakeAudio : AudioEngine {
        var sampleRate = AudioStreamManager.SAMPLE_RATE
        var startCaptureCount = 0
        private var capturing = false
        private val level = MutableStateFlow(0f)

        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null

        override fun startCapture(onAudioData: (String) -> Unit): MicStartResult {
            startCaptureCount += 1
            if (sampleRate == 0) return MicStartResult.Failed(MicFailure.PermissionDenied)
            capturing = true
            return MicStartResult.Started(sampleRate)
        }

        override fun stopCapture() {
            capturing = false
        }

        override fun isCapturing(): Boolean = capturing

        override fun isPlaybackActive(): Boolean = false

        override fun stopPlayback() = Unit

        override fun playAudio(base64Audio: String): Boolean = false

        override fun interruptPlayback() = Unit

        override fun openPlayback() = Unit
    }
}
