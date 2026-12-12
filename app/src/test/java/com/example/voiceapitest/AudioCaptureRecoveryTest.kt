package com.example.voiceapitest

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM tests for the capture restart path: no Robolectric, no `AudioRecord`, no real
 * sleeps. Every fault is injected through [ScriptedMicSource] and every backoff is driven by hand.
 */
class AudioCaptureRecoveryTest {
    private var rig: MicRig? = null

    @After
    fun tearDown() {
        rig?.manager?.stopCapture()
    }

    @Test
    fun transientReadErrorRestartsWithExactBackoffAndKeepsStreaming() {
        val rig = rig()
        rig.startCapture()
        val first = rig.factory.sources.single()

        first.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        val replacement = rig.awaitSource(1)
        rig.awaitRestartOutcome("succeeded")
        replacement.feedSamples(3)

        rig.awaitDelivered(1)
        assertTrue("capture must stay active", rig.manager.isCapturing())
        assertEquals(listOf(150L), rig.restartDelays())
        assertEquals(listOf("scheduled", "succeeded"), rig.restartOutcomes())
        assertTrue("the failed source must be retired", first.released)
        assertEquals(1, first.stopCount.get())
        assertEquals(1, first.releaseCount.get())
    }

    @Test
    fun zeroAndInvalidOperationReadsAreTreatedAsFaultsAndTheLadderAdvances() {
        val rig = rig()
        rig.startCapture()

        rig.factory.sources.single().feedError(0)
        rig.awaitSource(1).feedError(ScriptedMicSource.ERROR_INVALID_OPERATION)

        awaitUntil("two successful restarts") {
            rig.restartOutcomes().count { it == "succeeded" } == 2
        }
        assertEquals(listOf(150L, 400L), rig.restartDelays())
        assertEquals(
            listOf(0, ScriptedMicSource.ERROR_INVALID_OPERATION),
            rig.log.ofKind("mic.read_error").map { rig.log.int(it, "code") },
        )
    }

    @Test
    fun micRestartLinesCarryEveryField() {
        val rig = rig()
        rig.startCapture()
        rig.factory.sources.single().feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        rig.awaitRestartOutcome("succeeded")

        val scheduled = rig.log.ofKind("mic.restart").first { rig.log.string(it, "outcome") == "scheduled" }
        assertEquals(1, rig.log.int(scheduled, "attempt"))
        assertEquals(AudioStreamManager.MAX_RESTART_ATTEMPTS, rig.log.int(scheduled, "max_attempts"))
        assertEquals(150L, rig.log.long(scheduled, "delay_ms"))
        assertEquals("read_error", rig.log.string(scheduled, "reason"))
        assertEquals(ScriptedMicSource.ERROR_DEAD_OBJECT, rig.log.int(scheduled, "code"))
        assertEquals("ERROR_DEAD_OBJECT", rig.log.string(scheduled, "name"))

        val readErrors = rig.log.ofKind("mic.read_error")
        assertEquals(1, readErrors.size)
        assertEquals(1, rig.log.int(readErrors.single(), "consecutive"))
    }

    @Test
    fun aRestartReattachesEffectsAndWatchersForTheNewSession() {
        val rig = rig()
        rig.startCapture()
        rig.factory.sources.single().feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        rig.awaitRestartOutcome("succeeded")

        assertTrue("every effect must have been attached twice", rig.effects.all { it.created.size >= 2 })
        assertTrue("only the replacement holds an effect", rig.effects.all { it.openCount == 1 })
        assertTrue(rig.factory.sources[0].released)
        assertTrue(rig.watchers.startedCount >= 2)
        assertEquals("the dead watcher must be stopped", 1, rig.watchers.created[0].stopCount.get())

        val reopened = rig.log.ofKind("mic.open").last()
        assertEquals("true", reopened.fields["reopened"].toString())
        assertEquals(1, rig.log.int(reopened, "attempt"))
    }

