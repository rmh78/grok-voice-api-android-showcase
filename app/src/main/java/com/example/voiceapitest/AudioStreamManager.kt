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

    /** Live capture health for the mic chip; capture-free engines leave the default idle flow. */
    val micConditions: StateFlow<MicCaptureConditions>
        get() = idleMicConditions

    fun setMicConditionListener(listener: ((MicCaptureConditions) -> Unit)?) = Unit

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

internal val idleMicConditions: StateFlow<MicCaptureConditions> =
    MutableStateFlow(MicCaptureConditions.Idle)

class AudioStreamManager internal constructor(
    private val voiceLog: VoiceSessionLogger = NoOpVoiceSessionLogger,
    private val silenceWatcher: (Int) -> RecordingSilenceWatcher = { RecordingSilenceWatcher.None },
    private val watchdog: MicWatchdog = ThreadMicWatchdog(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : AudioEngine {
    private val pipeline = AudioPipelineState<AudioRecord, AudioTrack>()
    private val captureEffects = CaptureEffectSession(AndroidCaptureEffects.sources) { name, stage, error ->
        Log.w(LOG_TAG, captureEffectFailure(name, stage, error))
    }
    private val micDiagnostics = MicDiagnostics(emit = voiceLog::log)

    override var onPlaybackIdle: (() -> Unit)? = null

    override val audioLevel: MutableStateFlow<Float> = MutableStateFlow(0f)

    private val mutableMicConditions = MutableStateFlow(MicCaptureConditions.Idle)

    override val micConditions: StateFlow<MicCaptureConditions> = mutableMicConditions

    private var micConditionListener: ((MicCaptureConditions) -> Unit)? = null

    override fun setMicConditionListener(listener: ((MicCaptureConditions) -> Unit)?) {
        micConditionListener = listener
        listener?.invoke(mutableMicConditions.value)
    }

    private val micLock = Any()
    private var micSilenceWatcher: RecordingSilenceWatcher = RecordingSilenceWatcher.None
    private var micWatchdogRunning = false
    private var micOpen = false
    private var micCloseReason = MIC_REASON_LOOP_EXIT
    private var notifyingIdle = false

    /** @return [SAMPLE_RATE] when capture is running, or 0 when RECORD_AUDIO is denied. */
    override fun startCapture(onAudioData: (String) -> Unit): Int {
        val epoch = pipeline.beginStartCapture() ?: return SAMPLE_RATE
        val built = buildRecord()
        if (built == null) {
            pipeline.abortStartCapture(epoch)
            return 0
        }
        val record = built.record
        var published = false
        try {
            captureEffects.attach(epoch, record.audioSessionId)
            try {
                record.startRecording()
            } catch (error: IllegalStateException) {
                captureEffects.release(epoch)
                micDiagnostics.captureFailed(openInfo(built), error.javaClass.simpleName)
                record.release()
                pipeline.abortStartCapture(epoch)
                Log.w(LOG_TAG, "AudioRecord.start failed type=${error.javaClass.simpleName}")
                return 0
            }
            val thread = Thread({ captureLoop(epoch, record, onAudioData) }, "voice-capture")
            beginMicSession(built)
            published = pipeline.completeStartCapture(epoch, record, thread)
            if (!published) {
                endMicSession()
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
        synchronized(micLock) { micCloseReason = MIC_REASON_STOP }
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
        endMicSession()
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
                val at = clock()
                if (read <= 0) {
                    recordMicReadError(read)
                    break
                }
                if (!pipeline.captureOpen(epoch)) break
                val data = floatBuffer.copyOf(read)

                var sum = 0.0
                for (s in data) sum += (s * s).toDouble()
                val rms = sqrt(sum / read)
                audioLevel.value = rms.toFloat()
                voiceLog.recordInput(data)
                micDiagnostics.chunk(data, at)?.let(::publishMicWatchEvent)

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
                endMicSession()
                audioLevel.value = 0f
            } else {
                endMicSession()
            }
        }
    }

    private fun recordMicReadError(code: Int) {
        synchronized(micLock) { micCloseReason = MIC_REASON_READ_ERROR }
        micDiagnostics.readError(code)
        Log.w(LOG_TAG, "AudioRecord.read failed code=$code name=${readErrorName(code)}")
        publishMicConditions(micConditions.value.copy(error = true))
    }

    private fun beginMicSession(built: BuiltRecord) {
        synchronized(micLock) {
            micOpen = true
            micCloseReason = MIC_REASON_LOOP_EXIT
        }
        micDiagnostics.captureStarted(openInfo(built), atMs = clock())
        publishMicConditions(MicCaptureConditions(active = true))
        startSilenceWatcher(built.record.audioSessionId)
        startWatchdog()
    }

    private fun endMicSession() {
        val reason = synchronized(micLock) {
            if (!micOpen) return
            micOpen = false
            micCloseReason
        }
        stopWatchdog()
        stopSilenceWatcher()
        micDiagnostics.captureStopped(reason, atMs = clock())
        publishMicConditions(MicCaptureConditions.Idle)
    }

    private fun startWatchdog() {
        synchronized(micLock) {
            if (micWatchdogRunning) return
            micWatchdogRunning = true
        }
        watchdog.start {
            micDiagnostics.tick(clock())?.let { stall ->
                Log.w(LOG_TAG, "AudioRecord stall gapMs=${stall.gapMs}")
            }
        }
    }

    private fun stopWatchdog() {
        val running = synchronized(micLock) {
            val was = micWatchdogRunning
            micWatchdogRunning = false
            was
        }
        if (running) watchdog.stop()
    }

    private fun startSilenceWatcher(sessionId: Int) {
        val watcher = silenceWatcher(sessionId)
        synchronized(micLock) { micSilenceWatcher = watcher }
        watcher.start { silenced ->
            if (!pipeline.isCapturing()) return@start
            micDiagnostics.silencedChanged(silenced, sessionId)
            publishMicConditions(micConditions.value.copy(silenced = silenced))
        }
    }

    private fun stopSilenceWatcher() {
        val watcher = synchronized(micLock) {
            val held = micSilenceWatcher
            micSilenceWatcher = RecordingSilenceWatcher.None
            held
        }
        watcher.stop()
    }

    private fun publishMicWatchEvent(event: MicWatchEvent) {
        if (event is MicWatchEvent.Silent) Log.w(LOG_TAG, "AudioRecord reports digital silence")
        val next = micConditions.value.apply(event) ?: return
        publishMicConditions(next)
    }

    private fun publishMicConditions(conditions: MicCaptureConditions) {
        if (mutableMicConditions.value == conditions) return
        mutableMicConditions.value = conditions
        micConditionListener?.invoke(conditions)
    }

    private fun openInfo(built: BuiltRecord): MicOpenInfo {
        val record = built.record
        val state = try {
            audioRecordStateName(record.state)
        } catch (_: IllegalStateException) {
            "UNKNOWN"
        }
        val recordingState = try {
            audioRecordingStateName(record.recordingState)
        } catch (_: IllegalStateException) {
            "UNKNOWN"
        }
        val sessionId = try {
            record.audioSessionId
        } catch (_: IllegalStateException) {
            0
        }
        return MicOpenInfo(
            sampleRate = SAMPLE_RATE,
            channels = "CHANNEL_IN_MONO",
            encoding = "ENCODING_PCM_FLOAT",
            bufferBytes = built.bufferBytes,
            minBufferBytes = built.minBufferBytes,
            audioSource = "VOICE_COMMUNICATION",
            sessionId = sessionId,
            state = state,
            recordingState = recordingState,
            effectsAvailable = captureEffects.availability(),
            effectsAttached = captureEffects.attachedNames(),
        )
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

    private fun buildRecord(): BuiltRecord? {
        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        val bufferBytes = minBufferSize * 2
        return try {
            val record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .build()
            BuiltRecord(record, minBufferSize, bufferBytes)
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

    private class BuiltRecord(
        val record: AudioRecord,
        val minBufferBytes: Int,
        val bufferBytes: Int,
    )

    companion object {
        private const val LOG_TAG = "AudioStreamManager"
        private const val CHUNK_DURATION_MS = 100
        private const val BUFFER_SIZE = 4096
        private const val MIC_REASON_STOP = "stop"
        private const val MIC_REASON_READ_ERROR = "read_error"
        private const val MIC_REASON_LOOP_EXIT = "loop_exit"
        const val SAMPLE_RATE = 24000
    }
}
