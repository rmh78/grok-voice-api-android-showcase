package com.example.voiceapitest

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * Watches `AudioManager.AudioRecordingCallback.isClientSilenced` for our own capture session on
 * API 29+. The OS reports silencing when another client, a call, or the framework mutes our input,
 * which a plain `AudioRecord.read` of digital zeros cannot distinguish from a muted host mic.
 */
internal interface RecordingSilenceWatcher {
    fun start(onSilenced: (Boolean) -> Unit)

    fun stop()

    companion object {
        val None: RecordingSilenceWatcher = object : RecordingSilenceWatcher {
            override fun start(onSilenced: (Boolean) -> Unit) = Unit

            override fun stop() = Unit
        }
    }
}

internal fun recordingSilenceWatcher(
    context: Context,
    audioSessionId: Int,
): RecordingSilenceWatcher {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return RecordingSilenceWatcher.None
    if (audioSessionId == AudioManager.AUDIO_SESSION_ID_GENERATE) return RecordingSilenceWatcher.None
    return AndroidRecordingSilenceWatcher(context, audioSessionId)
}

@RequiresApi(Build.VERSION_CODES.Q)
private class AndroidRecordingSilenceWatcher(
    context: Context,
    private val audioSessionId: Int,
) : RecordingSilenceWatcher {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var registered = false
    private var lastSilenced = false

    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            var silenced: Boolean? = null
            for (config in configs) {
                if (config.clientAudioSessionId == audioSessionId) {
                    silenced = config.isClientSilenced
                }
            }
            val reported = silenced ?: return
            if (reported == lastSilenced) return
            lastSilenced = reported
            onSilenceChanged?.invoke(reported)
        }
    }

    private var onSilenceChanged: ((Boolean) -> Unit)? = null

    @SuppressLint("MissingPermission")
    override fun start(onSilenced: (Boolean) -> Unit) {
        stop()
        onSilenceChanged = onSilenced
        lastSilenced = false
        try {
            audioManager.registerAudioRecordingCallback(callback, handler)
            registered = true
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "registerAudioRecordingCallback failed type=${error.javaClass.simpleName}")
        }
    }

    override fun stop() {
        onSilenceChanged = null
        if (!registered) return
        registered = false
        try {
            audioManager.unregisterAudioRecordingCallback(callback)
        } catch (error: RuntimeException) {
            Log.w(LOG_TAG, "unregisterAudioRecordingCallback failed type=${error.javaClass.simpleName}")
        }
    }

    private companion object {
        const val LOG_TAG = "MicSilenceWatcher"
    }
}
