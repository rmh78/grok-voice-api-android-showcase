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

    /** A transient loss paused our audio; the request stays held so the system can grant it back. */
    FocusSuspended,

    FocusLost,
}

internal enum class PlatformFocusChange {
    Gain,
    Loss,
    LossTransient,
    Duck,
    Other,
}

/**
 * What a focus callback asks of the audio pipeline. [Suspend] keeps the focus request alive (the
 * system grants it back with `AUDIOFOCUS_GAIN`), while [StopAudio] means the request is gone for
 * good. `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK` arrives as [None] because this app does not duck: it
 * keeps capture and playback untouched instead of reducing a volume it never owned.
 */
internal enum class FocusLossEffect {
    StopAudio,
    Suspend,
    None,
}

internal fun focusLossEffect(change: PlatformFocusChange): FocusLossEffect = when (change) {
    PlatformFocusChange.Loss -> FocusLossEffect.StopAudio
    PlatformFocusChange.LossTransient -> FocusLossEffect.Suspend
    PlatformFocusChange.Gain,
    PlatformFocusChange.Duck,
    PlatformFocusChange.Other,
    -> FocusLossEffect.None
}

internal fun focusLossEffectName(effect: FocusLossEffect): String = when (effect) {
    FocusLossEffect.StopAudio -> "stop_audio"
    FocusLossEffect.Suspend -> "suspend"
    FocusLossEffect.None -> "none"
}

/**
 * Owns the single audio-focus request. A transient loss deliberately keeps the request held: a
 * request abandoned during `AUDIOFOCUS_LOSS_TRANSIENT` never receives the `AUDIOFOCUS_GAIN` that is
 * supposed to bring the microphone back, which is exactly how a notification leaves the mic dead.
 */
internal class AudioFocusCoordinator(
    private val platform: AudioFocusPlatform,
    private val microphoneActive: () -> Boolean = { false },
    private val playbackActive: () -> Boolean = { false },
    private val diagnostics: AudioFocusDiagnostics = AudioFocusDiagnostics.None,
) {
    private val lock = Object()
    private var hold = AudioFocusHold.Released
    private var suspended = false
    private var generation = 0

    fun onSignal(signal: AudioFocusSignal) {
        synchronized(lock) {
            val otherAudioActive = when (signal) {
                AudioFocusSignal.PlaybackEnded -> microphoneActive()
                AudioFocusSignal.CaptureEnded -> playbackActive()
                else -> false
            }
            val decision = decideAudioFocus(hold, suspended, signal, otherAudioActive)
            suspended = decision.suspended
            when (decision.command) {
                AudioFocusCommand.Keep -> hold = decision.hold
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

private class FocusDecision(
    val hold: AudioFocusHold,
    val suspended: Boolean,
    val command: AudioFocusCommand,
)

private fun decideAudioFocus(
    hold: AudioFocusHold,
    suspended: Boolean,
    signal: AudioFocusSignal,
    otherAudioActive: Boolean,
): FocusDecision = when (signal) {
    AudioFocusSignal.SessionStarted,
    AudioFocusSignal.CaptureStarted,
    AudioFocusSignal.PlaybackStarted,
    -> FocusDecision(
        hold = AudioFocusHold.Held,
        suspended = false,
        command = if (hold == AudioFocusHold.Held) {
            AudioFocusCommand.Keep
        } else {
            AudioFocusCommand.Request
        },
    )
    // Pausing for a notification or a call is not a reason to give the request back: only the
    // still-held request receives the AUDIOFOCUS_GAIN that reopens the microphone.
    AudioFocusSignal.FocusSuspended -> FocusDecision(
        hold = hold,
        suspended = true,
        command = AudioFocusCommand.Keep,
    )
    AudioFocusSignal.SessionEnded,
    AudioFocusSignal.FocusLost,
    -> if (hold == AudioFocusHold.Held) {
        FocusDecision(AudioFocusHold.Released, suspended = false, AudioFocusCommand.Abandon)
    } else {
        FocusDecision(AudioFocusHold.Released, suspended = false, AudioFocusCommand.Keep)
    }
    // Playback draining on its own during a suspension is expected: this app stops its own reply when
    // focus goes away, and that must not release the request whose AUDIOFOCUS_GAIN brings capture back.
    AudioFocusSignal.PlaybackEnded -> when {
        suspended -> FocusDecision(hold, suspended = true, AudioFocusCommand.Keep)
        otherAudioActive || hold == AudioFocusHold.Released ->
            FocusDecision(hold, suspended = false, AudioFocusCommand.Keep)
        else -> FocusDecision(AudioFocusHold.Released, suspended = false, AudioFocusCommand.Abandon)
    }
    // An explicit capture end (the user muting) or a dead capture means nothing is coming back, so the
    // request is released even in the middle of a suspension.
    AudioFocusSignal.CaptureEnded,
    AudioFocusSignal.CaptureStopped,
    -> if (otherAudioActive || hold == AudioFocusHold.Released) {
        FocusDecision(hold, suspended = false, AudioFocusCommand.Keep)
    } else {
        FocusDecision(AudioFocusHold.Released, suspended = false, AudioFocusCommand.Abandon)
    }
}
