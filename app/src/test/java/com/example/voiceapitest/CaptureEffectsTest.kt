package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger

class CaptureEffectsTest {
    @Test
    fun attachEnablesAvailableEffectsOnTheRecordSession() {
        val echo = FakeHandle()
        val noise = FakeHandle()
        val gain = FakeHandle()
        val echoSource = FakeSource("AcousticEchoCanceler", handle = echo)
        val noiseSource = FakeSource("NoiseSuppressor", handle = noise)
        val gainSource = FakeSource("AutomaticGainControl", handle = gain)
        val session = session(echoSource, noiseSource, gainSource)

        session.attach(1, 42)

        assertEquals(42, echoSource.sessionId)
        assertEquals(42, noiseSource.sessionId)
        assertEquals(42, gainSource.sessionId)
        assertEquals(1, echo.enables)
        assertEquals(1, noise.enables)
        assertEquals(1, gain.enables)
        assertEquals(0, echo.releases)
    }

    @Test
    fun unavailableEffectsAndNullCreatesAreSkipped() {
        val skipped = FakeHandle()
        val missing = FakeSource("NoiseSuppressor", available = false, handle = skipped)
        val absent = FakeSource("AutomaticGainControl", handle = null)
        val kept = FakeHandle()
        val present = FakeSource("AcousticEchoCanceler", handle = kept)
        val session = session(missing, absent, present)

        session.attach(1, 7)

        assertEquals(0, missing.createCalls)
        assertEquals(1, absent.createCalls)
        assertEquals(0, skipped.enables)
        assertEquals(1, kept.enables)
        assertEquals(7, present.sessionId)
    }

    @Test
    fun oneEffectFailureDoesNotBlockTheOthers() {
        val logger = RecordingLogger()
        val brokenEnable = FakeHandle(
            enableError = IllegalStateException("enable"),
            releaseError = RuntimeException("release"),
        )
        val kept = FakeHandle()
        val session = CaptureEffectSession(
            listOf(
                FakeSource("AcousticEchoCanceler", availableError = IllegalArgumentException("avail")),
                FakeSource("NoiseSuppressor", createError = UnsupportedOperationException("create")),
                FakeSource("AutomaticGainControl", handle = brokenEnable),
                FakeSource("Kept", handle = kept),
            ),
            logger,
        )

        session.attach(1, 3)

        assertEquals(1, brokenEnable.enables)
        assertEquals(1, brokenEnable.releases)
        assertEquals(1, kept.enables)
        assertEquals(0, kept.releases)
        assertEquals(
            listOf(
                "AcousticEchoCanceler availability IllegalArgumentException",
                "NoiseSuppressor create UnsupportedOperationException",
                "AutomaticGainControl enable IllegalStateException",
                "AutomaticGainControl release RuntimeException",
            ),
            logger.events,
        )
    }

    @Test
    fun releaseDropsEveryEffectEvenWhenOneReleaseThrows() {
        val logger = RecordingLogger()
        val first = FakeHandle(releaseError = IllegalStateException("dead"))
        val second = FakeHandle()
        val session = CaptureEffectSession(
            listOf(
                FakeSource("AcousticEchoCanceler", handle = first),
                FakeSource("NoiseSuppressor", handle = second),
            ),
            logger,
        )

        session.attach(4, 9)
        session.release(4)

        assertEquals(1, first.releases)
        assertEquals(1, second.releases)
        assertEquals(listOf("AcousticEchoCanceler release IllegalStateException"), logger.events)
    }

    @Test
    fun releaseIsIdempotentAndIgnoresAStaleEpoch() {
        val first = FakeHandle()
        val second = FakeHandle()
        val handles = ArrayDeque(listOf(first, second))
        val session = session(
            FakeSource("AcousticEchoCanceler") { handles.removeAt(0) },
        )

        session.attach(1, 5)
        session.release(1)
        session.release(1)
        session.attach(2, 5)
        session.release(1)
        session.release(2)
        session.release(2)

        assertEquals(1, first.releases)
        assertEquals(1, second.releases)
        assertEquals(1, first.enables)
        assertEquals(1, second.enables)
    }

