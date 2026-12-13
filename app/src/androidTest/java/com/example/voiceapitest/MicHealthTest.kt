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
 * - half duplex must keep the record closed until the sink has drained, stopped and been released,
 *   so the emulator's TinyALSA backend never has to serve `TinyalsaSink` and `TinyalsaSource` at once.
 *
 * The half-duplex case asserts the sequencing and that the record opens and delivers frames. It does
 * not assert that those frames are non-zero: on `voice37`, opening and closing records repeatedly
 * makes `pcm_prepare` fail for `isOut=0` even with no playback involved (measured, see the PR), so an
 * audibility assertion here would fail on the emulator rather than on the code under test.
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
    fun halfDuplexPlaybackThenCaptureCyclesWithoutStallingTheRecord() {
        manager.halfDuplex = true
        manager.onCaptureFailed = { probe.captureFailed = true }
        val released = AtomicInteger()
        manager.onPlaybackReleased = { released.incrementAndGet() }

        repeat(HALF_DUPLEX_CYCLES) { index ->
            val cycle = index + 1
            val before = released.get()
            manager.openPlayback()
            val tones = List(CHUNKS_PER_BURST) { tone(it) }
            tones.forEach { chunk ->
                assertTrue("cycle $cycle enqueue was rejected", manager.playAudio(chunk))
            }
            manager.finishPlayback()

            // Capture may not open before this fires.
            awaitCondition("cycle $cycle playback to be released", CAPTURE_TIMEOUT_MS) {
                released.get() > before
            }
            assertFalse("cycle $cycle still reports playback", manager.isPlaybackActive())
            assertFalse("cycle $cycle must not capture while a sink is released", manager.isCapturing())

            val delivered = probe.chunks()
            assertEquals(
                "cycle $cycle could not open the microphone after playback",
                MicStartResult.Started(AudioStreamManager.SAMPLE_RATE),
                manager.startCapture(probe.onAudioData),
            )
            probe.awaitChunks(delivered + 1, "cycle $cycle to deliver PCM after playback")
            manager.stopCapture()
            assertFalse("cycle $cycle still reports capture", manager.isCapturing())
        }

        assertFalse("half-duplex capture was escalated as failed", probe.captureFailed)
        awaitNoThreads("an audio thread to outlive half duplex", CAPTURE_THREAD_NAMES + PLAYBACK_THREAD_NAME)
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
        private val lastSamples = AtomicInteger()

        @Volatile
        var captureFailed = false

        val onAudioData: (String) -> Unit = { encoded ->
            lastSamples.set(base64Pcm16ToFloat32(encoded).size)
            count.incrementAndGet()
        }

        fun chunks(): Int = count.get()

        fun lastChunkSamples(): Int = lastSamples.get()

        fun awaitChunks(target: Int, why: String, timeoutMs: Long = CAPTURE_TIMEOUT_MS) =
            awaitCondition(why, timeoutMs) { count.get() >= target }
    }

    private companion object {
        const val CYCLES = 20
        const val HALF_DUPLEX_CYCLES = 3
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
