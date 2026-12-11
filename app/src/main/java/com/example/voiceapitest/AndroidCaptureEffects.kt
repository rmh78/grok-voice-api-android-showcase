package com.example.voiceapitest

import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor

internal object AndroidCaptureEffects {
    val sources: List<CaptureEffectSource> = listOf(
        effect("AcousticEchoCanceler", AcousticEchoCanceler::isAvailable) { sessionId ->
            AcousticEchoCanceler.create(sessionId)
        },
        effect("NoiseSuppressor", NoiseSuppressor::isAvailable) { sessionId ->
            NoiseSuppressor.create(sessionId)
        },
        effect("AutomaticGainControl", AutomaticGainControl::isAvailable) { sessionId ->
            AutomaticGainControl.create(sessionId)
        },
    )

    private fun effect(
        name: String,
        available: () -> Boolean,
        create: (Int) -> AudioEffect?,
    ): CaptureEffectSource = object : CaptureEffectSource {
        override val name = name
        override fun isAvailable(): Boolean = available()
        override fun create(sessionId: Int): CaptureEffectHandle? =
            create(sessionId)?.let(::AndroidAudioEffect)
    }
}

private class AndroidAudioEffect(
    private val effect: AudioEffect,
) : CaptureEffectHandle {
    override fun enable() {
        val status = effect.setEnabled(true)
        if (status != AudioEffect.SUCCESS) {
            throw IllegalStateException("setEnabled status=$status")
        }
    }

    override fun release() {
        effect.release()
    }
}
