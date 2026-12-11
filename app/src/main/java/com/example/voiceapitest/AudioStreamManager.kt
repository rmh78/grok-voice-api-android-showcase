package com.example.voiceapitest

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

fun float32ToPcm16Base64(floatArray: FloatArray): String {
    val shortArray = ShortArray(floatArray.size)
    for (i in floatArray.indices) {
        val sample = (floatArray[i] * 32767f).coerceIn(-32768f, 32767f)
        shortArray[i] = sample.toInt().toShort()
    }
    val byteArray = ByteArray(shortArray.size * 2)
    ByteBuffer.wrap(byteArray).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shortArray)
    return Base64.encodeToString(byteArray, Base64.NO_WRAP)
}

fun base64Pcm16ToFloat32(base64: String): FloatArray {
    val byteArray = Base64.decode(base64, Base64.NO_WRAP)
    val shortBuffer = ByteBuffer.wrap(byteArray).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val shortArray = ShortArray(shortBuffer.remaining())
    shortBuffer.get(shortArray)
    val floatArray = FloatArray(shortArray.size)
    for (i in shortArray.indices) {
        floatArray[i] = shortArray[i] / 32768f
    }
    return floatArray
}

internal fun voiceCommunicationAttributes(): AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

internal interface AudioEngine {
    val audioLevel: StateFlow<Float>

    var onPlaybackIdle: (() -> Unit)?

    fun startCapture(onAudioData: (String) -> Unit): Int

    fun stopCapture()

    fun isCapturing(): Boolean

    fun isPlaybackActive(): Boolean

    fun stopPlayback()

    fun playAudio(base64Audio: String): Boolean

    fun interruptPlayback()

    fun openPlayback()

    fun playbackUnderrunCount(): Int = 0
}