    @Test
    fun aNewAttachReleasesEffectsThePreviousSessionStillHeld() {
        val first = FakeHandle()
        val second = FakeHandle()
        val handles = ArrayDeque(listOf(first, second))
        val session = session(
            FakeSource("NoiseSuppressor") { handles.removeAt(0) },
        )

        session.attach(1, 5)
        session.attach(2, 5)
        session.release(2)

        assertEquals(1, first.releases)
        assertEquals(1, second.releases)
    }

    @Test
    fun aStaleAttachReleasesOnlyTheEffectsItOpened() {
        val current = FakeHandle()
        val stale = FakeHandle()
        val handles = ArrayDeque(listOf(current, stale))
        val session = session(
            FakeSource("AcousticEchoCanceler") { handles.removeAt(0) },
        )

        session.attach(2, 5)
        session.attach(1, 5)
        session.release(1)

        assertEquals(0, current.releases)
        assertEquals(1, stale.releases)
        assertEquals(1, current.enables)
        session.release(2)
        assertEquals(1, current.releases)
    }

    @Test
    fun concurrentReleaseReleasesEachHandleOnce() {
        val handle = FakeHandle()
        val session = session(FakeSource("AutomaticGainControl", handle = handle))
        session.attach(1, 8)
        val barrier = CyclicBarrier(2)
        val threads = List(2) {
            Thread {
                barrier.await()
                session.release(1)
            }
        }
        threads.forEach { it.start() }
        threads.forEach { thread ->
            thread.join(2_000)
            assertFalse(thread.isAlive)
        }

        assertEquals(1, handle.releases)
    }

    @Test
    fun failureLogNamesTheEffectStageAndExceptionType() {
        val error = IllegalStateException("session 0")
        assertEquals(
            "AcousticEchoCanceler enable failed type=IllegalStateException",
            captureEffectFailure("AcousticEchoCanceler", "enable", error),
        )
    }

    @Test
    fun availabilityAndAttachedNamesDescribeTheLastAttach() {
        val kept = FakeHandle()
        val session = CaptureEffectSession(
            listOf(
                FakeSource("AcousticEchoCanceler", handle = kept),
                FakeSource("NoiseSuppressor", available = false, handle = FakeHandle()),
                FakeSource("AutomaticGainControl", availableError = IllegalArgumentException("avail")),
            ),
            RecordingLogger(),
        )

        session.attach(1, 11)

        assertEquals(
            mapOf(
                "AcousticEchoCanceler" to true,
                "NoiseSuppressor" to false,
                "AutomaticGainControl" to false,
            ),
            session.availability(),
        )
        assertEquals(listOf("AcousticEchoCanceler"), session.attachedNames())
    }

    private fun session(vararg sources: CaptureEffectSource): CaptureEffectSession =
        CaptureEffectSession(sources.toList(), RecordingLogger())

    private class RecordingLogger : CaptureEffectLogger {
        val events = mutableListOf<String>()

        override fun failed(name: String, stage: String, error: Exception) {
            events.add("$name $stage ${error.javaClass.simpleName}")
        }
    }

    private class FakeSource(
        override val name: String,
        private val available: Boolean = true,
        private val availableError: Exception? = null,
        private val createError: Exception? = null,
        private val handle: FakeHandle? = null,
        private val create: ((Int) -> CaptureEffectHandle?)? = null,
    ) : CaptureEffectSource {
        var createCalls = 0
            private set
        var sessionId = -1
            private set

        override fun isAvailable(): Boolean {
            availableError?.let { throw it }
            return available
        }

        override fun create(sessionId: Int): CaptureEffectHandle? {
            createCalls += 1
            this.sessionId = sessionId
            createError?.let { throw it }
            create?.let { return it(sessionId) }
            return handle
        }
    }

    private class FakeHandle(
        private val enableError: Exception? = null,
        private val releaseError: Exception? = null,
    ) : CaptureEffectHandle {
        private val enableCount = AtomicInteger()
        private val releaseCount = AtomicInteger()

        val enables: Int
            get() = enableCount.get()

        val releases: Int
            get() = releaseCount.get()

        override fun enable() {
            enableCount.incrementAndGet()
            enableError?.let { throw it }
        }

        override fun release() {
            releaseCount.incrementAndGet()
            releaseError?.let { throw it }
        }
    }
}