    @Test
    fun exhaustedRetriesEscalateAndReleaseEverything() {
        val factory = ScriptedMicFactory().apply {
            onOpen = { it.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT) }
        }
        val rig = MicRig(factory = factory)
        this.rig = rig

        rig.startCapture()
        awaitUntil("capture to fail") { rig.captureFailures == 1 }

        assertEquals(listOf(150L, 400L, 1_000L), rig.restartDelays())
        assertEquals("exhausted", rig.restartOutcomes().last())
        assertEquals(4, rig.log.ofKind("mic.read_error").size)
        assertEquals(4, rig.factory.sources.size)
        assertEquals(1, rig.captureFailures)

        val closes = rig.log.ofKind("mic.close")
        assertEquals(1, closes.size)
        assertEquals("read_error", rig.log.string(closes.single(), "reason"))

        val conditions = rig.manager.micConditions.value
        assertFalse(conditions.active)
        assertTrue(conditions.error)
        assertFalse(rig.manager.isCapturing())
        assertNoLeaks(rig)
    }

    @Test
    fun aReplacementThatCannotStartIsRetriedUntilTheBudgetRunsOut() {
        val factory = ScriptedMicFactory()
        val rig = MicRig(factory = factory)
        this.rig = rig
        rig.startCapture()

        factory.failStarts = true
        factory.sources.single().feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        awaitUntil("capture to fail") { rig.captureFailures == 1 }

        assertEquals(
            listOf("scheduled", "failed", "scheduled", "failed", "scheduled", "failed", "exhausted"),
            rig.restartOutcomes(),
        )
        assertNoLeaks(rig)
    }

    @Test
    fun aDeniedReplacementSourceExhaustsImmediately() {
        val rig = MicRig()
        this.rig = rig
        rig.startCapture()
        val first = rig.factory.sources.single()

        rig.factory.denyAccess = true
        first.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        awaitUntil("capture to fail") { rig.captureFailures == 1 }

        assertEquals("exhausted", rig.restartOutcomes().last())
        assertEquals("the denied replacement was attempted once", 2, rig.factory.calls.get())
        assertEquals(1, rig.factory.sources.size)
        assertNoLeaks(rig)
    }

    @Test
    fun stopCaptureDuringBackoffAbortsWithoutOpeningAZombieSource() {
        val sleeper = GatedSleeper(gateOpen = false)
        val rig = MicRig(sleeper = sleeper)
        this.rig = rig
        rig.startCapture()
        val first = rig.factory.sources.single()

        first.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        assertEquals(150L, sleeper.awaitEntered())

        rig.manager.stopCapture()

        assertEquals("aborted", rig.restartOutcomes().last())
        assertEquals("no replacement may be opened after stop", 1, rig.factory.calls.get())
        assertEquals(1, rig.factory.sources.size)
        assertTrue(first.released)
        assertFalse(rig.manager.isCapturing())
        assertNoLeaks(rig)
    }

    @Test
    fun stopCaptureAfterASuccessfulRestartStopsTheReplacementSource() {
        val rig = rig()
        rig.startCapture()
        val first = rig.factory.sources.single()
        first.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        val replacement = rig.awaitSource(1)
        rig.awaitRestartOutcome("succeeded")

        rig.manager.stopCapture()

        assertEquals("the dead source is stopped once by the restart", 1, first.stopCount.get())
        assertEquals("the live source is stopped by stopCapture", 1, replacement.stopCount.get())
        assertTrue(replacement.released)
        assertNoLeaks(rig)
    }

    @Test
    fun aHealthyChunkResetsTheRetryBudget() {
        val rig = rig()
        rig.startCapture()

        rig.factory.sources.single().feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        val recovered = rig.awaitSource(1)
        rig.awaitRestartOutcome("succeeded")

        // A real read resets the consecutive counter, so the next fault gets a fresh three attempts.
        recovered.feedSamples(3)
        rig.awaitDelivered(1)

        recovered.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        rig.awaitSource(2).feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        rig.awaitSource(3).feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        rig.awaitSource(4).feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)

        awaitUntil("capture to fail") { rig.captureFailures == 1 }
        assertEquals(listOf(150L, 150L, 400L, 1_000L), rig.restartDelays())
        assertNoLeaks(rig)
    }

    @Test
    fun startCaptureReportsAPermissionDenialWhenTheFactoryIsDenied() {
        val factory = ScriptedMicFactory().apply { denyAccess = true }
        val rig = MicRig(factory = factory)
        this.rig = rig

        assertEquals(
            MicStartResult.Failed(MicFailure.PermissionDenied),
            rig.start(),
        )
        assertFalse(rig.manager.isCapturing())
        assertEquals(0, factory.sources.size)
        assertNoLeaks(rig)
    }

    @Test
    fun startCaptureReportsAnInitialisationFailureWhenNoRecordCanBeBuilt() {
        val factory = ScriptedMicFactory().apply { openFailure = MicFailure.NotInitialized }
        val rig = MicRig(factory = factory)
        this.rig = rig

        assertEquals(MicStartResult.Failed(MicFailure.NotInitialized), rig.start())
        assertFalse(rig.manager.isCapturing())
        assertNoLeaks(rig)
    }

    @Test
    fun startCaptureReportsARefusedStartAndReleasesTheRecord() {
        val factory = ScriptedMicFactory().apply { failStarts = true }
        val rig = MicRig(factory = factory)
        this.rig = rig

        assertEquals(MicStartResult.Failed(MicFailure.StartFailed), rig.start())

        val source = factory.sources.single()
        assertEquals("a record that refused to start must be released", 1, source.releaseCount.get())
        assertEquals("a record that never recorded must not be stopped", 0, source.stopCount.get())
        assertEquals("startRecording was attempted once", 1, source.startAttempts.get())
        assertFalse(rig.manager.isCapturing())
        // mic.open is still logged with started=false so the failure is visible in the NDJSON stream.
        val failedOpen = rig.log.ofKind("mic.open").single()
        assertEquals("false", failedOpen.fields["started"].toString())
        assertNoLeaks(rig)
    }

    @Test
    fun twentyRapidStopStartCyclesWithFaultsLeakNothing() {
        val rig = rig()
        var delivered = 0
        repeat(20) { cycle ->
            rig.startCapture()
            val source = rig.factory.sources.last()
            source.feedSamples(3)
            awaitUntil("PCM in cycle $cycle") { rig.delivered.size > delivered }
            delivered = rig.delivered.size

            if (cycle % 2 == 0) {
                val faulted = rig.factory.sources.last()
                val known = rig.factory.sources.size
                faulted.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
                awaitUntil("replacement in cycle $cycle") { rig.factory.sources.size > known }
                rig.factory.sources.last().feedSamples(3)
                awaitUntil("PCM after recovery in cycle $cycle") { rig.delivered.size > delivered }
                delivered = rig.delivered.size
            }

            rig.manager.stopCapture()
            assertFalse("cycle $cycle must stop capture", rig.manager.isCapturing())
        }

        assertNoLeaks(rig)
        assertFalse(rig.manager.micConditions.value.error)
        assertEquals(
            "every scheduled restart must reach a terminal outcome",
            rig.log.outcomes("mic.restart", "outcome").count { it == "scheduled" },
            rig.log.outcomes("mic.restart", "outcome").count {
                it == "succeeded" || it == "failed" || it == "aborted"
            },
        )
    }

    private fun rig(): MicRig = MicRig().also { rig = it }

    /**
     * The rig asserts the invariants itself; this wrapper adds the capture-phase checks that matter
     * after the final stop.
     */
    private fun assertNoLeaks(rig: MicRig) {
        rig.assertNoLeaks()
        assertFalse(rig.manager.isCapturing())
        assertFalse(rig.manager.isCaptureStopping())
        assertFalse(rig.manager.micConditions.value.active)
        assertEquals(rig.factory.sources.size, rig.factory.sources.count { it.releaseCount.get() >= 1 })
    }
}
