package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicHealthStateTest {
    @Test
    fun disconnectedMicrophoneIsIdle() {
        assertEquals(MicHealthState.Idle, monitor().state.value)
        assertEquals("Mic: Off", micStatusLabel(MicHealthState.Idle))
    }

    @Test
    fun everyStateHasAShortChipLabel() {
        assertEquals(
            listOf(
                "Mic: Off",
                "Mic: Active",
                "Mic: Muted",
                "Mic: Silent",
                "Mic: Silenced",
                "Mic: Suspended",
                "Mic: Paused",
                "Mic: Focus lost",
                "Mic: Error",
            ),
            MicHealthState.entries.map(::micStatusLabel),
        )
    }

    @Test
    fun onlyActionableStatesCarryAHint() {
        assertEquals("All-zero PCM - check the host/emulator mic", micStatusHint(MicHealthState.Silent))
        assertTrue(micStatusHint(MicHealthState.Suspended)!!.contains("resumes"))
        assertTrue(micStatusHint(MicHealthState.Paused)!!.contains("Grok speaks"))
        assertTrue(micStatusHint(MicHealthState.FocusLost)!!.contains("Another app"))
        assertTrue(micStatusHint(MicHealthState.Error)!!.contains("Unmute"))
        assertNull(micStatusHint(MicHealthState.Active))
        assertNull(micStatusHint(MicHealthState.Muted))
        assertNull(micStatusHint(MicHealthState.Idle))
    }

    @Test
    fun aConnectedSessionWithoutCaptureIsMuted() {
        val monitor = monitor()
        monitor.setConnected(true)
        assertEquals(MicHealthState.Muted, monitor.state.value)
        monitor.setConditions(MicCaptureConditions(active = true))
        assertEquals(MicHealthState.Active, monitor.state.value)
    }

    @Test
    fun muteWinsUntilItIsCleared() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true))
        monitor.setMuted(true)
        assertEquals(MicHealthState.Muted, monitor.state.value)
        monitor.setMuted(false)
        assertEquals(MicHealthState.Active, monitor.state.value)
    }

    @Test
    fun aMutedMicrophoneSuppressesTheSilenceWarning() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true))
        monitor.setMuted(true)
        monitor.setConditions(MicCaptureConditions(active = true, silent = true))
        assertEquals(MicHealthState.Muted, monitor.state.value)
        monitor.setMuted(false)
        assertEquals(MicHealthState.Silent, monitor.state.value)
    }

    @Test
    fun digitalSilenceRecoversOnceAudioReturns() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true, silent = true))
        assertEquals(MicHealthState.Silent, monitor.state.value)
        monitor.setConditions(MicCaptureConditions(active = true, silent = false))
        assertEquals(MicHealthState.Active, monitor.state.value)
    }

    @Test
    fun silencedOutranksDigitalSilence() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true, silent = true, silenced = true))
        assertEquals(MicHealthState.Silenced, monitor.state.value)
        monitor.setConditions(MicCaptureConditions(active = true, silent = true))
        assertEquals(MicHealthState.Silent, monitor.state.value)
    }

    @Test
    fun aSuspendedCaptureSaysItResumesWhileAnExplicitMuteStaysMuted() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = false))
        monitor.setSuspended(true)
        assertEquals(MicHealthState.Suspended, monitor.state.value)

        // Muting during a suspension is a user decision, so the mute switch wins.
        monitor.setMuted(true)
        assertEquals(MicHealthState.Muted, monitor.state.value)
        monitor.setMuted(false)

        monitor.setSuspended(false)
        monitor.setConditions(MicCaptureConditions(active = true))
        assertEquals(MicHealthState.Active, monitor.state.value)
    }

    @Test
    fun focusLossOutranksMuteAndSilence() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setMuted(true)
        monitor.setConditions(MicCaptureConditions(active = true, silent = true))
        monitor.setFocusLost(true)
        assertEquals(MicHealthState.FocusLost, monitor.state.value)
        monitor.setFocusLost(false)
        assertEquals(MicHealthState.Muted, monitor.state.value)
    }

    @Test
    fun captureErrorOutranksEverythingButDisconnect() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true))
        monitor.setFocusLost(true)
        monitor.markError()
        assertEquals(MicHealthState.Error, monitor.state.value)
        monitor.setConnected(false)
        assertEquals(MicHealthState.Idle, monitor.state.value)
    }

    @Test
    fun aCaptureErrorOutlivesTheStoppedCapture() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true, error = true))
        assertEquals(MicHealthState.Error, monitor.state.value)

        monitor.setConditions(MicCaptureConditions.Idle)
        assertEquals(MicHealthState.Error, monitor.state.value)

        monitor.setConditions(MicCaptureConditions(active = true))
        assertEquals(MicHealthState.Active, monitor.state.value)
    }

    @Test
    fun disconnectReturnsTheChipToIdleAndClearsEverything() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true, silent = true, error = true))
        monitor.setFocusLost(true)
        assertEquals(MicHealthState.Error, monitor.state.value)

        monitor.reset()

        assertEquals(MicHealthState.Idle, monitor.state.value)
        monitor.setConnected(true)
        assertEquals(MicHealthState.Muted, monitor.state.value)
    }

    @Test
    fun aRestartedCaptureClearsSilenceSilencedAndError() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(
            MicCaptureConditions(active = true, silent = true, silenced = true, error = true),
        )
        assertEquals(MicHealthState.Error, monitor.state.value)

        monitor.setConditions(MicCaptureConditions.Idle)
        assertEquals(MicHealthState.Error, monitor.state.value)

        monitor.setConditions(MicCaptureConditions(active = true))

        assertEquals(MicHealthState.Active, monitor.state.value)
    }

    @Test
    fun watchEventsMapOntoCaptureConditions() {
        val active = MicCaptureConditions(active = true)
        assertEquals(
            active.copy(silent = true),
            active.apply(MicWatchEvent.Silent(silentMs = 2_000L, chunks = 4)),
        )
        assertEquals(
            active.copy(silent = false),
            active.copy(silent = true).apply(MicWatchEvent.Audible(silentMs = 2_400L)),
        )
        assertEquals(
            active.copy(error = true),
            active.apply(MicWatchEvent.ReadError(code = -3, consecutive = 1)),
        )
        assertEquals(null, active.apply(MicWatchEvent.Stall(gapMs = 900L, chunks = 3)))
    }

    @Test
    fun aStallDoesNotChangeTheChipState() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true))
        val next = MicCaptureConditions(active = true).apply(
            MicWatchEvent.Stall(gapMs = 900L, chunks = 3),
        )
        assertEquals(null, next)
        assertEquals(MicHealthState.Active, monitor.state.value)
    }

    @Test
    fun aHalfDuplexPauseOutranksAnOpenRecord() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setConditions(MicCaptureConditions(active = true))
        assertEquals(MicHealthState.Active, monitor.state.value)

        // Half duplex keeps the record open for the session, so the pause has to win over `active`.
        monitor.setPaused(true)
        assertEquals(MicHealthState.Paused, monitor.state.value)
        monitor.setConditions(MicCaptureConditions(active = true))
        assertEquals("an open record must not clear the gate", MicHealthState.Paused, monitor.state.value)

        monitor.setPaused(false)
        assertEquals(MicHealthState.Active, monitor.state.value)
    }

    @Test
    fun aMuteDuringAPlaybackPauseKeepsShowingMuted() {
        val monitor = monitor()
        monitor.setConnected(true)
        monitor.setPaused(true)
        monitor.setMuted(true)

        assertEquals(MicHealthState.Muted, monitor.state.value)
    }

    @Test
    fun aPausedCaptureNeverReportsSilence() {
        val monitor = monitor()
        monitor.setConnected(true)
        // The record is open and delivering, but the gate drops its audio: that is not silence.
        monitor.setConditions(MicCaptureConditions(active = true, silent = true))
        monitor.setPaused(true)

        assertEquals(MicHealthState.Paused, monitor.state.value)
        assertFalse(micStatusHint(MicHealthState.Paused)!!.contains("All-zero"))
    }

    private fun monitor(): MicHealthMonitor = MicHealthMonitor()
}
