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
 * Deterministic JVM tests for the two active watchdogs: a `read` that never returns is unblocked by
 * the stall watchdog and recovered through the bounded backoff, and a stream of digital zeros raises a
 * Silent hint that clears on the first non-zero frame. No real sleeps: the watchdog is ticked and the
 * clock is advanced by hand.
 */
class MicStallRecoveryTest {
    private var rig: MicRig? = null
    private var client: VoiceApiClient? = null

    @After
    fun tearDown() {
        client?.disconnect()
        rig?.manager?.stopCapture()
    }

    @Test
    fun aWedgedReadIsUnblockedByTheWatchdogAndRecoveredByARestart() {
        val watchdog = ManualMicWatchdog()
        var now = 0L
        val rig = MicRig(watchdog = watchdog, clock = { now })
        this.rig = rig
        rig.startCapture()
        val wedged = rig.factory.sources.single()
        wedged.feedSamples(1)
        rig.awaitInputChunks(1)

        // No further reads: the source blocks inside read() exactly like a wedged TinyALSA stream.
        now += 800
        assertTrue("the watchdog must be running", watchdog.tick())

        val replacement = rig.awaitSource(1)
        rig.awaitRestartOutcome("succeeded")
        replacement.feedSamples(4)
        rig.awaitInputChunks(2)

        assertEquals("the wedged source must be stopped once", 1, wedged.stopCount.get())
        assertEquals("and it must be released", 1, wedged.releaseCount.get())
        assertTrue("capture survives the stall", rig.manager.isCapturing())
        assertEquals(listOf(150L), rig.restartDelays())
        assertEquals(listOf("scheduled", "succeeded"), rig.restartOutcomes())
        val restarts = rig.log.ofKind("mic.restart")
        assertTrue("the restart must be tagged as a stall", restarts.all { rig.log.string(it, "reason") == "stall" })
        assertEquals("a stall is not a read error", 0, rig.log.ofKind("mic.read_error").size)

        val stall = rig.log.ofKind("mic.stall").single()
        assertEquals(800L, rig.log.long(stall, "gap_ms"))
        assertEquals("stop_source", rig.log.string(stall, "recovery"))

        assertNoLeaks(rig)
    }

    @Test
    fun theStallWatchdogNeverStopsASourceThatIsStillDelivering() {
        val watchdog = ManualMicWatchdog()
        var now = 0L
        val rig = MicRig(watchdog = watchdog, clock = { now })
        this.rig = rig
        rig.startCapture()
        val source = rig.factory.sources.single()

        // A chunk lands inside the stall window, so the passive tick must stay quiet and the source
        // must keep running.
        source.feedSamples(1)
        rig.awaitInputChunks(1)
        now += 200
        assertTrue(watchdog.tick())

        assertEquals(0, source.stopCount.get())
        assertEquals(0, rig.log.ofKind("mic.stall").size)
        assertTrue(rig.manager.isCapturing())
        assertNoLeaks(rig)
    }

    @Test
    fun repeatedStallsConsumeTheBoundedBudgetAndEscalate() {
        val watchdog = ManualMicWatchdog()
        var now = 0L
        val rig = MicRig(watchdog = watchdog, clock = { now })
        this.rig = rig
        rig.startCapture()
        val wedged = rig.factory.sources.single()
        wedged.feedSamples(1)
        rig.awaitInputChunks(1)
        // Every replacement returns a dead-object code, so each attempt burns one step of the ladder.
        rig.factory.onOpen = { it.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT) }

        now += 800
        assertTrue(watchdog.tick())

        awaitUntil("capture to be given up") { rig.captureFailures == 1 }

