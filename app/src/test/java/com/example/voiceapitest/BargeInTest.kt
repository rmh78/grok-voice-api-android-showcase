package com.example.voiceapitest

import com.example.voiceapitest.protocol.ServerEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BargeInTest {
    @Test
    fun speechStartedFlushesQueuedPlaybackAndLeavesCaptureRunning() {
        val output = RecordingOutput()
        val state = AudioPipelineState<String, RecordingOutput>()
        val epoch = state.beginStartCapture()!!
        val worker = Thread {
            while (state.captureOpen(epoch)) {
                Thread.yield()
            }
        }
        assertTrue(state.completeStartCapture(epoch, "mic", worker))
        try {
            val start = state.enqueuePlayback(floatArrayOf(1f)) as PlaybackEnqueue.Start
            assertTrue(state.enqueuePlayback(floatArrayOf(2f)) is PlaybackEnqueue.Queued)
            assertTrue(state.installPlaybackDevice(start.epoch, output))

            val track = state.interruptPlayback()
            assertSame(output, track)
            flushPlaybackOutput(output)

            assertEquals(listOf("pause", "flush", "play"), output.calls)
            assertSame(output, state.playbackDevice(start.epoch))
            assertNull(state.pollPlayback(start.epoch))
            assertTrue(state.enqueuePlayback(floatArrayOf(3f)) is PlaybackEnqueue.Rejected)
            assertTrue(state.captureOpen(epoch))
            assertTrue(state.isCapturing())
        } finally {
            val stop = state.beginStopCapture()
            stop?.thread?.join(2_000)
            state.finishStopCapture(epoch)
        }

        val focus = RecordingFocus()
        val audio = GateAudio()
        val client = client(audio, focus)
        client.startSpeak()
        client.onServerEvent(ServerEvent.ResponseAudioDelta("queued"))
        client.onServerEvent(ServerEvent.SpeechStarted, 24)
        assertEquals("You are speaking", client.status.value)
        assertEquals(listOf("pause", "flush", "play"), audio.output.calls)
        assertTrue(client.isSpeakActive.value)
        assertTrue(audio.capturing)
        assertEquals(listOf("startCapture"), audio.calls)
        assertEquals(listOf("request"), focus.calls)
        assertNull(audio.pipeline.pollPlayback(audio.epoch))
    }

    @Test
    fun committedKeepsCaptureActive() {
        val focus = RecordingFocus()
        val audio = GateAudio()
        val client = client(audio, focus)
        client.startSpeak()
        client.onServerEvent(ServerEvent.InputAudioBufferCommitted, 18)

        assertTrue(client.isSpeakActive.value)
        assertTrue(audio.capturing)
        assertEquals("Ready to speak", client.status.value)
        assertEquals(listOf("startCapture"), audio.calls)
        assertEquals(listOf("request"), focus.calls)
    }

    @Test
    fun staleDeltasAfterBargeInDoNotPlayBeforeTheNextResponse() {
        val output = RecordingOutput()
        val state = AudioPipelineState<String, RecordingOutput>()
        val start = state.enqueuePlayback(floatArrayOf(1f)) as PlaybackEnqueue.Start
        assertTrue(state.installPlaybackDevice(start.epoch, output))
        val claimed = state.pollPlayback(start.epoch)!!
        state.interruptPlayback()
        assertTrue(state.isPlaybackStale(claimed.generation))

        val calls = mutableListOf<String>()
        writeUnlessStale(
            stale = { state.isPlaybackStale(claimed.generation) },
            write = { calls += "write" },
            flush = { calls += "flush" },
        )
        assertEquals(listOf("flush"), calls)
        assertNull(state.pollPlayback(start.epoch))

        state.openPlayback()
        assertTrue(state.enqueuePlayback(floatArrayOf(2f)) is PlaybackEnqueue.Queued)
        val fresh = state.pollPlayback(start.epoch)!!
        assertFalse(state.isPlaybackStale(fresh.generation))
        assertArrayEquals(floatArrayOf(2f), fresh.samples, 0f)

        var becameStale = false
        val raced = mutableListOf<String>()
        writeUnlessStale(
            stale = { becameStale },
            write = {
                raced += "write"
                becameStale = true
            },
            flush = { raced += "flush" },
        )
        assertEquals(listOf("write", "flush"), raced)

        val audio = GateAudio()
        val client = client(audio)
        client.onServerEvent(ServerEvent.ResponseAudioDelta("live"))
        client.onServerEvent(ServerEvent.SpeechStarted)
        client.onServerEvent(ServerEvent.ResponseAudioDelta("stale"))
        assertEquals(listOf("live"), audio.played)
        client.onServerEvent(ServerEvent.ResponseCreated)
        client.onServerEvent(ServerEvent.ResponseAudioDelta("fresh"))
        assertEquals(listOf("live", "fresh"), audio.played)
    }

    @Test
    fun managerDropsSamplesAfterInterruptUntilPlaybackOpens() {
        val manager = AudioStreamManager()
        manager.interruptPlayback()
        assertFalse(manager.playAudio("AQ=="))
        assertFalse(manager.isPlaybackActive())
        assertFalse(manager.acceptsPlayback())
        manager.openPlayback()
        assertTrue(manager.acceptsPlayback())
        manager.interruptPlayback()
        manager.stopPlayback()
        assertFalse(manager.acceptsPlayback())
    }

    @Test
    fun interruptFlushesTheTrackLeftAfterPlaybackIdles() {
        val output = RecordingOutput()
        val state = AudioPipelineState<String, RecordingOutput>()
        val start = state.enqueuePlayback(floatArrayOf(1f)) as PlaybackEnqueue.Start
        assertTrue(state.installPlaybackDevice(start.epoch, output))
        assertArrayEquals(floatArrayOf(1f), state.pollPlayback(start.epoch)?.samples, 0f)
        assertEquals(PlaybackStep.Idle, state.continuePlayback(start.epoch))

        val track = state.interruptPlayback()
        assertSame(output, track)
        flushPlaybackOutput(output)
        assertEquals(listOf("pause", "flush", "play"), output.calls)
        assertTrue(state.enqueuePlayback(floatArrayOf(2f)) is PlaybackEnqueue.Rejected)
    }

    @Test
    fun interruptDuringStopDoesNotHandBackTheTrackBeingReleased() {
        val state = AudioPipelineState<String, RecordingOutput>()
        val start = state.enqueuePlayback(floatArrayOf(1f)) as PlaybackEnqueue.Start
        val output = RecordingOutput()
        assertTrue(state.installPlaybackDevice(start.epoch, output))
        val stop = state.beginStopPlayback()
        assertNull(state.interruptPlayback())
        assertEquals(output, state.finishStopPlayback(stop!!.epoch))
        assertTrue(output.calls.isEmpty())
    }

    private fun client(
        audio: AudioEngine,
        focus: AudioFocusPlatform = AudioFocusPlatform.Ignore,
    ): VoiceApiClient = VoiceApiClient(
        handleToolCall = { _, _, _ -> },
        audioFocusPlatform = focus,
        debugApiKey = "",
        audio = audio,
    )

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

    private class GateAudio : AudioEngine {
        val output = RecordingOutput()
        val pipeline = AudioPipelineState<Unit, RecordingOutput>()
        val played = mutableListOf<String>()
        val calls = mutableListOf<String>()
        var capturing = false
        var epoch = -1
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

        override fun isPlaybackActive(): Boolean = pipeline.isPlaybackActive()

        override fun stopPlayback() {
            calls += "stopPlayback"
            pipeline.openPlayback()
        }

        override fun playAudio(base64Audio: String): Boolean {
            if (!pipeline.acceptsPlayback()) return false
            return when (val result = pipeline.enqueuePlayback(floatArrayOf(1f))) {
                is PlaybackEnqueue.Start -> {
                    epoch = result.epoch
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
}
