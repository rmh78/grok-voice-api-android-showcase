package com.example.voiceapitest

import com.example.voiceapitest.protocol.ClientEvent
import com.example.voiceapitest.protocol.RealtimeProtocol
import com.example.voiceapitest.protocol.ServerEvent
import com.example.voiceapitest.protocol.ToolResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GreetingTest {
    private val json = Json

    @Test
    fun sessionUpdatedGreetsOnceAfterTheMicrophoneOpens() {
        val log = RecordingLog()
        val audio = FakeAudio()
        val transcriptAtSend = mutableListOf<String>()
        lateinit var client: VoiceApiClient
        val socket = ScriptedSocket { transcriptAtSend += client.transcript.value }
        audio.sentCount = { socket.sent.size }
        client = client(audio, log)
        client.bindSocket(socket)
        client.onServerEvent(ServerEvent.ResponseAudioTranscriptDelta("vorher"), socket = socket)

        client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)

        assertEquals(0, audio.sentAtCaptureStart)
        assertEquals(listOf(""), transcriptAtSend)
        assertEquals("", client.transcript.value)
        assertEquals(listOf("startCapture"), audio.calls)
        assertTrue(client.isConnected.value)
        assertTrue(client.isSpeakActive.value)
        assertGreeting(socket.sent.single())
        val greetingLog = log.clients.single()
        assertEquals("response.create", greetingLog["type"])
        assertEquals(EXPECTED_GREETING.length, greetingLog["instructions_chars"])

        client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)

        assertEquals(1, socket.sent.size)
        assertEquals(listOf("startCapture"), audio.calls)
        assertEquals(1, log.clients.size)
    }

    @Test
    fun sessionUpdatedWithoutASocketDoesNotUseUpTheGreeting() {
        val audio = FakeAudio()
        val client = client(audio)
        client.onServerEvent(ServerEvent.SessionUpdated)
        assertTrue(client.isConnected.value)
        assertEquals(listOf("startCapture"), audio.calls)

        val socket = ScriptedSocket()
        client.bindSocket(socket)
        client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)

        assertGreeting(socket.sent.single())
        assertEquals(listOf("startCapture"), audio.calls)
    }

    @Test
    fun aStaleSessionUpdatedDoesNotGreet() {
        val client = client(FakeAudio())
        val live = ScriptedSocket()
        val stale = ScriptedSocket()
        client.bindSocket(live)

        client.onServerEvent(ServerEvent.SessionUpdated, socket = stale)

        assertTrue(stale.sent.isEmpty())
        assertFalse(client.isConnected.value)
        client.onServerEvent(ServerEvent.SessionUpdated, socket = live)
        assertGreeting(live.sent.single())
        assertTrue(stale.sent.isEmpty())
    }

    @Test
    fun conversationCreatedArmsAnotherGreeting() {
        val audio = FakeAudio()
        val client = client(audio)
        val socket = ScriptedSocket()
        client.bindSocket(socket)
        client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)
        client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)

        client.onServerEvent(ServerEvent.ConversationCreated, socket = socket)
        client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)

        assertEquals(3, socket.sent.size)
        assertGreeting(socket.sent[0])
        assertJsonEquals(
            RealtimeProtocol.encode(ClientEvent.SessionUpdate(AudioStreamManager.SAMPLE_RATE)),
            socket.sent[1],
        )
        assertGreeting(socket.sent[2])
        assertEquals(listOf("startCapture"), audio.calls)
    }

    @Test
    fun disconnectAndANewSocketGreetAgain() {
        val audio = FakeAudio()
        val client = client(audio)
        val first = ScriptedSocket()
        client.bindSocket(first)
        client.onServerEvent(ServerEvent.SessionUpdated, socket = first)
        assertGreeting(first.sent.single())

        client.disconnect()
        assertFalse(client.isConnected.value)
        assertEquals(listOf(1000 to "Voice Agent deactivated"), first.closes)

        val second = ScriptedSocket()
        audio.sentCount = { second.sent.size }
        client.bindSocket(second)
        client.onServerEvent(ServerEvent.SessionUpdated, socket = second)

        assertEquals(0, audio.sentAtCaptureStart)
        assertGreeting(second.sent.single())
        assertEquals(1, first.sent.size)
    }

    @Test
    fun connectArmsAnotherGreetingOnTheSameSocket() {
        val socket = ScriptedSocket()
        // Unconfined dispatchers keep the credential handshake synchronous, so this test never has to
        // swap the global Dispatchers.Main (which races with a coroutine resuming on a real thread).
        val client = client(FakeAudio(), connectDispatcher = Dispatchers.Unconfined)
        try {
            client.bindSocket(socket)
            client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)
            client.connect()
            client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)
            assertEquals(2, socket.sent.size)
            assertGreeting(socket.sent[0])
            assertGreeting(socket.sent[1])
        } finally {
            client.disconnect()
        }
    }

    @Test
    fun speechStartedInterruptsPlaybackAndDoesNotGreetAgain() {
        val audio = FakeAudio()
        val client = client(audio)
        val socket = ScriptedSocket()
        client.bindSocket(socket)
        client.onServerEvent(ServerEvent.SessionUpdated, socket = socket)
        client.onServerEvent(ServerEvent.ResponseAudioDelta("queued"), socket = socket)

        client.onServerEvent(ServerEvent.SpeechStarted, socket = socket)

        assertEquals(listOf("queued"), audio.played)
        assertEquals(listOf("pause", "flush", "play"), audio.output.calls)
        assertEquals("You are speaking", client.status.value)
        assertTrue(client.isConnected.value)
        assertTrue(client.isSpeakActive.value)
        assertGreeting(socket.sent.single())

        client.onServerEvent(ServerEvent.ResponseAudioDelta("stale"), socket = socket)
        assertEquals(listOf("queued"), audio.played)
        assertEquals(1, socket.sent.size)
    }

    @Test
    fun toolContinuationResponseCreateStaysBare() {
        val log = RecordingLog()
        val socket = ScriptedSocket()
        val client = client(FakeAudio(), log)
        client.bindSocket(socket)
        client.onServerEvent(
            ServerEvent.ResponseFunctionCallArgumentsDone(
                name = "navigate_to_screen",
                argumentsJson = "{}",
                callId = "call_1",
            ),
            socket = socket,
        )
        client.onServerEvent(ServerEvent.Unknown("response.done"), socket = socket)
        client.sendToolCallResponse(ToolResult(callId = "call_1", output = "ok"))

        assertEquals(2, socket.sent.size)
        assertJsonEquals("""{"type":"response.create"}""", socket.sent[1])
        val createLog = log.clients.last()
        assertEquals("response.create", createLog["type"])
        assertFalse(createLog.containsKey("instructions_chars"))
    }

    private fun assertGreeting(text: String) {
        val event = json.parseToJsonElement(text).jsonObject
        assertEquals("response.create", event.getValue("type").jsonPrimitive.content)
        val instructions = event.getValue("response").jsonObject
            .getValue("instructions").jsonPrimitive.content
        assertEquals(EXPECTED_GREETING, instructions)
    }

    private fun assertJsonEquals(expected: String, actual: String) {
        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(actual))
    }

    private fun client(
        audio: AudioEngine,
        voiceLog: VoiceSessionLogger = NoOpVoiceSessionLogger,
        connectDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    ): VoiceApiClient = VoiceApiClient(
        handleToolCall = { _, _, _ -> },
        debugApiKey = "",
        audio = audio,
        voiceLog = voiceLog,
        connectDispatcher = connectDispatcher,
        credentialDispatcher = Dispatchers.Unconfined,
    )

    private class RecordingLog : VoiceSessionLogger {
        val clients = mutableListOf<Map<String, Any?>>()

        override fun log(kind: String, fields: Map<String, Any?>) {
            if (kind == "client") clients += fields
        }
    }

    private class ScriptedSocket(
        private val onSend: (String) -> Unit = {},
    ) : WebSocket {
        val sent = mutableListOf<String>()
        val closes = mutableListOf<Pair<Int, String?>>()

        override fun request(): Request = Request.Builder().url("https://example.com/").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean {
            onSend(text)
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

    private class RecordingOutput : PlaybackOutput {
        val calls = mutableListOf<String>()

        override fun pause() {
            calls += "pause"
        }

        override fun flush() {
            calls += "flush"
        }

        override fun play() {
            calls += "play"
        }
    }

    private class FakeAudio : AudioEngine {
        val calls = mutableListOf<String>()
        val played = mutableListOf<String>()
        val output = RecordingOutput()
        val pipeline = AudioPipelineState<Unit, RecordingOutput>()
        var sentAtCaptureStart = -1
        var sentCount: () -> Int = { -1 }
        private var capturing = false
        private val level = MutableStateFlow(0f)

        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null

        override fun startCapture(onAudioData: (String) -> Unit): MicStartResult {
            calls += "startCapture"
            sentAtCaptureStart = sentCount()
            capturing = true
            return MicStartResult.Started(AudioStreamManager.SAMPLE_RATE)
        }

        override fun stopCapture() {
            calls += "stopCapture"
            capturing = false
        }

        override fun isCapturing(): Boolean = capturing

        override fun isPlaybackActive(): Boolean = pipeline.isPlaybackActive()

        override fun stopPlayback() {
            calls += "stopPlayback"
        }

        override fun playAudio(base64Audio: String): Boolean {
            if (!pipeline.acceptsPlayback()) return false
            return when (val result = pipeline.enqueuePlayback(floatArrayOf(1f))) {
                is PlaybackEnqueue.Start -> {
                    check(pipeline.installPlaybackDevice(result.epoch, output))
                    played += base64Audio
                    true
                }
                PlaybackEnqueue.Queued -> {
                    played += base64Audio
                    true
                }
                PlaybackEnqueue.Rejected -> false
            }
        }

        override fun interruptPlayback() {
            val track = pipeline.interruptPlayback() ?: return
            flushPlaybackOutput(track)
        }

        override fun openPlayback() {
            pipeline.openPlayback()
        }
    }

    private companion object {
        const val EXPECTED_GREETING =
            "Begrüße den Nutzer einmal in einem kurzen, natürlichen deutschen Satz als Sprachassistent im Auto. " +
                "Erwähne kurz, dass du Bildschirme wechseln oder den aktuellen Bildschirm analysieren kannst. " +
                "Stelle keine Rückfragen."
    }
}
