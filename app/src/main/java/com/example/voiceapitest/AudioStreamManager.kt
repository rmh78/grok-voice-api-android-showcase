package com.example.voiceapitest

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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

    /** Invoked once the capture path gives up on the microphone and stops for good. */
    var onCaptureFailed: (() -> Unit)?
        get() = null
        set(_) {
        }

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

/**
 * A `read <= 0` from the microphone is retried with a bounded backoff before capture is given up.
 * Each attempt opens a fresh [MicSource]; the failed one is stopped, released and detached first so
 * neither a later [stopCapture] nor the next attempt can touch a released source.
 */
internal class AudioStreamManager internal constructor(
    private val voiceLog: VoiceSessionLogger = NoOpVoiceSessionLogger,
    private val silenceWatcher: (Int) -> RecordingSilenceWatcher = { RecordingSilenceWatcher.None },
    private val watchdog: MicWatchdog = ThreadMicWatchdog(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val micSourceFactory: () -> MicSource? = { AndroidMicSource.open() },
    private val sleeper: (Long) -> Boolean = ::interruptibleSleep,
    private val captureEffects: CaptureEffectSession = CaptureEffectSession(AndroidCaptureEffects.sources) { name, stage, error ->
        Log.w(LOG_TAG, captureEffectFailure(name, stage, error))
    },
    private val encodePcm: (FloatArray) -> String = ::float32ToPcm16Base64,
) : AudioEngine {
    private val pipeline = AudioPipelineState<MicSource, AudioTrack>()
    private val micDiagnostics = MicDiagnostics(emit = voiceLog::log)

    /** Set while the capture thread sits in a backoff sleep, so [stopCapture] can interrupt it. */
    @Volatile
    private var backoffThread: Thread? = null

    override var onPlaybackIdle: (() -> Unit)? = null

    override var onCaptureFailed: (() -> Unit)? = null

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
        val source = openMicSource()
        if (source == null) {
            pipeline.abortStartCapture(epoch)
            return 0
        }
        var published = false
        try {
            captureEffects.attach(epoch, source.audioSessionId)
            try {
                source.startRecording()
            } catch (error: IllegalStateException) {
                captureEffects.release(epoch)
                micDiagnostics.captureFailed(openInfo(source), error.javaClass.simpleName)
                releaseSource(source)
                pipeline.abortStartCapture(epoch)
                Log.w(LOG_TAG, "AudioRecord.start failed type=${error.javaClass.simpleName}")
                return 0
            }
            val thread = Thread({ captureLoop(epoch, source, onAudioData) }, "voice-capture")
            beginMicSession(source)
            published = pipeline.completeStartCapture(epoch, source, thread)
            if (!published) {
                endMicSession()
                captureEffects.release(epoch)
                stopAndRelease(source)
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
        // A restart parked in its backoff must abort now instead of opening a source after stop.
        backoffThread?.let { it.interrupt() }
        val source = stopping.device
        try {
            source?.stop()
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioRecord.stop failed type=${error.javaClass.simpleName}")
        }
        stopping.thread?.join()
        captureEffects.release(stopping.epoch)
        source?.release()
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

    /** True between [stopCapture] claiming the capture and the loop releasing it; used by tests. */
    internal fun isCaptureStopping(): Boolean = pipeline.isCaptureStopping()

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

    private fun captureLoop(epoch: Int, initial: MicSource, onAudioData: (String) -> Unit) {
        var source = initial
        var restartsUsed = 0
        try {
            val floatBuffer = FloatArray(BUFFER_SIZE)
            val audioBuffer: MutableList<FloatArray> = mutableListOf()
            var totalSamples = 0
            val chunkSizeSamples = (SAMPLE_RATE * CHUNK_DURATION_MS) / 1000

            while (pipeline.captureOpen(epoch)) {
                val read = source.read(floatBuffer, 0, BUFFER_SIZE)
                val at = clock()
                if (read <= 0) {
                    // Claiming the device distinguishes an intentional stop, which wakes a blocked read
                    // with a negative code, from a source that died while capture is expected open.
                    val failed = pipeline.claimCaptureDevice(epoch) ?: break
                    recordMicReadError(read)
                    when (val outcome = restartCapture(epoch, failed, read, restartsUsed)) {
                        is CaptureRestart.Recovered -> {
                            source = outcome.source
                            restartsUsed = outcome.attempts
                            continue
                        }
                        CaptureRestart.Aborted -> {
                            // A cancelled backoff without a stop means the source is still expected open:
                            // that is a dead microphone we could not replace, so escalate rather than
                            // silently leaving the session believing capture is alive.
                            if (pipeline.captureOpen(epoch)) escalateCaptureFailure(epoch)
                            return
                        }
                        CaptureRestart.Exhausted -> {
                            if (pipeline.captureOpen(epoch)) escalateCaptureFailure(epoch)
                            return
                        }
                    }
                }
                if (!pipeline.captureOpen(epoch)) break
                restartsUsed = 0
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

                    onAudioData(encodePcm(chunk))
                }
            }
        } finally {
            voiceLog.flushInput()
            val owned = pipeline.finishCaptureLoop(epoch)
            if (owned != null) {
                captureEffects.release(epoch)
                stopAndRelease(owned)
            }
            endMicSession()
            audioLevel.value = 0f
        }
    }

    /**
     * Bounded backoff restart of a capture whose source returned [code]. The failed source is fully
     * detached before the first sleep, so neither this restart nor a concurrent [stopCapture] can
     * touch it again. Returns the live replacement, or why recovery stopped.
     */
    private fun restartCapture(
        epoch: Int,
        failed: MicSource,
        code: Int,
        used: Int,
    ): CaptureRestart {
        detachFailedSource(epoch, failed)
        var attempts = used
        while (attempts < MAX_RESTART_ATTEMPTS) {
            if (!pipeline.captureOpen(epoch)) return CaptureRestart.Aborted
            val attempt = attempts + 1
            val delayMs = RESTART_DELAYS_MS[attempts]
            micDiagnostics.restart(
                attempt = attempt,
                maxAttempts = MAX_RESTART_ATTEMPTS,
                delayMs = delayMs,
                code = code,
                outcome = RESTART_SCHEDULED,
            )
            if (!awaitBackoff(delayMs) || !pipeline.captureOpen(epoch)) {
                micDiagnostics.restart(
                    attempt = attempt,
                    maxAttempts = MAX_RESTART_ATTEMPTS,
                    delayMs = delayMs,
                    code = code,
                    outcome = RESTART_ABORTED,
                )
                return CaptureRestart.Aborted
            }
            attempts = attempt
            val source = openMicSource()
            if (source == null) {
                micDiagnostics.restart(
                    attempt = attempt,
                    maxAttempts = MAX_RESTART_ATTEMPTS,
                    delayMs = delayMs,
                    code = code,
                    outcome = RESTART_EXHAUSTED,
                )
                return CaptureRestart.Exhausted
            }
            if (!startReplacement(epoch, source)) {
                micDiagnostics.restart(
                    attempt = attempt,
                    maxAttempts = MAX_RESTART_ATTEMPTS,
                    delayMs = delayMs,
                    code = code,
                    outcome = RESTART_FAILED,
                )
                releaseSource(source)
                continue
            }
            if (!pipeline.installCaptureDevice(epoch, source)) {
                captureEffects.release(epoch)
                stopSilenceWatcher()
                stopWatchdog()
                stopAndRelease(source)
                micDiagnostics.restart(
                    attempt = attempt,
                    maxAttempts = MAX_RESTART_ATTEMPTS,
                    delayMs = delayMs,
                    code = code,
                    outcome = RESTART_ABORTED,
                )
                return CaptureRestart.Aborted
            }
            resumeMicSession(source, attempt)
            micDiagnostics.restart(
                attempt = attempt,
                maxAttempts = MAX_RESTART_ATTEMPTS,
                delayMs = delayMs,
                code = code,
                outcome = RESTART_SUCCEEDED,
            )
            return CaptureRestart.Recovered(source, attempt)
        }
        micDiagnostics.restart(
            attempt = attempts,
            maxAttempts = MAX_RESTART_ATTEMPTS,
            delayMs = 0L,
            code = code,
            outcome = RESTART_EXHAUSTED,
        )
        return CaptureRestart.Exhausted
    }

    /**
     * Sleeps the restart backoff on the capture thread. Both the production sleeper and the injected
     * one return false when the thread is interrupted, which is how [stopCapture] aborts a pending
     * restart instead of letting it open a source after the user stopped.
     */
    private fun awaitBackoff(delayMs: Long): Boolean {
        backoffThread = Thread.currentThread()
        try {
            return sleeper(delayMs)
        } finally {
            backoffThread = null
        }
    }

    /**
     * Retires the source that failed before any backoff sleeps, so neither this restart nor a
     * concurrent [stopCapture] can touch a released source again. Publishing `active=false` also lets
     * a successful restart clear the latched capture error on the mic chip.
     */
    private fun detachFailedSource(epoch: Int, failed: MicSource) {
        stopSilenceWatcher()
        stopWatchdog()
        captureEffects.release(epoch)
        stopAndRelease(failed)
        publishMicConditions(MicCaptureConditions(active = false, error = true))
    }

    private fun startReplacement(epoch: Int, source: MicSource): Boolean {
        captureEffects.attach(epoch, source.audioSessionId)
        return try {
            source.startRecording()
            true
        } catch (error: IllegalStateException) {
            captureEffects.release(epoch)
            Log.w(LOG_TAG, "AudioRecord.start failed type=${error.javaClass.simpleName}")
            false
        }
    }

    private fun escalateCaptureFailure(epoch: Int) {
        pipeline.finishCaptureLoop(epoch)
        synchronized(micLock) { micCloseReason = MIC_REASON_READ_ERROR }
        endMicSession()
        publishMicConditions(MicCaptureConditions(active = false, error = true))
        audioLevel.value = 0f
        Log.w(LOG_TAG, "Audio capture failed after $MAX_RESTART_ATTEMPTS restart attempts")
        onCaptureFailed?.invoke()
    }

    private fun recordMicReadError(code: Int) {
        synchronized(micLock) { micCloseReason = MIC_REASON_READ_ERROR }
        micDiagnostics.readError(code)
        Log.w(LOG_TAG, "AudioRecord.read failed code=$code name=${readErrorName(code)}")
        publishMicConditions(micConditions.value.copy(error = true))
    }

    private fun beginMicSession(source: MicSource) {
        synchronized(micLock) {
            micOpen = true
            micCloseReason = MIC_REASON_LOOP_EXIT
        }
        micDiagnostics.captureStarted(openInfo(source), atMs = clock())
        publishMicConditions(MicCaptureConditions(active = true))
        startSilenceWatcher(source.audioSessionId)
        startWatchdog()
    }

    /** Re-attaches diagnostics for a replacement source without restarting the capture session. */
    private fun resumeMicSession(source: MicSource, attempt: Int) {
        synchronized(micLock) { micCloseReason = MIC_REASON_LOOP_EXIT }
        micDiagnostics.reopened(openInfo(source), attempt = attempt, atMs = clock())
        publishMicConditions(MicCaptureConditions(active = true))
        startSilenceWatcher(source.audioSessionId)
        startWatchdog()
    }

    private fun endMicSession() {
        val reason = synchronized(micLock) {
            if (!micOpen) null else {
                micOpen = false
                micCloseReason
            }
        }
        // Always retire the per-session helpers: a stop that races a restart still has to leave no
        // watchdog or silence watcher behind, and both stop calls are idempotent.
        stopWatchdog()
        stopSilenceWatcher()
        if (reason == null) return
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

    private fun openMicSource(): MicSource? = try {
        micSourceFactory()
    } catch (denied: SecurityException) {
        Log.w(LOG_TAG, "RECORD_AUDIO is not granted", denied)
        null
    }

    private fun openInfo(source: MicSource): MicOpenInfo = source.openInfo.copy(
        effectsAvailable = captureEffects.availability(),
        effectsAttached = captureEffects.attachedNames(),
    )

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

    private fun stopAndRelease(source: MicSource) {
        try {
            source.stop()
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioRecord.stop failed type=${error.javaClass.simpleName}")
        }
        releaseSource(source)
    }

    private fun releaseSource(source: MicSource) {
        try {
            source.release()
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioRecord.release failed type=${error.javaClass.simpleName}")
        }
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

    private sealed interface CaptureRestart {
        class Recovered(val source: MicSource, val attempts: Int) : CaptureRestart

        data object Aborted : CaptureRestart

        data object Exhausted : CaptureRestart
    }

    companion object {
        private const val LOG_TAG = "AudioStreamManager"
        private const val CHUNK_DURATION_MS = 100
        private const val BUFFER_SIZE = 4096
        private const val MIC_REASON_STOP = "stop"
        private const val MIC_REASON_READ_ERROR = "read_error"
        private const val MIC_REASON_LOOP_EXIT = "loop_exit"
        const val SAMPLE_RATE = 24000

        /** Backoff between capture restarts; three attempts cover roughly 1.5 s of a dead source. */
        internal val RESTART_DELAYS_MS = longArrayOf(150L, 400L, 1_000L)
        internal const val MAX_RESTART_ATTEMPTS = 3

        private const val RESTART_SCHEDULED = "scheduled"
        private const val RESTART_SUCCEEDED = "succeeded"
        private const val RESTART_FAILED = "failed"
        private const val RESTART_EXHAUSTED = "exhausted"
        private const val RESTART_ABORTED = "aborted"

        /** Default backoff: interruptible so [stopCapture] can abort a pending restart instantly. */
        private fun interruptibleSleep(delayMs: Long): Boolean = try {
            Thread.sleep(delayMs)
            true
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}
