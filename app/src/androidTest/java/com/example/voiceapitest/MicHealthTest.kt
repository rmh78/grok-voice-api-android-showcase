package com.example.voiceapitest

import android.Manifest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sin

/**
 * Audio health on real hardware: the production [AudioStreamManager] with the real
 * [AndroidMicSource] and a real `AudioTrack`. No `XAI_API_KEY` and no network, so it runs on a fresh
 * emulator.
 *
 * These are the properties a wedged emulator or device breaks first:
 * - a stop/start cycle must leave no record, thread or watchdog behind, so repeated mute and unmute
 *   cannot exhaust the audio HAL;
 * - capture must keep delivering frames while playback runs, so full duplex does not starve the mic;
 * - half duplex must keep the single record open and audible across replies and a mute, dropping its
 *   audio instead of closing it, because on `voice37` every close and reopen is a fresh `pcm_prepare`
 *   that can fail for `isOut=0`.
 */
@RunWith(AndroidJUnit4::class)
class MicHealthTest {
    @get:Rule
    val grantRecordAudio: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val manager = AudioStreamManager()

    private val probe = CaptureProbe()

    @After
    fun tearDown() {
        manager.stopPlayback()
        manager.stopCapture()
    }

    @Test
    fun twentyRapidStopStartCyclesEachStartAndStopCleanly() {
        manager.onCaptureFailed = { probe.captureFailed = true }
        var delivered = 0

        repeat(CYCLES) { index ->
            val cycle = index + 1
            assertEquals(
                "cycle $cycle did not start (conditions=${manager.micConditions.value})",
                MicStartResult.Started(AudioStreamManager.SAMPLE_RATE),
                manager.startCapture(probe.onAudioData),
            )
            assertTrue("cycle $cycle does not report capture", manager.isCapturing())

            probe.awaitChunks(delivered + 1, "cycle $cycle to deliver PCM")
            delivered = probe.chunks()

            manager.stopCapture()
            assertFalse("cycle $cycle still reports capture after stop", manager.isCapturing())
        }

        assertFalse("capture was escalated as failed", probe.captureFailed)
        assertTrue("only $delivered of $CYCLES cycles delivered PCM", delivered >= CYCLES)
        assertEquals(
            "a ${CHUNK_MS}ms chunk is $CHUNK_SAMPLES samples at ${AudioStreamManager.SAMPLE_RATE} Hz",
            CHUNK_SAMPLES,
            probe.lastChunkSamples(),
        )
        awaitNoThreads("a capture thread to outlive the last stop", CAPTURE_THREAD_NAMES)
    }

    @Test
    fun captureKeepsDeliveringWhilePlaybackRuns() {
        manager.onCaptureFailed = { probe.captureFailed = true }
        assertEquals(
            MicStartResult.Started(AudioStreamManager.SAMPLE_RATE),
            manager.startCapture(probe.onAudioData),
        )
        probe.awaitChunks(1, "capture to start delivering PCM")

        manager.openPlayback()
        val tones = List(CHUNKS_PER_BURST) { tone(it) }

        repeat(BURSTS) { index ->
            val burst = index + 1
            val before = probe.chunks()
            tones.forEach { chunk ->
                assertTrue("burst $burst enqueue was rejected", manager.playAudio(chunk))
            }
            probe.awaitChunks(before + 1, "capture to keep flowing during burst $burst")
            assertTrue("burst $burst lost capture", manager.isCapturing())
        }

        assertTrue("capture stopped during playback", manager.isCapturing())
        manager.stopPlayback()
        awaitCondition("playback to drain") { !manager.isPlaybackActive() }

        val afterPlayback = probe.chunks()
        probe.awaitChunks(afterPlayback + 1, "capture to keep flowing after playback stopped")
        assertTrue("capture stopped after playback", manager.isCapturing())

        manager.stopCapture()
        assertFalse("capture still reports running after stop", manager.isCapturing())
        assertFalse("capture was escalated as failed", probe.captureFailed)
        awaitNoThreads("an audio thread to outlive cleanup", CAPTURE_THREAD_NAMES + PLAYBACK_THREAD_NAME)
    }

