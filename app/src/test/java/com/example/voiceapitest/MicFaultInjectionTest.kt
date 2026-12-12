package com.example.voiceapitest

import com.example.voiceapitest.protocol.ToolResult
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * End-to-end JVM wiring test: the real [AudioStreamManager] with scripted sources drives
 * [VoiceApiClient], so the escalation from an exhausted capture to the session state is verified
 * without a device, Robolectric or real backoff waits.
 */
class MicFaultInjectionTest {
    private var rig: MicRig? = null
    private var client: VoiceApiClient? = null

    @After
    fun tearDown() {
        client?.disconnect()
        rig?.manager?.stopCapture()
    }

    @Test
    fun transientFaultsKeepTheSessionAndTheChipActive() {
        val session = open()
        session.rig.awaitSource(0)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
        assertTrue(session.client.isSpeakActive.value)

        // Every error code the capture loop treats as a fault recovers on the first restart. No healthy
        // read lands between the faults, so the ladder advances 150 -> 400 -> 1000 as designed.
        val codes = listOf(
            ScriptedMicSource.ERROR_DEAD_OBJECT,
            0,
            ScriptedMicSource.ERROR_INVALID_OPERATION,
        )
        codes.forEachIndexed { index, code ->
            session.rig.factory.sources[index].feedError(code)
            session.rig.awaitSource(index + 1)
            awaitUntil("restart ${index + 1} to succeed") {
                session.rig.restartOutcomes().count { it == "succeeded" } == index + 1
            }
        }
        session.rig.factory.sources.last().feedSamples(3)
        session.rig.awaitInputChunks()

        assertEquals(listOf(150L, 400L, 1_000L), session.rig.restartDelays())
        assertTrue("the session must survive transient faults", session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
        assertEquals(listOf("request"), session.focus.calls)
    }

    @Test
    fun exhaustedCaptureFlipsTheSessionOffWithAnErrorChipAndCleanFocus() {
        val sleeper = GatedSleeper(gateOpen = false)
        val session = open(sleeper) { factory ->
            factory.onOpen = { source -> source.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT) }
        }
        session.rig.awaitSource(0)
        assertTrue(session.client.isSpeakActive.value)

        // Drive the three backoffs by hand so the escalation is observed at a deterministic point.
        repeat(3) {
            assertEquals(session.rig.expectedDelays()[it], sleeper.awaitEntered())
            sleeper.allow()
        }

        awaitUntil("capture to be given up") { session.rig.captureFailures == 1 }
        // mic.close is emitted before the engine invokes the failure callback, so the session state
        // settles just after the last NDJSON line.
        awaitUntil("the session to stop speaking") { !session.client.isSpeakActive.value }

        assertFalse("a dead capture must not look active", session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Error, session.client.micHealthState.value)
        assertEquals(listOf("request", "abandon"), session.focus.calls)
        assertTrue(session.client.status.value.startsWith("Microphone stopped"))
        assertEquals("exhausted", session.rig.restartOutcomes().last())
        assertFalse(session.rig.manager.micConditions.value.active)
        assertTrue(session.rig.manager.micConditions.value.error)
        session.rig.assertNoLeaks()
    }

    @Test
    fun mutingDuringBackoffAbortsTheRestartAndStaysMuted() {
        val sleeper = GatedSleeper(gateOpen = false)
        val session = open(sleeper)
        session.rig.factory.sources.single().feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        assertEquals(150L, sleeper.awaitEntered())

        session.client.stopSpeak()

        assertEquals("aborted", session.rig.restartOutcomes().last())
        assertEquals(1, session.rig.factory.calls.get())
        assertFalse(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)
        session.rig.assertNoLeaks()
    }

    @Test
    fun disconnectingDuringBackoffAbortsTheRestartAndResetsTheChip() {
        val sleeper = GatedSleeper(gateOpen = false)
        val session = open(sleeper)
        session.rig.factory.sources.single().feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        assertEquals(150L, sleeper.awaitEntered())

        session.client.disconnect()

        assertEquals("aborted", session.rig.restartOutcomes().last())
        assertEquals(1, session.rig.factory.calls.get())
        assertFalse(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Idle, session.client.micHealthState.value)
        session.rig.assertNoLeaks()
    }

    @Test
    fun aHealthyChunkAfterRecoveryClearsTheLatchedError() {
        val session = open()
        session.rig.factory.sources.single().feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        val recovered = session.rig.awaitSource(1)
        session.rig.awaitRestartOutcome("succeeded")
        recovered.feedSamples(3)

        session.rig.awaitInputChunks()
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
        assertEquals(
            MicCaptureConditions(active = true),
            session.rig.manager.micConditions.value,
        )
    }

