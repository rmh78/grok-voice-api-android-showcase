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

/**
 * Half duplex on the emulator opens the record once per session and drops its audio in software for the
 * length of a reply. Closing and reopening it instead would be a fresh `pcm_prepare` on every reply,
 * which is the call the emulator's `virtio-snd` capture path fails.
 *
 * These sequences mirror the live session on `voice37`, where a tool call split one turn into two
 * overlapping replies and the first reply's release reopened the record under the second.
 */
class HalfDuplexLifecycleTest {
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
            audio = GatedAudio(),
            emulatorDetector = { true },
        )
        val device = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = GatedAudio(),
            emulatorDetector = { false },
        )
        val real = VoiceApiClient(handleToolCall = { _, _, _ -> }, debugApiKey = "", audio = GatedAudio())
        try {
            assertTrue("an emulator must default to half duplex", emulator.halfDuplexMode.value)
            assertFalse("a physical device must default to full duplex", device.halfDuplexMode.value)
            assertEquals(
                "the default is the device check, not a constant",
                isAndroidEmulator(),
                real.halfDuplexMode.value,
            )
        } finally {
            emulator.disconnect()
            device.disconnect()
            real.disconnect()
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
    fun switchingToHalfDuplexDuringAPlaybackGatesAtOnce() {
        val session = session(emulator = false)
        session.open()
        session.finishReply()
        assertEquals(1, session.socket.appends())
        assertFalse(session.audio.inputGated)

        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver(AUDIO_DELTA)
        session.audio.playbackActive = true

        session.client.setHalfDuplexMode(true)

        assertTrue("half duplex must gate the live reply at once", session.audio.inputGated)
        session.audio.captureChunk()
        assertEquals("a gated reply must send no PCM", 1, session.socket.appends())
        assertEquals(MicHealthState.Paused, session.client.micHealthState.value)
        assertEquals("switching mode must not reopen the record", 1, session.audio.opens)

        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertFalse(session.audio.inputGated)
        assertEquals("still one record", 1, session.audio.opens)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun switchingBackToFullDuplexLiftsTheGateWhileAReplyPlays() {
        val session = halfDuplexSession()
        session.open()
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver(AUDIO_DELTA)
        session.audio.playbackActive = true
        assertTrue(session.audio.inputGated)

        session.client.setHalfDuplexMode(false)

        assertFalse("full duplex captures during a reply", session.audio.inputGated)
        session.audio.captureChunk()
        assertEquals(1, session.socket.appends())
        assertEquals(1, session.audio.opens)
        assertTrue(session.client.isSpeakActive.value)
    }

    @Test
    fun oneRecordServesTheWholeSessionAcrossRepliesAndMute() {
        val session = halfDuplexSession()
        session.open()

        repeat(REPLIES) { index ->
            session.socket.deliver("""{"type":"response.created"}""")
            session.socket.deliver(AUDIO_DELTA)
            session.audio.playbackActive = true
            session.audio.releasePlayback()
            assertEquals("reply $index must not reopen the record", 1, session.audio.opens)

            session.sendToolResult(index)
        }

        session.client.stopSpeak()
        assertEquals("a mute must not close the record", 1, session.audio.opens)
        assertTrue("the record must stay open through a mute", session.audio.isCapturing())

        session.client.startSpeak()
        assertEquals("an unmute must not reopen the record", 1, session.audio.opens)
        assertTrue(session.audio.isCapturing())
        assertEquals("no close is ever issued", listOf("startCapture"), session.audio.calls)
    }

    @Test
    fun theGreetingAndEveryReplyKeepTheirAudioInsideTheApp() {
        val session = halfDuplexSession()
        session.open()

        // The greeting opens the record once, and gates it while it speaks.
        assertEquals(1, session.audio.opens)
        assertTrue(session.audio.inputGated)
        session.audio.captureChunk()
        assertEquals("a gated reply must send no PCM", 0, session.socket.appends())

        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver(AUDIO_DELTA)
        session.audio.playbackActive = true
        session.audio.releasePlayback()

        assertFalse("the gate lifts once the sink is released", session.audio.inputGated)
        session.audio.captureChunk()
        assertEquals("an open gate sends PCM", 1, session.socket.appends())
    }

    @Test
    fun aMutedUserSendsNoPcmButKeepsTheRecordOpen() {
        val session = halfDuplexSession()
        session.open()
        session.finishReply()
        assertEquals(1, session.socket.appends())

        session.client.stopSpeak()
        assertTrue("a mute engages the gate", session.audio.inputGated)
        assertTrue("a mute must not close the record", session.audio.isCapturing())
        session.audio.captureChunk()
        assertEquals("a muted user must send nothing", 1, session.socket.appends())

        session.client.startSpeak()
        assertFalse(session.audio.inputGated)
        session.audio.captureChunk()
        assertEquals("an unmute sends PCM again", 2, session.socket.appends())
    }

    @Test
    fun aFollowUpStartingBeforeTheFirstReleaseStaysGatedAcrossBothReplies() {
        val session = halfDuplexSession()
        session.open()
        session.finishReply()

        session.firstReplyPlaysAndCallsATool()
        session.sendToolResult(1)

        // Reply #2 starts while reply #1's audio is still draining.
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver(AUDIO_DELTA)

        assertTrue("reply #2 must keep the gate engaged", session.audio.inputGated)

        // Reply #1's sink releases now. It must not lift the gate under reply #2.
        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertTrue("reply #1's late release must keep the gate engaged", session.audio.inputGated)
        assertEquals("no reply may reopen the record", 1, session.audio.opens)
        assertEquals(MicHealthState.Paused, session.client.micHealthState.value)

        // Only when reply #2 has drained and released may the gate lift.
        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertFalse(session.audio.inputGated)
        assertEquals("still one record for the whole session", 1, session.audio.opens)
        assertTrue(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun aFirstReleaseBeforeTheFollowUpStartsStaysGatedUntilItFinishes() {
        val session = halfDuplexSession()
        session.open()
        session.finishReply()

        session.firstReplyPlaysAndCallsATool()
        session.sendToolResult(1)

        // Reply #1's sink releases before the server has confirmed reply #2. The tool result already
        // asked for it, so the gate must stay engaged.
        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertTrue("a requested follow-up must hold the gate", session.audio.inputGated)
        assertEquals(MicHealthState.Paused, session.client.micHealthState.value)

        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver(AUDIO_DELTA)
        assertTrue(session.audio.inputGated)

        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertFalse(session.audio.inputGated)
        assertEquals(1, session.audio.opens)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun aFollowUpWithoutAudioStillLiftsTheGate() {
        val session = halfDuplexSession()
        session.open()
        session.finishReply()

        session.firstReplyPlaysAndCallsATool()
        session.sendToolResult(1)
        session.audio.playbackActive = false
        session.audio.releasePlayback()
        assertTrue(session.audio.inputGated)

        // Reply #2 answers with text only and reports done without ever writing audio.
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver("""{"type":"response.done"}""")

        assertFalse(session.audio.inputGated)
        assertEquals(1, session.audio.opens)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
    }

    @Test
    fun aRefusedFollowUpStillLiftsTheGate() {
        val session = halfDuplexSession()
        session.open()
        session.finishReply()

        session.firstReplyPlaysAndCallsATool()
        session.sendToolResult(1)
        session.audio.playbackActive = false
        session.audio.releasePlayback()
        assertTrue(session.audio.inputGated)

        session.socket.deliver("""{"type":"error","error":{"message":"rate limited"}}""")

        assertFalse("a refused reply must not wedge the gate", session.audio.inputGated)
        assertEquals(1, session.audio.opens)
    }

    @Test
    fun fullDuplexStillCapturesAcrossAChainedToolCall() {
        val session = session(emulator = false)
        session.open()
        assertEquals(1, session.audio.opens)

        session.firstReplyPlaysAndCallsATool()
        session.sendToolResult(1)
        session.socket.deliver("""{"type":"response.created"}""")
        session.socket.deliver(AUDIO_DELTA)
        session.audio.playbackActive = false
        session.audio.releasePlayback()

        assertFalse("full duplex never gates capture", session.audio.inputGated)
        session.audio.captureChunk()
        assertEquals("full duplex keeps sending PCM during a reply", 1, session.socket.appends())
        assertTrue(session.client.isSpeakActive.value)
    }

    @Test
    fun aDisconnectClosesTheOneRecordAndLiftsTheGate() {
        val session = halfDuplexSession()
        session.open()
        session.finishReply()

        session.client.disconnect()

        assertFalse(session.audio.inputGated)
        assertFalse(session.audio.isCapturing())
        assertEquals("exactly one open and one close", 1, session.audio.opens)
        assertEquals(1, session.audio.calls.count { it == "stopCapture" })
        assertEquals(MicHealthState.Idle, session.client.micHealthState.value)
    }

    private fun halfDuplexSession(): Session = session(emulator = true)

    private fun session(emulator: Boolean): Session {
        val audio = GatedAudio()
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
        val audio: GatedAudio,
        val socket: ScriptedSocket,
    ) {
        fun open() {
            client.establishSocket { listener -> socket.listener = listener; socket }
            socket.deliver("""{"type":"session.updated"}""")
            // The greeting is a reply of its own; let it play out so the test starts from listening.
            audio.playbackActive = false
            audio.releasePlayback()
        }

        /** Lets one chunk through and returns everything the client sent so far. */
        fun finishReply() {
            socket.deliver("""{"type":"response.created"}""")
            socket.deliver(AUDIO_DELTA)
            audio.playbackActive = true
            audio.releasePlayback()
            audio.captureChunk()
        }

        /** Reply #1 states what it does, then asks for a tool. */
        fun firstReplyPlaysAndCallsATool() {
            socket.deliver("""{"type":"response.created"}""")
            socket.deliver(AUDIO_DELTA)
            audio.playbackActive = true
            socket.deliver(
                """{"type":"response.function_call_arguments.done","name":"navigate_to_screen",""" +
                    """"arguments":"{\"destination\":\"settings\"}","call_id":"call_1"}""",
            )
            socket.deliver("""{"type":"response.done"}""")
        }

        /** Answers a tool, which makes the client send the follow-up `response.create`. */
        fun sendToolResult(index: Int) {
            client.sendToolCallResponse(ToolResult(callId = "call_$index", output = "ok"))
        }
    }

    private class ScriptedSocket : WebSocket {
        val sent = mutableListOf<String>()
        lateinit var listener: WebSocketListener

        fun deliver(text: String) {
            listener.onMessage(this, text)
        }

        /** PCM frames the client actually sent to the server, which is what "audio left the app" means. */
        fun appends(): Int = sent.count { it.contains("\"type\":\"input_audio_buffer.append\"") }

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

    private companion object {
        const val REPLIES = 3
        const val AUDIO_DELTA = """{"type":"response.output_audio.delta","delta":"AQID"}"""
    }
}
