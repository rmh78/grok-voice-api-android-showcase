package com.example.voiceapitest

internal interface AudioFocusPlatform {
    fun request(): Boolean

    fun abandon()

    companion object {
        val Ignore: AudioFocusPlatform = object : AudioFocusPlatform {
            override fun request(): Boolean = true
            override fun abandon() = Unit
        }
    }
}

/** Observer for the structured `focus.change` NDJSON lines the coordinator itself owns. */
internal interface AudioFocusDiagnostics {
    fun focusRequested(granted: Boolean)

    fun focusAbandoned()

    companion object {
        val None: AudioFocusDiagnostics = object : AudioFocusDiagnostics {
            override fun focusRequested(granted: Boolean) = Unit
            override fun focusAbandoned() = Unit
        }
    }
}

internal enum class AudioFocusHold {
    Released,
    Held,
}

internal enum class AudioFocusSignal {
    SessionStarted,
    CaptureStarted,
    CaptureEnded,
    CaptureStopped,
    PlaybackStarted,
    PlaybackEnded,
    SessionEnded,
    FocusLost,
}

internal enum class PlatformFocusChange {
    Gain,
    Loss,
    LossTransient,
    Duck,
    Other,
}

internal enum class FocusLossEffect {
    StopAudio,
    None,
}

internal fun focusLossEffect(change: PlatformFocusChange): FocusLossEffect = when (change) {
    PlatformFocusChange.Loss,
    PlatformFocusChange.LossTransient,
    -> FocusLossEffect.StopAudio
    PlatformFocusChange.Gain,
    PlatformFocusChange.Duck,
    PlatformFocusChange.Other,
    -> FocusLossEffect.None
}

internal class AudioFocusCoordinator(
    private val platform: AudioFocusPlatform,
    private val microphoneActive: () -> Boolean = { false },
    private val playbackActive: () -> Boolean = { false },
    private val diagnostics: AudioFocusDiagnostics = AudioFocusDiagnostics.None,
) {
    private val lock = Object()
    private var hold = AudioFocusHold.Released
    private var generation = 0

    fun onSignal(signal: AudioFocusSignal) {
        synchronized(lock) {
            val otherAudioActive = when (signal) {
                AudioFocusSignal.PlaybackEnded -> microphoneActive()
                AudioFocusSignal.CaptureEnded -> playbackActive()
                else -> false
            }
            val (next, command) = decideAudioFocus(hold, signal, otherAudioActive)
            when (command) {
                AudioFocusCommand.Keep -> hold = next
                AudioFocusCommand.Abandon -> {
                    generation += 1
                    hold = AudioFocusHold.Released
                    platform.abandon()
                    diagnostics.focusAbandoned()
                }
                AudioFocusCommand.Request -> {
                    generation += 1
                    val requestedGeneration = generation
                    hold = AudioFocusHold.Held
                    val granted = platform.request()
                    if (generation == requestedGeneration) {
                        hold = if (granted) AudioFocusHold.Held else AudioFocusHold.Released
                    }
                    diagnostics.focusRequested(granted)
                }
            }
        }
    }
}

private enum class AudioFocusCommand {
    Request,
    Abandon,
    Keep,
}

private fun decideAudioFocus(
    hold: AudioFocusHold,
    signal: AudioFocusSignal,
    otherAudioActive: Boolean,
): Pair<AudioFocusHold, AudioFocusCommand> = when (signal) {
    AudioFocusSignal.SessionStarted,
    AudioFocusSignal.CaptureStarted,
    AudioFocusSignal.PlaybackStarted,
    -> if (hold == AudioFocusHold.Held) {
        AudioFocusHold.Held to AudioFocusCommand.Keep
    } else {
        AudioFocusHold.Held to AudioFocusCommand.Request
    }
    AudioFocusSignal.SessionEnded,
    AudioFocusSignal.FocusLost,
    -> if (hold == AudioFocusHold.Held) {
        AudioFocusHold.Released to AudioFocusCommand.Abandon
    } else {
        AudioFocusHold.Released to AudioFocusCommand.Keep
    }
    AudioFocusSignal.PlaybackEnded,
    AudioFocusSignal.CaptureEnded,
    AudioFocusSignal.CaptureStopped,
    -> if (otherAudioActive || hold == AudioFocusHold.Released) {
        hold to AudioFocusCommand.Keep
    } else {
        AudioFocusHold.Released to AudioFocusCommand.Abandon
    }
}
