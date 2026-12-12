package com.example.voiceapitest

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
}
