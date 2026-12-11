package com.example.voiceapitest

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AudioPipelineStateTest {
    @Test
    fun secondCaptureStartIsRejectedUntilTheFirstAborts() {
        val state = AudioPipelineState<String, String>()
        val epoch = state.beginStartCapture()
        assertEquals(null, state.beginStartCapture())
        state.abortStartCapture(epoch!!)
        assertTrue(state.beginStartCapture() != null)
    }

    @Test
    fun stopDuringStartCancelsPublishAndAllowsAnotherStart() {
        val state = AudioPipelineState<String, String>()
        val epoch = state.beginStartCapture()!!
        val stop = state.beginStopCapture()
        assertEquals(epoch, stop?.epoch)
        assertNull(stop?.device)
        assertFalse(state.completeStartCapture(epoch, "mic", Thread { }))
        state.finishStopCapture(epoch)
        assertFalse(state.isCapturing())
        assertTrue(state.beginStartCapture() != null)
    }

    @Test
    fun captureLoopObservesStopAndASecondStopWaits() {
        val state = AudioPipelineState<String, String>()
        val epoch = state.beginStartCapture()!!
        val worker = Thread {
            while (state.captureOpen(epoch)) {
                Thread.yield()
            }
        }
        assertTrue(state.completeStartCapture(epoch, "mic", worker))
        assertTrue(state.isCapturing())

        val first = state.beginStopCapture()
        assertEquals("mic", first?.device)
        assertSame(worker, first?.thread)
        assertFalse(state.captureOpen(epoch))
        first!!.thread!!.join(2_000)
        assertFalse(first.thread.isAlive)

        val waiterFinished = AtomicInteger(0)
        val waiter = Thread {
            assertNull(state.beginStopCapture())
            waiterFinished.incrementAndGet()
        }
        waiter.start()
        state.finishStopCapture(epoch)
        waiter.join(2_000)
        assertFalse(waiter.isAlive)
        assertEquals(1, waiterFinished.get())
        assertFalse(state.isCapturing())
    }

    @Test
    fun playbackPlaysQueuedChunksInOrderThenIdles() {
        val state = AudioPipelineState<String, String>()
        val start = state.enqueuePlayback(floatArrayOf(1f)) as PlaybackEnqueue.Start
        assertTrue(state.enqueuePlayback(floatArrayOf(2f)) is PlaybackEnqueue.Queued)
        assertTrue(state.installPlaybackDevice(start.epoch, "track"))

        val worker = Thread {
            val heard = mutableListOf<Float>()
            while (true) {
                val chunk = state.pollPlayback(start.epoch) ?: break
                heard.add(chunk.samples[0])
            }
            assertEquals(PlaybackStep.Idle, state.continuePlayback(start.epoch))
            assertEquals(listOf(1f, 2f), heard)
        }
        assertTrue(state.launchPlayback(start.epoch, worker))
        worker.join(2_000)
        assertFalse(worker.isAlive)
        assertEquals("track", state.takeIdlePlaybackDevice())
    }

    @Test
    fun stopClearsQueuedAudioAndRejectsChunksUntilFinished() {
        val state = AudioPipelineState<String, String>()
        val start = state.enqueuePlayback(floatArrayOf(1f)) as PlaybackEnqueue.Start
        assertTrue(state.enqueuePlayback(floatArrayOf(2f)) is PlaybackEnqueue.Queued)
        assertArrayEquals(floatArrayOf(1f), state.pollPlayback(start.epoch)?.samples, 0f)
        assertTrue(state.installPlaybackDevice(start.epoch, "track"))

        val stop = state.beginStopPlayback()
        assertEquals(start.epoch, stop?.epoch)
        assertTrue(state.enqueuePlayback(floatArrayOf(3f)) is PlaybackEnqueue.Rejected)
        assertNull(state.pollPlayback(start.epoch))
        assertFalse(state.launchPlayback(start.epoch, Thread { }))
        assertEquals("track", state.finishStopPlayback(start.epoch))

        val again = state.enqueuePlayback(floatArrayOf(4f))
        assertTrue(again is PlaybackEnqueue.Start)
    }

    @Test
    fun concurrentEnqueueAndStopDoesNotDeadlockOrThrow() {
        val state = AudioPipelineState<String, String>()
        val start = state.enqueuePlayback(floatArrayOf(1f)) as PlaybackEnqueue.Start
        val failures = AtomicInteger()
        val consumer = Thread {
            try {
                var step: PlaybackStep
                do {
                    while (state.pollPlayback(start.epoch) != null) {
                        Thread.yield()
                    }
                    step = state.continuePlayback(start.epoch)
                } while (step == PlaybackStep.Continue)
            } catch (error: Throwable) {
                failures.incrementAndGet()
            }
        }
        assertTrue(state.launchPlayback(start.epoch, consumer))
        val producers = List(4) {
            Thread {
                try {
                    repeat(40) { index ->
                        state.enqueuePlayback(floatArrayOf(index.toFloat()))
                    }
                } catch (error: Throwable) {
                    failures.incrementAndGet()
                }
            }
        }
        producers.forEach { it.start() }
        producers.forEach { thread ->
            thread.join(2_000)
            assertFalse(thread.isAlive)
        }
        val stop = state.beginStopPlayback()
        stop?.thread?.let { thread ->
            thread.join(2_000)
            assertFalse(thread.isAlive)
        }
        if (stop != null) {
            state.finishStopPlayback(stop.epoch)
        }
        consumer.join(2_000)
        assertFalse(consumer.isAlive)
        assertEquals(0, failures.get())
        assertTrue(state.enqueuePlayback(floatArrayOf(9f)) is PlaybackEnqueue.Start)
    }
}