    @Test
    fun aFiveTurnSessionKeepsStreamingThroughBargeInToolCallAndRecovery() {
        val rig = MicRig()
        this.rig = rig
        val engine = MultiTurnMicEngine(rig)
        lateinit var created: VoiceApiClient
        created = VoiceApiClient(
            handleToolCall = { name, _, callId ->
                created.sendToolCallResponse(ToolResult(callId = callId, output = "navigated:$name"))
            },
            audioFocusPlatform = RecordingFocus(),
            debugApiKey = "",
            audio = engine,
        )
        client = created
        val socket = RecordingSocket()
        created.establishSocket { listener ->
            socketListener = listener
            socket
        }

        // Turn 1: the session opens, greets once, and capture starts streaming PCM to the socket.
        socketListener.onMessage(socket, """{"type":"session.updated"}""")
        rig.factory.sources.single().feedSamples(4)
        socket.awaitAppend(after = 0)
        assertActive(created)
        assertEquals("one-time greeting", 1, socket.frames("response.create").size)
        val afterTurn1 = socket.appendCount()

        // Turn 2: the assistant replies and the user barges in; playback is flushed but capture lives.
        socketListener.onMessage(socket, """{"type":"response.created"}""")
        socketListener.onMessage(socket, """{"type":"response.output_audio.delta","delta":"AQID"}""")
        assertEquals("the reply was queued for playback", listOf("AQID"), engine.played)

        socketListener.onMessage(socket, """{"type":"input_audio_buffer.speech_started"}""")
        assertEquals("barge-in flushes the track", listOf("pause", "flush", "play"), engine.playbackCalls)
        socketListener.onMessage(socket, """{"type":"response.output_audio.delta","delta":"stale"}""")
        assertEquals("a stale delta after barge-in is dropped", listOf("AQID"), engine.played)

        rig.factory.sources.single().feedSamples(4)
        socket.awaitAppend(after = afterTurn1)
        assertActive(created)
        assertTrue("barge-in must keep capture open", rig.manager.isCapturing())
        assertEquals("You are speaking", created.status.value)
        val afterTurn2 = socket.appendCount()

        // Turn 3: a tool call completes while capture keeps streaming.
        socketListener.onMessage(
            socket,
            """{"type":"response.function_call_arguments.done","name":"navigate_to_screen","arguments":"{}","call_id":"call_1"}""",
        )
        socketListener.onMessage(socket, """{"type":"response.done"}""")
        rig.factory.sources.single().feedSamples(4)
        socket.awaitAppend(after = afterTurn2)
        assertEquals("navigate_to_screen", created.lastTool.value)
        assertEquals("the tool result is sent back", 1, socket.frames("conversation.item.create").size)
        assertActive(created)
        assertEquals("a tool call must not restart the mic", 1, rig.factory.sources.size)
        val afterTurn3 = socket.appendCount()

        // Turn 4: a mid-turn dead object replaces the source and streaming resumes from it.
        rig.factory.sources.single().feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        val replacement = rig.awaitSource(1)
        rig.awaitRestartOutcome("succeeded")
        replacement.feedSamples(4)
        socket.awaitAppend(after = afterTurn3)
        assertActive(created)
        assertTrue("the recovered capture is still live", rig.manager.isCapturing())
        assertEquals(listOf(150L), rig.restartDelays())
        val afterTurn4 = socket.appendCount()

        // Turn 5: a normal post-recovery turn still streams, then disconnect leaves nothing behind.
        socketListener.onMessage(socket, """{"type":"response.created"}""")
        socketListener.onMessage(socket, """{"type":"response.output_audio.delta","delta":"BAUG"}""")
        socketListener.onMessage(socket, """{"type":"input_audio_buffer.committed"}""")
        replacement.feedSamples(4)
        socket.awaitAppend(after = afterTurn4)
        assertActive(created)
        assertTrue("the session stayed connected across five turns", created.isConnected.value)

        created.disconnect()

        assertFalse(created.isConnected.value)
        assertFalse(created.isSpeakActive.value)
        assertEquals(MicHealthState.Idle, created.micHealthState.value)
        assertTrue("the socket is closed on disconnect", socket.closes.isNotEmpty())
        rig.assertNoLeaks()
    }

    private fun assertActive(client: VoiceApiClient) {
        assertTrue("connected", client.isConnected.value)
        assertTrue("speak active", client.isSpeakActive.value)
        assertEquals(MicHealthState.Active, client.micHealthState.value)
    }

    private class Session(val rig: MicRig, val client: VoiceApiClient, val focus: RecordingFocus)

    /**
     * Opens a scripted session. Capture starts on `session.updated`, so [configure] runs first: a test
     * that wants a source which faults from its first read must script it before the start.
     */
    private fun open(
        sleeper: GatedSleeper = GatedSleeper(gateOpen = true),
        configure: (ScriptedMicFactory) -> Unit = {},
    ): Session {
        val rig = MicRig(sleeper = sleeper)
        this.rig = rig
        configure(rig.factory)
        val focus = RecordingFocus()
        val created = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            audioFocusPlatform = focus,
            debugApiKey = "",
            audio = rig.manager,
        )
        client = created
        val socket = ScriptedSocket()
        created.establishSocket { listener ->
            socketListener = listener
            socket
        }
        socketListener.onMessage(socket, """{"type":"session.updated"}""")
        return Session(rig, created, focus)
    }

    private lateinit var socketListener: WebSocketListener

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

    private class ScriptedSocket : WebSocket {
        override fun request(): Request = Request.Builder().url("https://example.com/").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean = true

        override fun send(bytes: ByteString): Boolean = true

        override fun close(code: Int, reason: String?): Boolean = true

        override fun cancel() = Unit
    }

    /**
     * Records every client frame so a turn can assert what actually reached the wire. [awaitAppend]
     * waits for new PCM rather than sleeping, which keeps each turn deterministic.
     */
    private class RecordingSocket : WebSocket {
        private val sentFrames = CopyOnWriteArrayList<String>()
        val closes = CopyOnWriteArrayList<Pair<Int, String?>>()

        override fun request(): Request = Request.Builder().url("https://example.com/").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean {
            sentFrames.add(text)
            return true
        }

        override fun send(bytes: ByteString): Boolean = true

        override fun close(code: Int, reason: String?): Boolean {
            closes.add(code to reason)
            return true
        }

        override fun cancel() = Unit

        fun appendCount(): Int = frames("input_audio_buffer.append").size

        fun frames(type: String): List<String> = sentFrames.filter { it.contains("\"type\":\"$type\"") }

        fun awaitAppend(after: Int) {
            awaitUntil("PCM frames past $after") { appendCount() > after }
        }
    }
}
