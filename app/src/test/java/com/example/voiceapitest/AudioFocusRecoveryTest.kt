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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Deterministic JVM tests for the audio-focus recovery loop: a notification (transient loss) pauses
 * capture and `AUDIOFOCUS_GAIN` brings it back, while a permanent loss stops the session for good.
 * The real [AudioStreamManager] with scripted sources drives [VoiceApiClient], so the assertions are
 * about actual capture state and actual PCM reaching the socket, not about intent flags.
 */
class AudioFocusRecoveryTest {
    private var rig: MicRig? = null
    private var client: VoiceApiClient? = null

    @After
    fun tearDown() {
        client?.disconnect()
        rig?.manager?.stopCapture()
    }

    @Test
    fun transientLossSuspendsCaptureAndGainReopensItWithFreshPcm() {
        val session = open()
        val socket = session.socket
        // Exactly four reads of 1200 samples make exactly two 2400-sample chunks, so the append count
        // is a deterministic "the capture is streaming" signal.
        session.rig.factory.sources.single().feedSamples(4)
        socket.awaitAppendCount(2)
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)
        assertTrue(session.rig.manager.isCapturing())
        val beforeLoss = socket.appendCount()

        session.client.onPlatformFocusChange(PlatformFocusChange.LossTransient)

        assertTrue("the socket must stay connected", session.client.isConnected.value)
        assertEquals("the chip must say the mic is paused", MicHealthState.Suspended, session.client.micHealthState.value)
        assertTrue("the capture must really stop", !session.rig.manager.isCapturing())
        assertTrue("the user still wants to talk", session.client.isSpeakActive.value)
        assertEquals("a suspension must keep the focus request", listOf("request"), session.focus.calls)

        // stopCapture joined the loop, so nothing can append to the socket while suspended.
        val afterSuspend = socket.appendCount()
        assertEquals("a suspended capture must send no more PCM", beforeLoss, afterSuspend)

        session.client.onPlatformFocusChange(PlatformFocusChange.Gain)

        val resumed = session.rig.awaitSource(1)
        resumed.feedSamples(4)
        socket.awaitAppend(after = afterSuspend)

        assertEquals("capture restarted on gain", 2, session.rig.factory.sources.size)
        assertTrue(session.rig.manager.isCapturing())
        awaitUntil("the chip to return to Active") {
            session.client.micHealthState.value == MicHealthState.Active
        }
        assertTrue("fresh PCM reached the socket", socket.appendCount() > afterSuspend)
        assertEquals("the focus request was never given back", listOf("request"), session.focus.calls)