    @Test
    fun oneRecordStaysOpenAndAudibleAcrossGatedRepliesAndMute() {
        manager.halfDuplex = true
        manager.onCaptureFailed = { probe.captureFailed = true }
        val released = AtomicInteger()
        manager.onPlaybackReleased = { released.incrementAndGet() }

        assertEquals(
            MicStartResult.Started(AudioStreamManager.SAMPLE_RATE),
            manager.startCapture(probe.onAudioData),
        )
        probe.awaitChunks(1, "the single record to start delivering PCM")

        repeat(HALF_DUPLEX_CYCLES) { index ->
            val cycle = index + 1
            val before = released.get()
            manager.inputGated = true
            val gatedAt = probe.chunks()

            manager.openPlayback()
            List(CHUNKS_PER_BURST) { tone(it) }.forEach { chunk ->
                assertTrue("cycle $cycle enqueue was rejected", manager.playAudio(chunk))
            }
            manager.finishPlayback()
            awaitCondition("cycle $cycle playback to be released", CAPTURE_TIMEOUT_MS) {
                released.get() > before
            }

            assertTrue("cycle $cycle must keep the one record open", manager.isCapturing())
            assertEquals("cycle $cycle must send no PCM while gated", gatedAt, probe.chunks())

            manager.inputGated = false
            probe.awaitChunks(gatedAt + 1, "cycle $cycle to deliver PCM once the gate lifts")
        }

        manager.inputGated = true
        val mutedAt = probe.chunks()
        Thread.sleep(GATED_OBSERVE_MS)
        assertEquals("a muted user must send no PCM", mutedAt, probe.chunks())
        assertTrue("a mute must not close the record", manager.isCapturing())

        manager.inputGated = false
        probe.awaitChunks(mutedAt + 1, "PCM after unmute")

        assertTrue("the record must stay open for the session", manager.isCapturing())
        assertFalse("half-duplex capture was escalated as failed", probe.captureFailed)
        assertTrue("capture must stay audible after the replies", probe.nonZeroChunks() > 0)

        manager.stopCapture()
        assertFalse("capture still reports running after stop", manager.isCapturing())
        awaitNoThreads("an audio thread to outlive half duplex", CAPTURE_THREAD_NAMES + PLAYBACK_THREAD_NAME)
    }

    @Test
    fun twoChainedRepliesInOneSinkReleaseExactlyOnce() {
        manager.halfDuplex = true
        manager.onCaptureFailed = { probe.captureFailed = true }
        val released = AtomicInteger()
        manager.onPlaybackReleased = { released.incrementAndGet() }

        assertEquals(
            MicStartResult.Started(AudioStreamManager.SAMPLE_RATE),
            manager.startCapture(probe.onAudioData),
        )
        probe.awaitChunks(1, "the single record to start delivering PCM")

        // Reply #1's audio goes into the sink and its reply ends, so the sink starts draining.
        manager.inputGated = true
        manager.openPlayback()
        List(CHUNKS_PER_BURST) { tone(it) }.forEach { chunk ->
            assertTrue("reply #1 enqueue was rejected", manager.playAudio(chunk))
        }
        manager.finishPlayback()

        // Reply #2's audio arrives while reply #1 is still draining. The real engine queues it into the
        // same `AudioTrack`, which is why the merged drain happens at all.
        Thread.sleep(DRAIN_OVERLAP_MS)
        List(CHUNKS_PER_BURST) { tone(it) }.forEach { chunk ->
            assertTrue("reply #2 enqueue was rejected", manager.playAudio(chunk))
        }
        manager.finishPlayback()

        awaitCondition("the merged sink to drain", CAPTURE_TIMEOUT_MS) { released.get() > 0 }
        Thread.sleep(SETTLE_MS)

        assertEquals("one sink drains once, however many replies it held", 1, released.get())
        assertFalse("playback must not stay active", manager.isPlaybackActive())
        assertTrue("the record must stay open across both replies", manager.isCapturing())
        assertFalse("half-duplex capture was escalated as failed", probe.captureFailed)

        manager.inputGated = false
        val gatedAt = probe.chunks()
        probe.awaitChunks(gatedAt + 1, "PCM once the merged drain lifts the gate")

        manager.stopCapture()
        assertFalse("capture still reports running after stop", manager.isCapturing())
        awaitNoThreads("an audio thread to outlive the merged drain", CAPTURE_THREAD_NAMES + PLAYBACK_THREAD_NAME)
    }

    @Test
    fun theRealClientReturnsToListeningAfterAMergedDrain() {
        val audio = AudioStreamManager()
        val socket = DeviceSocket()
        val log = DeviceLog()
        val client = VoiceApiClient(handleToolCall = { _, _, _ -> }, debugApiKey = "", audio = audio, voiceLog = log)
        try {
            audio.onCaptureFailed = { fail("the record gave up during the merged drain") }
            client.establishSocket { listener -> socket.listener = listener; socket }
            socket.deliver("""{"type":"session.updated"}""")
            assertEquals("the greeting gates the microphone", MicHealthState.Paused, client.micHealthState.value)
            assertTrue(audio.inputGated)

            // Reply #1 plays and calls a tool, so the client asks for a follow-up reply.
            socket.deliver("""{"type":"response.created"}""")
            socket.deliver(audioDelta(tone(0)))
            socket.deliver(
                """{"type":"response.function_call_arguments.done","name":"navigate_to_screen",""" +
                    """"arguments":"{\"destination\":\"settings\"}","call_id":"call_1"}""",
            )
            socket.deliver("""{"type":"response.done"}""")
            client.sendToolCallResponse(com.example.voiceapitest.protocol.ToolResult("call_1", "ok"))

            // Reply #2's audio arrives while reply #1 is draining, so both share one `AudioTrack` and
            // leave it in one release. That single release is what must lift the gate.
            Thread.sleep(DRAIN_OVERLAP_MS)
            socket.deliver("""{"type":"response.created"}""")
            socket.deliver(audioDelta(tone(1)))
            socket.deliver("""{"type":"response.done"}""")

            awaitCondition("the merged drain to lift the gate", CAPTURE_TIMEOUT_MS) { !audio.inputGated }
            Thread.sleep(SETTLE_MS)

            assertTrue("the client must listen again", client.isSpeakActive.value)
            assertEquals("the chip must not stay paused", MicHealthState.Active, client.micHealthState.value)
            assertFalse(
                "the status must not stay on answering",
                client.status.value.contains("answering", ignoreCase = true),
            )
            assertTrue("the record must stay open", audio.isCapturing())
            assertEquals("one merged drain resumes the gate once", 1, log.count("duplex.resume"))
            assertEquals(
                "a merged drain is not a superseded release",
                0,
                log.reasons("duplex.hold").count { it == "superseded_release" },
            )
        } finally {
            client.disconnect()
            audio.stopPlayback()
            audio.stopCapture()
        }
        awaitNoThreads("an audio thread to outlive the merged drain", CAPTURE_THREAD_NAMES + PLAYBACK_THREAD_NAME)
    }

