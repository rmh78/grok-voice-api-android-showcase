package com.example.voiceapitest

import com.example.voiceapitest.protocol.RealtimeProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class VoiceSessionLifecycleTest {
    private val json = Json

    @Test
    fun immediateCallbackDuringOpenIsTheActiveSocket() {
        val session = Session()
        val socket = ScriptedSocket()
        lateinit var listener: WebSocketListener
        session.client.establishSocket { created ->
            listener = created
            created.onFailure(socket, IOException("immediate"), null)
            socket
        }

        assertEquals(listOf(1000 to "Voice Agent deactivated"), socket.closes)
        assertEquals(listOf("request", "abandon"), session.focus.calls)
        assertEquals(listOf("stopCapture", "stopPlayback"), session.audio.calls)
        assertEquals("Disconnected", session.client.status.value)
        assertFalse(session.client.isConnected.value)
        assertFalse(session.client.isSpeakActive.value)
        listener.onMessage(socket, """{"type":"ping","timestamp":1}""")
        assertTrue(socket.sent.isEmpty())
    }

    @Test
    fun activePingIsAnsweredWithPong() {
        val session = Session()
        val socket = session.bind()
        session.listener.onMessage(socket, """{"type":"ping","timestamp":1700000000123}""")
        session.listener.onMessage(socket, """{"type":"ping"}""")
        session.listener.onMessage(socket, """{"type":"ping","timestamp":null}""")

        assertEquals(3, socket.sent.size)
        assertJsonEquals("""{"type":"pong","ping_timestamp":1700000000123}""", socket.sent[0])
        assertJsonEquals("""{"type":"pong"}""", socket.sent[1])
        assertJsonEquals("""{"type":"pong"}""", socket.sent[2])
        assertEquals("", session.client.status.value)
        assertFalse(session.client.isConnected.value)
    }

    @Test
    fun serverCloseStopsAudioAndClearsTheSession() {
        val session = Session()
        val socket = session.bind()
        session.speak(socket)
        val reason = "ephemeral-token-secret"

        session.listener.onClosing(socket, 1001, reason)
        assertEquals(listOf(1001 to reason), socket.closes)
        assertTrue(session.client.isConnected.value)
        assertTrue(session.client.isSpeakActive.value)

        session.listener.onClosed(socket, 1001, reason)
        assertEquals(listOf(1001 to reason), socket.closes)
        assertFalse(session.client.isConnected.value)
        assertFalse(session.client.isSpeakActive.value)
        assertEquals("Disconnected", session.client.status.value)
        assertFalse(session.audio.capturing)
        assertEquals(listOf("startCapture", "stopCapture", "stopPlayback"), session.audio.calls)
        assertEquals(listOf("request", "abandon"), session.focus.calls)

        session.listener.onClosed(socket, 1001, reason)
        session.listener.onFailure(socket, IOException(reason), null)
        assertEquals(listOf(1001 to reason), socket.closes)
        assertEquals(listOf("request", "abandon"), session.focus.calls)
        assertEquals(listOf("startCapture", "stopCapture", "stopPlayback"), session.audio.calls)
    }

    @Test
    fun failureStopsAudioAndClearsTheSession() {
        val session = Session()
        val socket = session.bind()
        session.speak(socket)

        session.listener.onFailure(socket, IOException("ephemeral-token-secret"), null)

        assertEquals(listOf(1000 to "Voice Agent deactivated"), socket.closes)
        assertFalse(session.client.isConnected.value)
        assertFalse(session.client.isSpeakActive.value)
        assertEquals("Disconnected", session.client.status.value)
        assertFalse(session.audio.capturing)
        assertEquals(listOf("startCapture", "stopCapture", "stopPlayback"), session.audio.calls)
        assertEquals(listOf("request", "abandon"), session.focus.calls)

        session.client.disconnect()
        assertEquals(listOf(1000 to "Voice Agent deactivated"), socket.closes)
        assertEquals(listOf("request", "abandon"), session.focus.calls)
    }

    @Test
    fun staleSocketIsIgnored() {
        val session = Session()
        val active = session.bind()
        session.speak(active)
        val stale = ScriptedSocket()
        session.bind(stale)
        session.listener.onMessage(stale, """{"type":"session.updated"}""")
        val callsBeforeStale = session.audio.calls.toList()

        session.listener.onMessage(active, """{"type":"ping","timestamp":4}""")
        session.listener.onMessage(active, "{")
        session.listener.onClosing(active, 1000, "old-secret")
        session.listener.onClosed(active, 1000, "old-secret")
        session.listener.onFailure(active, IOException("old-secret"), null)

        assertEquals(callsBeforeStale, session.audio.calls)
        assertTrue(session.client.isConnected.value)
        assertTrue(session.client.isSpeakActive.value)
        assertEquals("Connected", session.client.status.value)
        assertEquals(1, active.sent.size)
        val greeting = json.parseToJsonElement(active.sent.single()).jsonObject
        assertEquals("response.create", greeting.getValue("type").jsonPrimitive.content)
        assertTrue(greeting.getValue("response").jsonObject.containsKey("instructions"))
        assertTrue(stale.sent.isEmpty())
        assertEquals(listOf(1000 to "old-secret"), active.closes)
        assertTrue(stale.closes.isEmpty())
        assertEquals(listOf("request"), session.focus.calls)

        session.listener.onMessage(stale, """{"type":"ping"}""")
        assertJsonEquals("""{"type":"pong"}""", stale.sent.single())
    }

    @Test
    fun backgroundStopDisconnectsAndRotationKeepsTheSession() {
        val rotating = Session()
        val rotatingSocket = rotating.bind()
        rotating.speak(rotatingSocket)
        disconnectVoiceSessionOnStop(isChangingConfigurations = true, rotating.client::disconnect)
        assertTrue(rotating.client.isConnected.value)
        assertTrue(rotating.client.isSpeakActive.value)
        assertTrue(rotating.audio.capturing)
        assertTrue(rotatingSocket.closes.isEmpty())
        assertEquals(listOf("request"), rotating.focus.calls)

        val background = Session()
        val backgroundSocket = background.bind()
        background.speak(backgroundSocket)
        disconnectVoiceSessionOnStop(isChangingConfigurations = false, background.client::disconnect)
        disconnectVoiceSessionOnStop(isChangingConfigurations = false, background.client::disconnect)
        assertFalse(background.client.isConnected.value)
        assertFalse(background.client.isSpeakActive.value)
        assertEquals("Disconnected", background.client.status.value)
        assertFalse(background.audio.capturing)
        assertEquals(listOf(1000 to "Voice Agent deactivated"), backgroundSocket.closes)
        assertEquals(listOf("request", "abandon"), background.focus.calls)
    }

    private fun assertJsonEquals(expected: String, actual: String) {
        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(actual))
    }

    private class Session {
        val audio = RecordingAudio()
        val focus = RecordingFocus()
        val client: VoiceApiClient = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            audioFocusPlatform = focus,
            debugApiKey = "",
            audio = audio,
        )
        val listener: WebSocketListener = client.socketListener()

        fun bind(socket: ScriptedSocket = ScriptedSocket()): ScriptedSocket {
            client.bindSocket(socket)
            return socket
        }

        fun speak(socket: ScriptedSocket) {
            listener.onMessage(socket, """{"type":"session.updated"}""")
            client.startSpeak()
        }
    }

    private class RecordingFocus : AudioFocusPlatform {
        val calls = mutableListOf<String>()

        override fun request(): Boolean {
            calls += "request"
            return true
        }

        override fun abandon() {
            calls += "abandon"
        }
    }

    private class RecordingAudio : AudioEngine {
        val calls = mutableListOf<String>()
        var capturing = false
        private val level = MutableStateFlow(0f)

        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null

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

        override fun isPlaybackActive(): Boolean = false

        override fun stopPlayback() {
            calls += "stopPlayback"
        }

        override fun playAudio(base64Audio: String): Boolean = false

        override fun interruptPlayback() = Unit

        override fun openPlayback() = Unit
    }

    private class ScriptedSocket : WebSocket {
        val sent = mutableListOf<String>()
        val closes = mutableListOf<Pair<Int, String?>>()

        override fun request(): Request = Request.Builder().url("https://example.com/").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean {
            sent += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = true

        override fun close(code: Int, reason: String?): Boolean {
            closes += code to reason
            return true
        }

        override fun cancel() = Unit
    }
}