class AudioStreamManager internal constructor(
    private val voiceLog: VoiceSessionLogger = NoOpVoiceSessionLogger,
) : AudioEngine {
    private val pipeline = AudioPipelineState<AudioRecord, AudioTrack>()
    private val captureEffects = CaptureEffectSession(AndroidCaptureEffects.sources) { name, stage, error ->
        Log.w(LOG_TAG, captureEffectFailure(name, stage, error))
    }

    override var onPlaybackIdle: (() -> Unit)? = null

    override val audioLevel: MutableStateFlow<Float> = MutableStateFlow(0f)

    private var notifyingIdle = false

    /** @return [SAMPLE_RATE] when capture is running, or 0 when RECORD_AUDIO is denied. */
    override fun startCapture(onAudioData: (String) -> Unit): Int {
        val epoch = pipeline.beginStartCapture() ?: return SAMPLE_RATE
        val record = buildRecord()
        if (record == null) {
            pipeline.abortStartCapture(epoch)
            return 0
        }
        var published = false
        try {
            captureEffects.attach(epoch, record.audioSessionId)
            try {
                record.startRecording()
            } catch (error: IllegalStateException) {
                captureEffects.release(epoch)
                record.release()
                pipeline.abortStartCapture(epoch)
                Log.w(LOG_TAG, "AudioRecord.start failed type=${error.javaClass.simpleName}")
                return 0
            }
            val thread = Thread({ captureLoop(epoch, record, onAudioData) }, "voice-capture")
            published = pipeline.completeStartCapture(epoch, record, thread)
            if (!published) {
                captureEffects.release(epoch)
                stopAndRelease(record)
                return 0
            }
            Log.d(LOG_TAG, "Audio capture started at $SAMPLE_RATE Hz")
            return SAMPLE_RATE
        } finally {
            if (!published) captureEffects.release(epoch)
        }
    }

    override fun stopCapture() {
        val stopping = pipeline.beginStopCapture() ?: return
        if (stopping.thread === Thread.currentThread()) return
        val record = stopping.device
        try {
            record?.stop()
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioRecord.stop failed type=${error.javaClass.simpleName}")
        }
        stopping.thread?.join()
        captureEffects.release(stopping.epoch)
        record?.release()
        pipeline.finishStopCapture(stopping.epoch)
        audioLevel.value = 0f
        Log.d(LOG_TAG, "Audio capture stopped")
    }

    override fun isCapturing(): Boolean = pipeline.isCapturing()

    override fun isPlaybackActive(): Boolean = pipeline.isPlaybackActive()

    override fun playbackUnderrunCount(): Int {
        val track = pipeline.currentPlaybackDevice() ?: return 0
        return try {
            track.underrunCount
        } catch (_: IllegalStateException) {
            0
        }
    }

    internal fun acceptsPlayback(): Boolean = pipeline.acceptsPlayback()

    override fun stopPlayback() {
        val stopping = pipeline.beginStopPlayback()
        if (stopping == null) {
            releaseTrack(pipeline.takeIdlePlaybackDevice())
            notifyIdle()
            return
        }
        if (stopping.thread === Thread.currentThread()) return
        stopping.thread?.join()
        releaseTrack(pipeline.finishStopPlayback(stopping.epoch))
        notifyIdle()
        Log.d(LOG_TAG, "Audio playback stopped")
    }

    override fun interruptPlayback() {
        val track = pipeline.interruptPlayback() ?: return
        flushTrack(track)
    }

    override fun openPlayback() {
        pipeline.openPlayback()
    }

    override fun playAudio(base64Audio: String): Boolean {
        if (!acceptsPlayback()) return false
        val floatData = base64Pcm16ToFloat32(base64Audio)
        return when (val result = pipeline.enqueuePlayback(floatData)) {
            is PlaybackEnqueue.Start -> {
                val thread = Thread({ playLoop(result.epoch) }, "voice-playback")
                pipeline.launchPlayback(result.epoch, thread)
            }
            PlaybackEnqueue.Queued -> true
            PlaybackEnqueue.Rejected -> false
        }
    }

    private fun captureLoop(epoch: Int, record: AudioRecord, onAudioData: (String) -> Unit) {
        try {
            val floatBuffer = FloatArray(BUFFER_SIZE)
            val audioBuffer: MutableList<FloatArray> = mutableListOf()
            var totalSamples = 0
            val chunkSizeSamples = (SAMPLE_RATE * CHUNK_DURATION_MS) / 1000

            while (pipeline.captureOpen(epoch)) {
                val read = record.read(floatBuffer, 0, BUFFER_SIZE, AudioRecord.READ_BLOCKING)
                if (read <= 0) break
                if (!pipeline.captureOpen(epoch)) break
                val data = floatBuffer.copyOf(read)

                var sum = 0.0
                for (s in data) sum += (s * s).toDouble()
                val rms = sqrt(sum / read)
                audioLevel.value = rms.toFloat()
                voiceLog.recordInput(data)

                audioBuffer.add(data)
                totalSamples += read

                while (totalSamples >= chunkSizeSamples) {
                    val chunk = FloatArray(chunkSizeSamples)
                    var offset = 0

                    while (offset < chunkSizeSamples && audioBuffer.isNotEmpty()) {
                        val buf = audioBuffer[0]
                        val needed = chunkSizeSamples - offset
                        val available = buf.size

                        if (available <= needed) {
                            System.arraycopy(buf, 0, chunk, offset, available)
                            offset += available
                            totalSamples -= available
                            audioBuffer.removeAt(0)
                        } else {
                            System.arraycopy(buf, 0, chunk, offset, needed)
                            audioBuffer[0] = buf.copyOfRange(needed, buf.size)
                            offset += needed
                            totalSamples -= needed
                        }
                    }

                    onAudioData(float32ToPcm16Base64(chunk))
                }
            }
        } finally {
            voiceLog.flushInput()
            val owned = pipeline.takeCaptureDeviceIfStopping(epoch)
            if (owned != null) {
                captureEffects.release(epoch)
                stopAndRelease(owned)
                pipeline.finishStopCapture(epoch)
                audioLevel.value = 0f
            }
        }
    }

    private fun playLoop(epoch: Int) {
        var outcome = PlaybackStep.Continue
        try {
            do {
                var failed = false
                while (true) {
                    val claimed = pipeline.pollPlayback(epoch) ?: break
                    val track = ensureTrack(epoch) ?: break
                    writeUnlessStale(
                        stale = { pipeline.isPlaybackStale(claimed.generation) },
                        write = {
                            try {
                                track.write(claimed.samples, 0, claimed.samples.size, AudioTrack.WRITE_BLOCKING)
                            } catch (error: IllegalStateException) {
                                Log.w(LOG_TAG, "AudioTrack.write failed type=${error.javaClass.simpleName}")
                                failed = true
                            }
                        },
                        flush = { flushTrack(track) },
                    )
                    if (failed) break
                }
                outcome = if (failed) PlaybackStep.Stopped else pipeline.continuePlayback(epoch)
            } while (outcome == PlaybackStep.Continue)
        } finally {
            if (outcome == PlaybackStep.Stopped) {
                releaseTrack(pipeline.finishStopPlayback(epoch) ?: pipeline.abandonPlayback(epoch))
            }
            if (outcome == PlaybackStep.Idle || outcome == PlaybackStep.Stopped) {
                notifyIdle()
            }
        }
    }

    private fun notifyIdle() {
        if (notifyingIdle) return
        notifyingIdle = true
        try {
            onPlaybackIdle?.invoke()
        } finally {
            notifyingIdle = false
        }
    }

    private fun ensureTrack(epoch: Int): AudioTrack? {
        pipeline.playbackDevice(epoch)?.let { existing ->
            if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                try {
                    existing.play()
                } catch (error: IllegalStateException) {
                    Log.w(LOG_TAG, "AudioTrack.play failed type=${error.javaClass.simpleName}")
                }
            }
            return existing
        }
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        val created = AudioTrack.Builder()
            .setAudioAttributes(voiceCommunicationAttributes())
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes(minBuffer * 2)
            .build()
        if (!pipeline.installPlaybackDevice(epoch, created)) {
            releaseTrack(created)
            return null
        }
        return try {
            created.play()
            created
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioTrack.play failed type=${error.javaClass.simpleName}")
            null
        }
    }

    private fun buildRecord(): AudioRecord? {
        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        return try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build()
                )
                .setBufferSizeInBytes(minBufferSize * 2)
                .build()
        } catch (denied: SecurityException) {
            Log.w(LOG_TAG, "RECORD_AUDIO is not granted", denied)
            null
        }
    }

    private fun stopAndRelease(record: AudioRecord) {
        try {
            record.stop()
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioRecord.stop failed type=${error.javaClass.simpleName}")
        }
        record.release()
    }

    private fun flushTrack(track: AudioTrack) {
        try {
            flushPlaybackOutput(TrackControls(track))
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioTrack.flush failed type=${error.javaClass.simpleName}")
        }
    }

    private fun releaseTrack(track: AudioTrack?) {
        if (track == null) return
        try {
            track.stop()
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioTrack.stop failed type=${error.javaClass.simpleName}")
        }
        track.release()
    }

    private class TrackControls(private val track: AudioTrack) : PlaybackOutput {
        override fun pause() = track.pause()

        override fun flush() = track.flush()

        override fun play() = track.play()
    }

    companion object {
        private const val LOG_TAG = "AudioStreamManager"
        private const val CHUNK_DURATION_MS = 100
        private const val BUFFER_SIZE = 4096
        const val SAMPLE_RATE = 24000
    }
}