        session.client.disconnect()
        session.rig.assertNoLeaks()
    }

    @Test
    fun mutingDuringASuspensionMeansGainNeverReopensTheMicrophone() {
        val session = open()
        session.rig.factory.sources.single().feedSamples(4)
        session.socket.awaitAppend(after = 0)

        session.client.onPlatformFocusChange(PlatformFocusChange.LossTransient)
        session.client.stopSpeak()
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)

        session.client.onPlatformFocusChange(PlatformFocusChange.Gain)

        assertEquals("no capture may start after an explicit mute", 1, session.rig.factory.calls.get())
        assertFalse(session.rig.manager.isCapturing())
        assertFalse(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)
        session.rig.assertNoLeaks()
    }

    @Test
    fun startSpeakDuringASuspensionReopensCaptureAndDoesNotStrandTheAutoResume() {
        val session = open()
        session.rig.factory.sources.single().feedSamples(4)
        session.socket.awaitAppend(after = 0)

        session.client.onPlatformFocusChange(PlatformFocusChange.LossTransient)
        assertEquals(MicHealthState.Suspended, session.client.micHealthState.value)
        assertFalse(session.rig.manager.isCapturing())
        // The suspension keeps `isSpeakActive` true, so an Unmute tap has to reopen capture itself
        // instead of returning early and leaving the session without a live microphone.
        assertTrue(session.client.isSpeakActive.value)
        val beforeResume = session.socket.appendCount()

        session.client.startSpeak()

        assertTrue("an explicit start must reopen capture", session.rig.manager.isCapturing())
        val resumed = session.rig.awaitSource(1)
        resumed.feedSamples(4)
        session.socket.awaitAppend(after = beforeResume)
        awaitUntil("the chip to return to Active") {
            session.client.micHealthState.value == MicHealthState.Active
        }
        assertEquals(2, session.rig.factory.calls.get())

        // The explicit start superseded the pending resume, so the later gain must not open a third capture.
        session.client.onPlatformFocusChange(PlatformFocusChange.Gain)
        assertEquals("an explicit start clears the pending auto-resume", 2, session.rig.factory.calls.get())
        assertTrue(session.rig.manager.isCapturing())
        assertEquals(MicHealthState.Active, session.client.micHealthState.value)

        session.client.disconnect()
        session.rig.assertNoLeaks()
    }

    @Test
    fun disconnectingDuringASuspensionMeansGainNeverReopensTheMicrophone() {
        val session = open()
        session.rig.factory.sources.single().feedSamples(4)
        session.socket.awaitAppend(after = 0)

        session.client.onPlatformFocusChange(PlatformFocusChange.LossTransient)
        session.client.disconnect()

        session.client.onPlatformFocusChange(PlatformFocusChange.Gain)

        assertEquals("a disconnected session must not reopen the mic", 1, session.rig.factory.calls.get())
        assertFalse(session.rig.manager.isCapturing())
        assertFalse(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Idle, session.client.micHealthState.value)
        assertTrue("the socket was closed by the disconnect", session.socket.closes.isNotEmpty())
        session.rig.assertNoLeaks()
    }

    @Test
    fun permanentLossStopsEverythingAbandonsFocusAndNeverResumes() {
        val session = open()
        session.rig.factory.sources.single().feedSamples(4)
        session.socket.awaitAppend(after = 0)

        session.client.onPlatformFocusChange(PlatformFocusChange.Loss)

        assertFalse("a permanent loss ends speaking", session.client.isSpeakActive.value)
        assertFalse(session.rig.manager.isCapturing())
        assertEquals(MicHealthState.FocusLost, session.client.micHealthState.value)
        assertEquals(listOf("request", "abandon"), session.focus.calls)
        assertTrue(session.client.status.value.startsWith("Audio focus taken"))

        // A later gain only clears the chip: the mic stays off until the user taps Unmute.
        session.client.onPlatformFocusChange(PlatformFocusChange.Gain)
        assertEquals(1, session.rig.factory.calls.get())
        assertFalse(session.rig.manager.isCapturing())
        assertFalse(session.client.isSpeakActive.value)
        assertEquals(MicHealthState.Muted, session.client.micHealthState.value)
        session.rig.assertNoLeaks()
    }

    @Test
    fun aDuplicateLossCallbackFromThePlatformIsHandledOnce() {
        val session = open()
        session.rig.factory.sources.single().feedSamples(4)
        session.socket.awaitAppend(after = 0)

        // AndroidAudioFocus reports the callback and the client's own loss handler both run for
        // AUDIOFOCUS_LOSS; the second one must not abandon an already released request.
        session.client.onPlatformFocusChange(PlatformFocusChange.Loss)
        session.client.onAudioFocusLost()

        assertEquals(listOf("request", "abandon"), session.focus.calls)
        assertFalse(session.client.isSpeakActive.value)
        session.rig.assertNoLeaks()
    }

    @Test
    fun bargeInPlaybackIsCutWhenFocusGoesAway() {
        val rig = MicRig()
        this.rig = rig
        val engine = MultiTurnMicEngine(rig)
        val socket = RecordingSocket()
        val focus = RecordingFocus()
        val created = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            audioFocusPlatform = focus,
            debugApiKey = "",
            audio = engine,
        )
        client = created
        created.establishSocket { listener ->
            socketListener = listener
            socket
        }
        socketListener.onMessage(socket, """{"type":"session.updated"}""")
        rig.factory.sources.single().feedSamples(4)
        socket.awaitAppend(after = 0)

        socketListener.onMessage(socket, """{"type":"response.created"}""")
        socketListener.onMessage(socket, """{"type":"response.output_audio.delta","delta":"AQID"}""")
        assertEquals(listOf("AQID"), engine.played)

        created.onPlatformFocusChange(PlatformFocusChange.LossTransient)

        assertFalse("playback must not survive a suspension", engine.isPlaybackActive())
        assertEquals("no further audio is queued for playback", listOf("AQID"), engine.played)
        assertEquals(MicHealthState.Suspended, created.micHealthState.value)
        rig.assertNoLeaks()
    }

    @Test
    fun aSessionUpdateDuringASuspensionDoesNotRetakeTheMicrophone() {
        val session = open()
        session.rig.factory.sources.single().feedSamples(4)
        session.socket.awaitAppend(after = 0)

        session.client.onPlatformFocusChange(PlatformFocusChange.LossTransient)
        // The server re-configuring the session must not grab the mic back from the app that owns audio.
        session.listener.onMessage(session.socket, """{"type":"session.updated"}""")

        assertEquals(1, session.rig.factory.calls.get())
        assertFalse(session.rig.manager.isCapturing())
        assertEquals(MicHealthState.Suspended, session.client.micHealthState.value)

        session.client.onPlatformFocusChange(PlatformFocusChange.Gain)
        val resumed = session.rig.awaitSource(1)
        resumed.feedSamples(4)
        assertTrue(session.rig.manager.isCapturing())
        session.client.disconnect()
        session.rig.assertNoLeaks()
    }

    private lateinit var socketListener: WebSocketListener

    private class Session(
        val rig: MicRig,
        val client: VoiceApiClient,
        val socket: RecordingSocket,
        val focus: RecordingFocus,
        val listener: WebSocketListener,
    )

    private fun open(): Session {
        val rig = MicRig()
        this.rig = rig
        val socket = RecordingSocket()
        val focus = RecordingFocus()
        val created = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            audioFocusPlatform = focus,
            debugApiKey = "",
            audio = rig.manager,
        )
        client = created
        created.establishSocket { listener ->
            socketListener = listener
            socket
        }
        socketListener.onMessage(socket, """{"type":"session.updated"}""")
        return Session(rig, created, socket, focus, socketListener)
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

        fun awaitAppendCount(expected: Int) {
            awaitUntil("$expected PCM frames") { appendCount() >= expected }
        }
    }
}
