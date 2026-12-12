package com.example.voiceapitest

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

/**
 * Real [MicSource] over `AudioRecord`. Opening is the only place that needs a permission check, so a
 * revoked `RECORD_AUDIO` grant surfaces as [MicFailure.PermissionDenied] while every other failure
 * (buffer sizing, unsupported format, uninitialised record) surfaces as [MicFailure.NotInitialized].
 */
internal class AndroidMicSource private constructor(
    private val record: AudioRecord,
    private val minBufferBytes: Int,
    private val bufferBytes: Int,
) : MicSource {
    override val audioSessionId: Int
        get() = try {
            record.audioSessionId
        } catch (_: IllegalStateException) {
            0
        }

    override val openInfo: MicOpenInfo
        get() = MicOpenInfo(
            sampleRate = AudioStreamManager.SAMPLE_RATE,
            channels = "CHANNEL_IN_MONO",
            encoding = "ENCODING_PCM_FLOAT",
            bufferBytes = bufferBytes,
            minBufferBytes = minBufferBytes,
            audioSource = "VOICE_COMMUNICATION",
            sessionId = audioSessionId,
            state = recordStateName(),
            recordingState = recordingStateName(),
            effectsAvailable = emptyMap(),
            effectsAttached = emptyList(),
        )

    /**
     * A record that accepts `startRecording` can still stay in `STOPPED` (audio server hiccup, the
     * emulator TinyALSA race), so the state is verified here and reported as an
     * [IllegalStateException], which [AudioStreamManager] already handles by releasing the source and
     * logging `mic.open` with `started = false`.
     */
    override fun startRecording() {
        record.startRecording()
        val state = record.recordingState
        if (!isRecordingState(state)) {
            throw IllegalStateException(
                "AudioRecord did not enter $RECORDSTATE_RECORDING (state=${audioRecordingStateName(state)})",
            )
        }
    }

    override fun read(buffer: FloatArray, offset: Int, size: Int): Int =
        record.read(buffer, offset, size, AudioRecord.READ_BLOCKING)

    override fun stop() = record.stop()

    override fun release() = record.release()

    private fun recordStateName(): String = try {
        audioRecordStateName(record.state)
    } catch (_: IllegalStateException) {
        UNKNOWN
    }

    private fun recordingStateName(): String = try {
        audioRecordingStateName(record.recordingState)
    } catch (_: IllegalStateException) {
        UNKNOWN
    }

    companion object {
        private const val LOG_TAG = "AndroidMicSource"
        private const val UNKNOWN = "UNKNOWN"
        private const val RECORDSTATE_RECORDING = "RECORDSTATE_RECORDING"

        /** A freshly built record is only usable in `STATE_INITIALIZED`; anything else is a leak. */
        internal fun isInitializedState(state: Int): Boolean = state == AudioRecord.STATE_INITIALIZED

        /** `startRecording` returning normally is not enough: the record must really be recording. */
        internal fun isRecordingState(recordingState: Int): Boolean =
            recordingState == AudioRecord.RECORDSTATE_RECORDING

        /** `getMinBufferSize` returns a negative `ERROR_*` code instead of throwing on some devices. */
        internal fun isUsableMinBuffer(minBufferBytes: Int): Boolean = minBufferBytes > 0

        /**
         * Builds a record with the validation a real device needs: a usable minimum buffer, a clean
         * permission denial, a distinguishable initialisation failure, and no leaked record.
         */
        fun open(): MicOpenResult {
            val minBufferBytes = try {
                AudioRecord.getMinBufferSize(
                    AudioStreamManager.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT,
                )
            } catch (denied: SecurityException) {
                return permissionDenied(denied)
            } catch (error: RuntimeException) {
                return notInitialized(error.javaClass.simpleName, error)
            }
            if (!isUsableMinBuffer(minBufferBytes)) {
                Log.w(LOG_TAG, "AudioRecord.getMinBufferSize returned $minBufferBytes")
                return MicOpenResult.Failed(MicFailure.NotInitialized)
            }
            val bufferBytes = minBufferBytes * 2
            val record = try {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(AudioStreamManager.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            } catch (denied: SecurityException) {
                return permissionDenied(denied)
            } catch (unsupported: UnsupportedOperationException) {
                return notInitialized(unsupported.javaClass.simpleName, unsupported)
            } catch (invalid: IllegalArgumentException) {
                return notInitialized(invalid.javaClass.simpleName, invalid)
            } catch (uninitialized: IllegalStateException) {
                return notInitialized(uninitialized.javaClass.simpleName, uninitialized)
            }
            if (!isInitializedState(record.state)) {
                val state = audioRecordStateName(record.state)
                Log.w(LOG_TAG, "AudioRecord state=$state after build")
                releaseQuietly(record)
                return MicOpenResult.Failed(MicFailure.NotInitialized)
            }
            return MicOpenResult.Opened(AndroidMicSource(record, minBufferBytes, bufferBytes))
        }

        private fun permissionDenied(error: SecurityException): MicOpenResult {
            Log.w(LOG_TAG, "RECORD_AUDIO is not granted", error)
            return MicOpenResult.Failed(MicFailure.PermissionDenied)
        }

        private fun notInitialized(reason: String, error: Exception): MicOpenResult {
            Log.w(LOG_TAG, "AudioRecord open failed type=$reason", error)
            return MicOpenResult.Failed(MicFailure.NotInitialized)
        }

        private fun releaseQuietly(record: AudioRecord) {
            try {
                record.release()
            } catch (_: IllegalStateException) {
            }
        }
    }
}
