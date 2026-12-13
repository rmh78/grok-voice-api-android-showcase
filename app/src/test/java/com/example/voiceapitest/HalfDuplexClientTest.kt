package com.example.voiceapitest

import com.example.voiceapitest.protocol.ServerEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Half duplex on the emulator: capture is closed for the length of a reply and reopens only once the
 * sink is gone. The fake engine reports playback and release the way [AudioStreamManager] does.
 */
class HalfDuplexTest {
    private var client: VoiceApiClient? = null

    @After
    fun tearDown() {
        client?.disconnect()
    }

    @Test
    fun theDuplexDefaultFollowsTheEmulatorDetector() {
        val emulator = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = HalfDuplexAudio(),
            emulatorDetector = { true },
        )
        val device = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = HalfDuplexAudio(),
            emulatorDetector = { false },
        )
        try {
            assertTrue("an emulator must default to half duplex", emulator.halfDuplexMode.value)
            assertFalse("a physical device must default to full duplex", device.halfDuplexMode.value)
        } finally {
            emulator.disconnect()
            device.disconnect()
        }
    }

    @Test
    fun anEmulatorIsRecognisedFromItsBuildProperties() {
        // The values this project's voice37 emulator really reports.
        assertTrue(
            looksLikeEmulator(
                fingerprint = "google/sdk_gphone16k_arm64/emu64a:17/BP2A.250705.008/13123863:userdebug/dev-keys",
                model = "sdk_gphone16k_arm64",
                product = "sdk_gphone16k_arm64",
                hardware = "ranchu",
                brand = "google",
                device = "emu64a",
                manufacturer = "Google",
            ),
        )
        assertTrue(
            looksLikeEmulator(
                fingerprint = "generic/sdk/generic:8.0.0/OPS27.76-12-25/1:userdebug/test-keys",
                model = "Android SDK built for x86",
                product = "sdk_google_phone_x86",
                hardware = "goldfish",
                brand = "Android",
                device = "generic_x86",
                manufacturer = "Google",
            ),
        )
        assertFalse(
            looksLikeEmulator(
                fingerprint = "samsung/dm3qxxx/dm3q:14/UP1A.231005.007/X910XXU1BWLM:user/release-keys",
                model = "SM-S918B",
                product = "dm3qxxx",
                hardware = "qcom",
                brand = "samsung",
                device = "dm3q",
                manufacturer = "samsung",
            ),
        )
    }

    @Test
    fun theGreetingKeepsCaptureClosedUntilItsPlaybackIsReleased() {
        val session = halfDuplexSession()
        val audio = session.audio

        session.open()
        assertGreetingSent(session.socket)
        assertEquals("the greeting must not open the microphone", listOf<String>(), audio.calls)
        assertFalse("half duplex cannot report speaking", session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Paused, session.client.micHealthState.value)
        assertTrue(session.client.status.value.startsWith(VoiceApiClient.HALF_DUPLEX_PAUSED_STATUS))

        // The reply arrives over the socket long before any of it has been heard.
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver("""{"type":"response.output_audio.delta","delta":"AQID"}""")
        audio.playbackActive = true
        assertEquals(listOf("AQID"), audio.played)
        assertEquals("a delta must not open the microphone", listOf<String>(), audio.calls)

        // Draining is not enough: only the release means the last sample was heard.
        audio.playbackActive = false
        assertEquals(listOf<String>(), audio.calls)
        audio.releasePlayback()

        assertEquals(listOf("startCapture"), audio.calls)
        assertTrue(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun aMuteDuringPlaybackStopsTheAutomaticReopen() {
        val session = halfDuplexSession()
        session.open()
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver("""{"type":"response.output_audio.delta","delta":"AQID"}""")
        session.audio.playbackActive = true

        session.client.stopSpeak()
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)
        val callsAtMute = session.audio.calls.toList()

        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertEquals("a muted user must not get a microphone back", callsAtMute, session.audio.calls)
        assertFalse(session.audio.isCapturing())
        assertFalse(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)
    }

    @Test
    fun anExplicitUnmuteDuringPlaybackWaitsForTheRelease() {
        val session = halfDuplexSession()
        session.open()
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver("""{"type":"response.output_audio.delta","delta":"AQID"}""")
        session.audio.playbackActive = true

        session.client.startSpeak()
        assertEquals("an unmute during a reply must not open a record", listOf<String>(), session.audio.calls)

        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertEquals(listOf("startCapture"), session.audio.calls)
        assertTrue(session.client.isSpeakActive.value)
    }

    @Test
    fun aReplyWithoutAudioReopensTheMicrophoneOnItsOwn() {
        val session = halfDuplexSession()
        session.open()
        session.socket.deliver("""{"type":"response.created"}""")

        session.socket.deliver("""{"type":"response.done"}""")

        assertEquals(listOf("startCapture"), session.audio.calls)
        assertTrue(session.client.isSpeakActive.value)
    }

    @Test
    fun fullDuplexStillCapturesStraightThroughAReply() {
        val session = session(emulator = false)
        session.open()
        assertGreetingSent(session.socket)

        assertEquals(listOf("startCapture"), session.audio.calls)
        assertTrue(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)

        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver("""{"type":"response.output_audio.delta","delta":"AQID"}""")

        assertEquals("full duplex keeps the microphone open", listOf("startCapture"), session.audio.calls)
        assertTrue(session.client.isSpeakActive.value)
    }

    @Test
    fun switchingToHalfDuplexDuringAPlaybackClosesCaptureAtOnce() {
        val session = session(emulator = false)
        session.open()
        assertEquals(listOf("startCapture"), session.audio.calls)
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver("""{"type":"response.output_audio.delta","delta":"AQID"}""")
        session.audio.playbackActive = true

        session.client.setHalfDuplexMode(true)

        assertEquals(listOf("startCapture", "stopCapture"), session.audio.calls)
        assertFalse(session.audio.isCapturing())
        assertEquals(MicHealthState.Paused, session.client.micHealthState.value)

        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertEquals(listOf("startCapture", "stopCapture", "startCapture"), session.audio.calls)
        assertTrue(session.audio.isCapturing())
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun switchingBackToFullDuplexReopensTheMicrophoneWhileAReplyPlays() {
        val session = halfDuplexSession()
        session.open()
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver("""{"type":"response.output_audio.delta","delta":"AQID"}""")
        session.audio.playbackActive = true
        assertEquals(listOf<String>(), session.audio.calls)

        session.client.setHalfDuplexMode(false)

        assertEquals(listOf("startCapture"), session.audio.calls)
        assertTrue(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun aDisconnectDuringPlaybackLeavesNoPendingReopen() {
        val session = halfDuplexSession()
        session.open()
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver("""{"type":"response.output_audio.delta","delta":"AQID"}""")
        session.audio.playbackActive = true

        session.client.disconnect()
        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertEquals(MicHealthState.Idle, session.client.micHealthState.value)
        assertTrue(session.audio.calls.none { it == "startCapture" })
    }

    private fun assertGreetingSent(socket: ScriptedSocket) {
        assertTrue(socket.sent.any { it.contains("\"type\":\"response.create\"") })
    }

    private fun halfDuplexSession(): Session = session(emulator = true)

    private fun session(emulator: Boolean): Session {
        val audio = HalfDuplexAudio()
        val socket = ScriptedSocket()
        val created = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = audio,
            emulatorDetector = { emulator },
        )
        client = created
        return Session(created, audio, socket)
    }

    private class Session(
        val client: VoiceApiClient,
        val audio: HalfDuplexAudio,
        val socket: ScriptedSocket,
    ) {
        fun open() {
            client.establishSocket { listener -> socket.listener = listener; socket }
            socket.deliver("""{"type":"session.updated"}""")
        }
    }

    /**
     * The parts of the real engine half duplex depends on: whether capture is open, whether a reply is
     * playing, and a release that fires only when the sink is really gone.
     */
    private class HalfDuplexAudio : AudioEngine {
        val calls = mutableListOf<String>()
        val played = mutableListOf<String>()
        private var capturing = false
        private val level = MutableStateFlow(0f)

        @Volatile
        var playbackActive = false

        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null
        override var onPlaybackReleased: (() -> Unit)? = null
        override var halfDuplex: Boolean = false

        override fun startCapture(onAudioData: (String) -> Unit): MicStartResult {
            calls += "startCapture"
            capturing = true
            return MicStartResult.Started(AudioStreamManager.SAMPLE_RATE)
        }

        override fun stopCapture() {
            calls += "stopCapture"
            capturing = false
        }

        override fun isCapturing(): Boolean = capturing

        override fun isPlaybackActive(): Boolean = playbackActive

        override fun stopPlayback() {
            calls += "stopPlayback"
            playbackActive = false
        }

        override fun playAudio(base64Audio: String): Boolean {
            played += base64Audio
            return true
        }

        override fun interruptPlayback() {
            playbackActive = false
        }

        override fun openPlayback() = Unit

        /** What the engine does once `AudioTrack` has drained, stopped and been released. */
        fun releasePlayback() {
            onPlaybackIdle?.invoke()
            onPlaybackReleased?.invoke()
        }
    }

    private class ScriptedSocket : WebSocket {
        val sent = mutableListOf<String>()
        lateinit var listener: WebSocketListener

        fun deliver(text: String) {
            listener.onMessage(this, text)
        }

        override fun request(): Request = Request.Builder().url("https://example.com/").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean {
            sent += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = true

        override fun close(code: Int, reason: String?): Boolean = true

        override fun cancel() = Unit
    }
}