        assertEquals(listOf(150L, 400L, 1_000L), rig.restartDelays())
        assertEquals("exhausted", rig.restartOutcomes().last())
        assertFalse("a wedged mic that cannot be replaced must not stay active", rig.manager.isCapturing())
        assertTrue(rig.manager.micConditions.value.error)
        assertEquals("the watchdog is retired with the capture", false, watchdog.running)
        assertNoLeaks(rig)
    }

    @Test
    fun stoppingWhileTheWatchdogIsRecoveringLeavesNoZombieSourceOrWatcher() {
        val watchdog = ManualMicWatchdog()
        val sleeper = GatedSleeper(gateOpen = false)
        var now = 0L
        val rig = MicRig(sleeper = sleeper, watchdog = watchdog, clock = { now })
        this.rig = rig
        rig.startCapture()
        val wedged = rig.factory.sources.single()
        wedged.feedSamples(1)
        rig.awaitInputChunks(1)

        now += 800
        assertTrue(watchdog.tick())
        assertEquals("the restart must park in its backoff", 150L, sleeper.awaitEntered())

        rig.manager.stopCapture()

        assertEquals("aborted", rig.restartOutcomes().last())
        assertEquals("no replacement may be opened after stop", 1, rig.factory.calls.get())
        assertEquals(1, wedged.stopCount.get())
        assertTrue(wedged.released)
        assertFalse(rig.manager.isCapturing())
        assertFalse("the watchdog must be gone", watchdog.running)
        assertNoLeaks(rig)
    }

    @Test
    fun digitalZerosBecomeSilentThenClearOnTheFirstRealFrame() {
        val watchdog = ManualMicWatchdog()
        var now = 0L
        val rig = MicRig(watchdog = watchdog, clock = { now })
        this.rig = rig
        val client = connected(rig)
        client.startSpeak()
        assertEquals(MicHealthState.Active, client.micHealthState.value)
        val source = rig.factory.sources.single()

        // Five 500 ms steps of strictly zero PCM: the hint appears once the run passes 2 s.
        repeat(5) { step ->
            now = step * 500L
            source.feedSilence(1)
            rig.awaitInputChunks(step + 1)
        }
        // One sentinel frame of the same kind proves the fifth chunk was fully processed, not just read.
        now += 500
        source.feedSilence(1)
        rig.awaitInputChunks(6)

        assertEquals(MicHealthState.Silent, client.micHealthState.value)
        assertEquals("All-zero PCM - check the host/emulator mic", micStatusHint(client.micHealthState.value))
        val silent = rig.log.ofKind("mic.silent").filter { rig.log.bool(it, "silent") == true }
        assertEquals(1, silent.size)
        assertEquals(2_000L, rig.log.long(silent.single(), "silent_ms"))

        now += 500
        source.feedSamples(1)
        rig.awaitInputChunks(7)
        now += 500
        source.feedSamples(1)
        rig.awaitInputChunks(8)

        assertEquals("one non-zero frame clears the hint", MicHealthState.Active, client.micHealthState.value)
        assertEquals(
            listOf(true, false),
            rig.log.ofKind("mic.silent").map { rig.log.bool(it, "silent") },
        )
        assertNoLeaks(rig)
    }

    @Test
    fun quietButNonZeroRoomAudioNeverLooksSilent() {
        val watchdog = ManualMicWatchdog()
        var now = 0L
        val rig = MicRig(watchdog = watchdog, clock = { now })
        this.rig = rig
        val client = connected(rig)
        client.startSpeak()
        val source = rig.factory.sources.single()

        repeat(8) { step ->
            now = step * 500L
            source.feedSamples(1)
            rig.awaitInputChunks(step + 1)
        }
        // The sentinel frame guarantees every earlier chunk was processed by the capture watch.
        now += 500
        source.feedSamples(1)
        rig.awaitInputChunks(9)

        assertEquals(0, rig.log.ofKind("mic.silent").size)
        assertEquals(MicHealthState.Active, client.micHealthState.value)
        assertFalse(rig.manager.micConditions.value.silent)
        assertNoLeaks(rig)
    }

    @Test
    fun aStallDoesNotTurnTheChipSilent() {
        val watchdog = ManualMicWatchdog()
        var now = 0L
        val rig = MicRig(watchdog = watchdog, clock = { now })
        this.rig = rig
        val client = connected(rig)
        client.startSpeak()
        val source = rig.factory.sources.single()
        source.feedSamples(1)
        rig.awaitInputChunks(1)

        now += 800
        assertTrue(watchdog.tick())
        val replacement = rig.awaitSource(1)
        rig.awaitRestartOutcome("succeeded")
        replacement.feedSamples(2)
        rig.awaitInputChunks(3)

        assertEquals("a recovered stall must not leave a Silent chip", MicHealthState.Active, client.micHealthState.value)
        assertFalse(rig.manager.micConditions.value.silent)
        assertEquals(0, rig.log.ofKind("mic.silent").size)
        assertNoLeaks(rig)
    }

    @Test
    fun aFaultAfterAStallRecoveryIsReportedAsAReadErrorNotAStall() {
        val watchdog = ManualMicWatchdog()
        var now = 0L
        val rig = MicRig(watchdog = watchdog, clock = { now })
        this.rig = rig
        rig.startCapture()
        val wedged = rig.factory.sources.single()
        wedged.feedSamples(1)
        rig.awaitInputChunks(1)

        now += 800
        assertTrue(watchdog.tick())
        val replacement = rig.awaitSource(1)
        rig.awaitRestartOutcome("succeeded")
        replacement.feedSamples(2)
        rig.awaitInputChunks(3)

        replacement.feedError(ScriptedMicSource.ERROR_DEAD_OBJECT)
        val recovered = rig.awaitSource(2)
        awaitUntil("the second restart to succeed") {
            rig.restartOutcomes().count { it == "succeeded" } == 2
        }
        recovered.feedSamples(2)
        rig.awaitInputChunks(4)

        val reasons = rig.log.ofKind("mic.restart")
            .filter { rig.log.string(it, "outcome") == "scheduled" }
            .map { rig.log.string(it, "reason") }
        assertEquals("only the watchdog restart is a stall", listOf("stall", "read_error"), reasons)
        assertEquals(1, rig.log.ofKind("mic.read_error").size)
        assertNoLeaks(rig)
    }

    @Test
    fun stoppingRightAfterTheWatchdogUnblockedTheReadStopsNothingTwice() {
        val watchdog = ManualMicWatchdog()
        val sleeper = GatedSleeper(gateOpen = false)
        var now = 0L
        val rig = MicRig(sleeper = sleeper, watchdog = watchdog, clock = { now })
        this.rig = rig
        rig.startCapture()
        val wedged = rig.factory.sources.single()
        wedged.feedSamples(1)
        rig.awaitInputChunks(1)

        now += 800
        assertTrue(watchdog.tick())
        // The loop wakes from the unblocked read and parks in its backoff; stop wins the race there.
        assertEquals(150L, sleeper.awaitEntered())
        rig.manager.stopCapture()

        assertEquals("the wedged source must be stopped exactly once", 1, wedged.stopCount.get())
        assertEquals(1, wedged.releaseCount.get())
        assertEquals("no replacement may be opened", 1, rig.factory.calls.get())
        assertFalse(rig.manager.isCapturing())
        assertFalse(watchdog.running)
        assertNoLeaks(rig)
    }

    /** Stops the still-running capture before asserting the whole rig is quiescent. */
    private fun assertNoLeaks(rig: MicRig) {
        rig.manager.stopCapture()
        assertFalse(rig.manager.isCapturing())
        assertFalse("no watchdog may outlive the capture", (rig.watchdog as ManualMicWatchdog).running)
        rig.assertNoLeaks()
    }

    private lateinit var socketListener: WebSocketListener

    /** Connects a client to the rig's real capture path so the chip reflects actual capture conditions. */
    private fun connected(rig: MicRig): VoiceApiClient {
        val socket = ScriptedSocket()
        val created = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = rig.manager,
        )
        client = created
        created.establishSocket { listener ->
            socketListener = listener
            socket
        }
        socketListener.onMessage(socket, """{"type":"session.updated"}""")
        return created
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