    /** Counts the `duplex.*` NDJSON lines, which is how a merged drain shows up on a real device. */
    private class DeviceLog : VoiceSessionLogger {
        private val lines = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Map<String, Any?>>>()

        override fun log(kind: String, fields: Map<String, Any?>) {
            lines += kind to fields
        }

        fun count(kind: String): Int = lines.count { it.first == kind }

        fun reasons(kind: String): List<String> =
            lines.filter { it.first == kind }.mapNotNull { it.second["reason"] as? String }
    }

    private fun audioDelta(base64: String): String =
        """{"type":"response.output_audio.delta","delta":"$base64"}"""

    /** Minimal socket so real server events can be replayed into the real client on the device. */
    private class DeviceSocket : okhttp3.WebSocket {
        lateinit var listener: okhttp3.WebSocketListener

        fun deliver(text: String) {
            listener.onMessage(this, text)
        }

        override fun request(): okhttp3.Request =
            okhttp3.Request.Builder().url("https://example.com/").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean = true

        override fun send(bytes: okio.ByteString): Boolean = true

        override fun close(code: Int, reason: String?): Boolean = true

        override fun cancel() = Unit
    }

    private fun tone(index: Int): String {
        val hertz = BASE_HZ + index * Hz_STEP
        val samples = FloatArray(CHUNK_SAMPLES) { sample ->
            val radians = 2.0 * Math.PI * hertz * sample / AudioStreamManager.SAMPLE_RATE
            (AMPLITUDE * sin(radians)).toFloat()
        }
        return float32ToPcm16Base64(samples)
    }

    private fun awaitNoThreads(why: String, names: Set<String>) =
        awaitCondition(why) { Thread.getAllStackTraces().keys.none { it.isAlive && it.name in names } }

    /** Counts the PCM chunks the capture loop really encoded, and the sample count of the last one. */
    private class CaptureProbe {
        private val count = AtomicInteger()
        private val audible = AtomicInteger()
        private val lastSamples = AtomicInteger()

        @Volatile
        var captureFailed = false

        val onAudioData: (String) -> Unit = { encoded ->
            val samples = base64Pcm16ToFloat32(encoded)
            lastSamples.set(samples.size)
            if (samples.any { it != 0f }) audible.incrementAndGet()
            count.incrementAndGet()
        }

        fun chunks(): Int = count.get()

        /** Chunks that carried audio rather than digital zeros. */
        fun nonZeroChunks(): Int = audible.get()

        fun lastChunkSamples(): Int = lastSamples.get()

        fun awaitChunks(target: Int, why: String, timeoutMs: Long = CAPTURE_TIMEOUT_MS) =
            awaitCondition(why, timeoutMs) { count.get() >= target }
    }

    private companion object {
        const val CYCLES = 20
        const val HALF_DUPLEX_CYCLES = 3
        const val GATED_OBSERVE_MS = 400L

        /** Long enough for reply #1's drain to be running when reply #2's audio arrives. */
        const val DRAIN_OVERLAP_MS = 150L

        /** Long enough for a stray second release to show up if one were emitted. */
        const val SETTLE_MS = 400L
        const val BURSTS = 3
        const val CHUNKS_PER_BURST = 4
        const val CHUNK_MS = 100
        const val CHUNK_SAMPLES = AudioStreamManager.SAMPLE_RATE * CHUNK_MS / 1000
        const val AMPLITUDE = 0.2
        const val BASE_HZ = 440.0
        const val Hz_STEP = 110.0
        const val PLAYBACK_THREAD_NAME = "voice-playback"
        val CAPTURE_THREAD_NAMES = setOf("voice-capture")
    }
}

private const val CAPTURE_TIMEOUT_MS = 10_000L
private const val THREAD_TIMEOUT_MS = 5_000L
private const val POLL_MS = 10L

/** Polls until [condition] holds, so no test waits a fixed sleep for an audio transition. */
private fun awaitCondition(why: String, timeoutMs: Long = THREAD_TIMEOUT_MS, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return
        Thread.sleep(POLL_MS)
    }
    fail("timed out waiting for $why")
}
