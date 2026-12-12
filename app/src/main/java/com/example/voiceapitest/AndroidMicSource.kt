package com.example.voiceapitest

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

/**
 * Real [MicSource] over `AudioRecord`. Opening is the only place that needs a permission check, so a
 * revoked `RECORD_AUDIO` grant surfaces as a `null` source from the factory.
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

    override fun startRecording() = record.startRecording()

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

        fun open(): MicSource? {
            val minBufferBytes = AudioRecord.getMinBufferSize(
                AudioStreamManager.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            )
            val bufferBytes = minBufferBytes * 2
            return try {
                val record = AudioRecord.Builder()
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
                AndroidMicSource(record, minBufferBytes, bufferBytes)
            } catch (denied: SecurityException) {
                Log.w(LOG_TAG, "RECORD_AUDIO is not granted", denied)
                null
            }
        }
    }
}
