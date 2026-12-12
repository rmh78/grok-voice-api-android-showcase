package com.example.voiceapitest

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi

internal class AndroidAudioFocus(
    context: Context,
    private val onLoss: () -> Unit,
    private val onFocusChange: (PlatformFocusChange) -> Unit = {},
) : AudioFocusPlatform {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        val platformChange = platformChange(change)
        try {
            onFocusChange(platformChange)
        } catch (error: RuntimeException) {
            Log.e(LOG_TAG, "audio focus observer failed type=${error.javaClass.simpleName}")
        }
        // Only a permanent loss retires the request; a transient loss is handled by the observer,
        // which keeps the request so the system can hand it back with AUDIOFOCUS_GAIN.
        if (focusLossEffect(platformChange) != FocusLossEffect.StopAudio) return@OnAudioFocusChangeListener
        try {
            onLoss()
        } catch (error: RuntimeException) {
            Log.e(LOG_TAG, "audio focus loss handler failed type=${error.javaClass.simpleName}")
        }
    }
    private var oreoFocus: Any? = null
    private var legacyHeld = false
    private var requesting = false
    private var pendingLoss = false

    override fun request(): Boolean {
        if (isHeld()) return true
        requesting = true
        pendingLoss = false
        return try {
            val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                oreo().request()
            } else {
                requestLegacy()
            }
            if (!granted || pendingLoss || !isHeld()) {
                if (isHeld()) abandonHeld()
                false
            } else {
                true
            }
        } catch (error: RuntimeException) {
            Log.e(LOG_TAG, "requestAudioFocus failed type=${error.javaClass.simpleName}")
            false
        } finally {
            requesting = false
        }
    }

    override fun abandon() {
        if (!isHeld()) {
            if (requesting) pendingLoss = true
            return
        }
        abandonHeld()
    }

    private fun isHeld(): Boolean {
        if (legacyHeld) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return oreoHeld()
    }

    @SuppressLint("NewApi")
    private fun oreoHeld(): Boolean = (oreoFocus as? VoiceAudioFocusRequest)?.held == true

    private fun abandonHeld() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            oreo().abandon()
        }
        if (legacyHeld) {
            legacyHeld = false
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(listener)
        }
    }

    @SuppressLint("NewApi")
    private fun oreo(): VoiceAudioFocusRequest {
        val existing = oreoFocus as? VoiceAudioFocusRequest
        if (existing != null) return existing
        val created = VoiceAudioFocusRequest(audioManager, listener)
        oreoFocus = created
        return created
    }

    @Suppress("DEPRECATION")
    private fun requestLegacy(): Boolean {
        val granted = audioManager.requestAudioFocus(
            listener,
            AudioManager.STREAM_VOICE_CALL,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
        ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) legacyHeld = true
        return granted
    }

    companion object {
        private const val LOG_TAG = "AndroidAudioFocus"

        private fun platformChange(change: Int): PlatformFocusChange = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> PlatformFocusChange.Gain
            AudioManager.AUDIOFOCUS_LOSS -> PlatformFocusChange.Loss
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> PlatformFocusChange.LossTransient
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> PlatformFocusChange.Duck
            else -> PlatformFocusChange.Other
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
internal class VoiceAudioFocusRequest(
    private val audioManager: AudioManager,
    private val listener: AudioManager.OnAudioFocusChangeListener,
) {
    private var request: AudioFocusRequest? = null

    val held: Boolean
        get() = request != null

    fun request(): Boolean {
        if (request != null) return true
        val built = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(voiceCommunicationAttributes())
            .setOnAudioFocusChangeListener(listener)
            .build()
        if (audioManager.requestAudioFocus(built) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return false
        }
        request = built
        return true
    }

    fun abandon() {
        val current = request ?: return
        request = null
        audioManager.abandonAudioFocusRequest(current)
    }
}
