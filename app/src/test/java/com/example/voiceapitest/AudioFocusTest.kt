package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioFocusTest {
    @Test
    fun sessionAndPlaybackRequestOnceUntilReleased() {
        val platform = RecordingFocus()
        val coordinator = AudioFocusCoordinator(platform)
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.PlaybackStarted)
        coordinator.onSignal(AudioFocusSignal.CaptureStarted)
        assertEquals(listOf("request"), platform.calls)
        coordinator.onSignal(AudioFocusSignal.SessionEnded)
        coordinator.onSignal(AudioFocusSignal.SessionEnded)
        assertEquals(listOf("request", "abandon"), platform.calls)
    }

    @Test
    fun deniedRequestIsAskedAgainOnTheNextAudioSignal() {
        val platform = RecordingFocus(grant = false)
        val coordinator = AudioFocusCoordinator(platform)
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.CaptureStarted)
        assertEquals(listOf("request", "request"), platform.calls)
        platform.grant = true
        coordinator.onSignal(AudioFocusSignal.PlaybackStarted)
        coordinator.onSignal(AudioFocusSignal.PlaybackStarted)
        assertEquals(listOf("request", "request", "request"), platform.calls)
    }

    @Test
    fun playbackEndKeepsFocusWhileTheMicrophoneIsActive() {
        var microphoneActive = true
        val platform = RecordingFocus()
        val coordinator = AudioFocusCoordinator(platform, microphoneActive = { microphoneActive })
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.PlaybackEnded)
        assertEquals(listOf("request"), platform.calls)
        microphoneActive = false
        coordinator.onSignal(AudioFocusSignal.PlaybackEnded)
        assertEquals(listOf("request", "abandon"), platform.calls)
    }

    @Test
    fun captureEndKeepsFocusWhilePlaybackIsActive() {
        var playbackActive = true
        val platform = RecordingFocus()
        val coordinator = AudioFocusCoordinator(
            platform,
            microphoneActive = { false },
            playbackActive = { playbackActive },
        )
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.CaptureEnded)
        assertEquals(listOf("request"), platform.calls)
        playbackActive = false
        coordinator.onSignal(AudioFocusSignal.CaptureEnded)
        assertEquals(listOf("request", "abandon"), platform.calls)
    }

    @Test
    fun sessionEndAbandonsFocusWhileTheMicrophoneIsActive() {
        val platform = RecordingFocus()
        val coordinator = AudioFocusCoordinator(platform, microphoneActive = { true })
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.SessionEnded)
        assertEquals(listOf("request", "abandon"), platform.calls)
    }

    @Test
    fun focusLostDuringRequestDoesNotLeaveFocusHeld() {
        lateinit var coordinator: AudioFocusCoordinator
        var loseFocus = true
        val platform = object : AudioFocusPlatform {
            val calls = mutableListOf<String>()
            override fun request(): Boolean {
                calls.add("request")
                if (loseFocus) {
                    loseFocus = false
                    coordinator.onSignal(AudioFocusSignal.FocusLost)
                }
                return true
            }

            override fun abandon() {
                calls.add("abandon")
            }
        }
        coordinator = AudioFocusCoordinator(platform)
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        assertEquals(listOf("request", "abandon"), platform.calls)
        coordinator.onSignal(AudioFocusSignal.PlaybackStarted)
        coordinator.onSignal(AudioFocusSignal.CaptureStarted)
        assertEquals(listOf("request", "abandon", "request"), platform.calls)
    }

    @Test
    fun transientLossSuspendsWithoutSurrenderingTheRequest() {
        val platform = RecordingFocus()
        val coordinator = AudioFocusCoordinator(platform)
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.FocusSuspended)
        assertEquals("a suspension must keep the request", listOf("request"), platform.calls)
        // A second suspension callback for the same event must not touch the request either.
        coordinator.onSignal(AudioFocusSignal.FocusSuspended)
        assertEquals(listOf("request"), platform.calls)
        coordinator.onSignal(AudioFocusSignal.SessionEnded)
        assertEquals(listOf("request", "abandon"), platform.calls)
    }

    @Test
    fun anExplicitCaptureEndDuringASuspensionReleasesTheRequest() {
        val platform = RecordingFocus()
        val coordinator = AudioFocusCoordinator(platform)
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.FocusSuspended)
        // This is the user muting mid-suspension: nothing will resume, so the request goes back.
        coordinator.onSignal(AudioFocusSignal.CaptureEnded)
        assertEquals(listOf("request", "abandon"), platform.calls)
    }

    @Test
    fun playbackDrainingDuringASuspensionKeepsTheHold() {
        val platform = RecordingFocus()
        val coordinator = AudioFocusCoordinator(platform, microphoneActive = { false })
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.FocusSuspended)
        coordinator.onSignal(AudioFocusSignal.PlaybackEnded)
        assertEquals(listOf("request"), platform.calls)
    }

    @Test
    fun permanentLossAbandonsTheRequest() {
        val platform = RecordingFocus()
        val coordinator = AudioFocusCoordinator(platform)
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.FocusLost)
        assertEquals(listOf("request", "abandon"), platform.calls)
        // A second loss callback for the same event must not abandon twice.
        coordinator.onSignal(AudioFocusSignal.FocusLost)
        assertEquals(listOf("request", "abandon"), platform.calls)
    }

    @Test
    fun focusEffectsDistinguishPermanentLossFromTransientAndDuck() {
        assertEquals(FocusLossEffect.StopAudio, focusLossEffect(PlatformFocusChange.Loss))
        assertEquals(FocusLossEffect.Suspend, focusLossEffect(PlatformFocusChange.LossTransient))
        assertEquals(FocusLossEffect.None, focusLossEffect(PlatformFocusChange.Duck))
        assertEquals(FocusLossEffect.None, focusLossEffect(PlatformFocusChange.Gain))
        assertEquals(FocusLossEffect.None, focusLossEffect(PlatformFocusChange.Other))
        assertEquals("stop_audio", focusLossEffectName(FocusLossEffect.StopAudio))
        assertEquals("suspend", focusLossEffectName(FocusLossEffect.Suspend))
        assertEquals("none", focusLossEffectName(FocusLossEffect.None))
    }

    private class RecordingFocus(var grant: Boolean = true) : AudioFocusPlatform {
        val calls = mutableListOf<String>()

        override fun request(): Boolean {
            calls.add("request")
            return grant
        }

        override fun abandon() {
            calls.add("abandon")
        }
    }
}
