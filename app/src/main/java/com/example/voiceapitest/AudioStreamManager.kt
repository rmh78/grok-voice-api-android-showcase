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

    /**
     * Invoked once the sink has drained, stopped and released. Half duplex resumes capture from here
     * and nowhere earlier: the last `audio.delta` arrives long before its audio has been heard.
     */
    var onPlaybackReleased: (() -> Unit)?
        get() = null
        set(_) {
        }

    /**
     * Half duplex never lets capture and playback be open at the same time. Capture-free engines ignore
     * it; the default keeps every fake on full duplex.
     */
    var halfDuplex: Boolean
        get() = false
        set(_) {
        }

    /**
     * True while capture keeps running but its audio must not leave the app. Half duplex sets this for
     * the length of a reply and for a mute, so the record never has to be closed and reopened: on the
     * emulator every close and reopen is a fresh `pcm_prepare`, and that is where capture dies.
     */
    var inputGated: Boolean
        get() = false
        set(_) {
        }

    /** Invoked once the capture path gives up on the microphone and stops for good. */
    var onCaptureFailed: (() -> Unit)?
        get() = null
        set(_) {
        }

    /** Live capture health for the mic chip; capture-free engines leave the default idle flow. */
    val micConditions: StateFlow<MicCaptureConditions>
        get() = idleMicConditions

    fun setMicConditionListener(listener: ((MicCaptureConditions) -> Unit)?) = Unit

    /**
     * Starts capture. The result distinguishes a denied `RECORD_AUDIO` grant from a hardware or
     * initialisation failure, so the UI never blames the permission for an `AudioRecord` fault.
     */
    fun startCapture(onAudioData: (String) -> Unit): MicStartResult

    fun stopCapture()

    fun isCapturing(): Boolean

    fun isPlaybackActive(): Boolean

    fun stopPlayback()

    fun playAudio(base64Audio: String): Boolean

    fun interruptPlayback()

    fun openPlayback()

    /**
     * The reply is over, so the sink may drain once its queue empties. Half duplex uses this to stop
     * waiting for deltas that will never come; an engine without that wait ignores it.
     */
    fun finishPlayback() = Unit

    fun playbackUnderrunCount(): Int = 0
}

internal val idleMicConditions: StateFlow<MicCaptureConditions> =
    MutableStateFlow(MicCaptureConditions.Idle)

/**
 * A `read <= 0` from the microphone is retried with a bounded backoff before capture is given up.
 * Each attempt opens a fresh [MicSource]; the failed one is stopped, released and detached first so
 * neither a later [stopCapture] nor the next attempt can touch a released source.
 *
 * A `read` that never returns is a different fault: TinyALSA and the emulator's `virtio-snd` can block
 * forever without a code, which no backoff can reach. The stall watchdog therefore stops the wedged
 * source itself, which is what wakes the blocking read; the loop then sees a fault and takes the very
 * same bounded restart path.
 */
internal class AudioStreamManager internal constructor(
    private val voiceLog: VoiceSessionLogger = NoOpVoiceSessionLogger,
    private val silenceWatcher: (Int) -> RecordingSilenceWatcher = { RecordingSilenceWatcher.None },
    private val watchdog: MicWatchdog = ThreadMicWatchdog(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val micSourceFactory: () -> MicOpenResult = { AndroidMicSource.open() },
    private val sleeper: (Long) -> Boolean = ::interruptibleSleep,
    private val captureEffects: CaptureEffectSession = CaptureEffectSession(AndroidCaptureEffects.sources) { name, stage, error ->
        Log.w(LOG_TAG, captureEffectFailure(name, stage, error))
    },
    private val encodePcm: (FloatArray) -> String = ::float32ToPcm16Base64,
    micWatch: MicCaptureWatch = MicCaptureWatch(),
) : AudioEngine {
    private val pipeline = AudioPipelineState<MicSource, AudioTrack>()
    private val micDiagnostics = MicDiagnostics(emit = voiceLog::log, watch = micWatch)

    /** Set while the capture thread sits in a backoff sleep, so [stopCapture] can interrupt it. */
    @Volatile
    private var backoffThread: Thread? = null

    /**
     * The source the stall watchdog already stopped. Remembered by identity so the capture loop does
     * not stop (and log a second failure for) a source that is already down.
     */
    @Volatile
    private var stalledSource: MicSource? = null

    /**
     * Sources that have already been stopped. The stall watchdog, the capture loop and
     * [stopCapture] can race for the same `AudioRecord`, and a second `stop` on a released record is
     * an `IllegalStateException` in the log at best; this makes every stop exactly once. Cleared when
     * a capture session begins, so a long-lived app cannot accumulate dead records.
     */
    private val stoppedSources: MutableSet<MicSource> =
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    /** Stops [source] unless something already did, which is what makes the stop paths idempotent. */
    private fun stopOnce(source: MicSource) {
        val first = synchronized(stoppedSources) { stoppedSources.add(source) }
        if (!first) return
        try {
            source.stop()
        } catch (error: IllegalStateException) {
            Log.w(LOG_TAG, "AudioRecord.stop failed type=${error.javaClass.simpleName}")
        }
    }

    override var onPlaybackIdle: (() -> Unit)? = null

    override var onPlaybackReleased: (() -> Unit)? = null

    @Volatile
    override var halfDuplex: Boolean = false

    @Volatile
    override var inputGated: Boolean = false

    /** Whether the last chunk was dropped, so the gate is logged on each transition instead of per read. */
    @Volatile
    private var gateLogged = false

    @Volatile
    private var playbackFramesWritten = 0L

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
    private var notifyingReleased = false

    /** Starts capture, reporting why it failed so the UI never blames the permission by default. */
    override fun startCapture(onAudioData: (String) -> Unit): MicStartResult {
        val epoch = pipeline.beginStartCapture() ?: return MicStartResult.Started(SAMPLE_RATE)
        val source = when (val open = openMicSource()) {
            is MicOpenResult.Opened -> open.source
            is MicOpenResult.Failed -> {
                Log.w(LOG_TAG, "AudioRecord open failed reason=${open.reason}")
                pipeline.abortStartCapture(epoch)
                return MicStartResult.Failed(open.reason)
            }
        }
        var published = false
        try {
            captureEffects.attach(epoch, source.audioSessionId)
            try {
                source.startRecording()
            } catch (denied: SecurityException) {
                captureEffects.release(epoch)
                micDiagnostics.captureFailed(openInfo(source), denied.javaClass.simpleName)
                releaseSource(source)
                pipeline.abortStartCapture(epoch)
                Log.w(LOG_TAG, "RECORD_AUDIO is not granted", denied)
                return MicStartResult.Failed(MicFailure.PermissionDenied)
            } catch (error: IllegalStateException) {
                captureEffects.release(epoch)
                micDiagnostics.captureFailed(openInfo(source), error.javaClass.simpleName)
                releaseSource(source)
                pipeline.abortStartCapture(epoch)
                Log.w(LOG_TAG, "AudioRecord.start failed type=${error.javaClass.simpleName}")
                return MicStartResult.Failed(MicFailure.StartFailed)
            }
            val thread = Thread({ captureLoop(epoch, source, onAudioData) }, "voice-capture")
            beginMicSession(source)
            published = pipeline.completeStartCapture(epoch, source, thread)
            if (!published) {
                endMicSession()
                captureEffects.release(epoch)
                stopAndRelease(source)
                return MicStartResult.Failed(MicFailure.StartFailed)
            }
            Log.d(LOG_TAG, "Audio capture started at $SAMPLE_RATE Hz")
            return MicStartResult.Started(SAMPLE_RATE)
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
        stalledSource = null
        // [stopOnce] makes this safe even when the stall watchdog already stopped this exact record.
        source?.let(::stopOnce)
        stopping.thread?.join()
        captureEffects.release(stopping.epoch)
        source?.let(::releaseSource)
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

    override fun finishPlayback() {
        pipeline.requestPlaybackFinish()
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
                    val stalled = failed === stalledSource
                    stalledSource = null
                    when (val outcome = restartCapture(epoch, failed, read, restartsUsed, stalled)) {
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
                // Real data arrived after a watchdog stop that lost the race, so this source is healthy
                // again: a later fault on it is a genuine read error, not the stall already logged.
                stalledSource = null
                if (inputGated) {
                    // The record keeps running so the HAL never re-prepares it; only the audio is dropped.
                    // Nothing read while gated may reach the buffer either, or the assistant's own voice
                    // would be sent back once the gate lifts.
                    audioBuffer.clear()
                    totalSamples = 0
                    audioLevel.value = 0f
                    publishGate(gated = true, at = at)
                    continue
                }
                publishGate(gated = false, at = at)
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
     * Keeps the capture watch alive while the gate drops audio, and logs each transition once instead of
     * per read. The read still happened, so the stall clock has to move; the samples are not measured,
     * because a dropped chunk is not a silent microphone.
     */
    private fun publishGate(gated: Boolean, at: Long) {
        if (gated) micDiagnostics.gateTick(at)
        if (gateLogged == gated) return
        gateLogged = gated
        voiceLog.log("mic.gate", mapOf("gated" to gated))
        Log.d(LOG_TAG, "Audio capture gate gated=$gated")
    }

    /**
     * Bounded backoff restart of a capture whose source returned [code]. The failed source is fully
     * detached before the first sleep, so neither this restart nor a concurrent [stopCapture] can
     * touch it again. Returns the live replacement, or why recovery stopped.
     *
     * [stalled] marks a read the stall watchdog had to unblock: the `mic.stall` line is already
     * logged, so the restart is tagged with the `stall` reason instead of a second read error.
     */
    private fun restartCapture(
        epoch: Int,
        failed: MicSource,
        code: Int,
        used: Int,
        stalled: Boolean,
    ): CaptureRestart {
        val reason = if (stalled) RESTART_REASON_STALL else RESTART_REASON_READ_ERROR
        if (!stalled) recordMicReadError(code)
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
                reason = reason,
                outcome = RESTART_SCHEDULED,
            )
            if (!awaitBackoff(delayMs) || !pipeline.captureOpen(epoch)) {
                micDiagnostics.restart(
                    attempt = attempt,
                    maxAttempts = MAX_RESTART_ATTEMPTS,
                    delayMs = delayMs,
                    code = code,
                    reason = reason,
                    outcome = RESTART_ABORTED,
                )
                return CaptureRestart.Aborted
            }
            attempts = attempt
            val opened = openReplacement(epoch)
            if (opened is Replacement.Opened) {
                if (pipeline.installCaptureDevice(epoch, opened.source)) {
                    // Published: from here the pipeline owns the source, so a concurrent stop takes it
                    // and releases it. Returning early keeps the loop from releasing it twice.
                    if (resumeMicSession(epoch, opened.source, attempt)) {
                        micDiagnostics.restart(
                            attempt = attempt,
                            maxAttempts = MAX_RESTART_ATTEMPTS,
                            delayMs = delayMs,
                            code = code,
                            reason = reason,
                            outcome = RESTART_SUCCEEDED,
                        )
                        return CaptureRestart.Recovered(opened.source, attempt)
                    }
                    micDiagnostics.restart(
                        attempt = attempt,
                        maxAttempts = MAX_RESTART_ATTEMPTS,
                        delayMs = delayMs,
                        code = code,
                        reason = reason,
                        outcome = RESTART_ABORTED,
                    )
                    return CaptureRestart.Aborted
                }
                // The phase moved on before the install, so the source is still ours to retire.
                captureEffects.release(epoch)
                stopSilenceWatcher()
                stopWatchdog()
                stopAndRelease(opened.source)
                micDiagnostics.restart(
                    attempt = attempt,
                    maxAttempts = MAX_RESTART_ATTEMPTS,
                    delayMs = delayMs,
                    code = code,
                    reason = reason,
                    outcome = RESTART_ABORTED,
                )
                return CaptureRestart.Aborted
            }
            val failure = (opened as Replacement.Failed).reason
            // A denied grant is final; a transient init or start failure consumes an attempt instead.
            micDiagnostics.restart(
                attempt = attempt,
                maxAttempts = MAX_RESTART_ATTEMPTS,
                delayMs = delayMs,
                code = code,
                reason = reason,
                outcome = if (failure == MicFailure.PermissionDenied) RESTART_EXHAUSTED else RESTART_FAILED,
            )
            if (failure == MicFailure.PermissionDenied) return CaptureRestart.Exhausted
        }
        micDiagnostics.restart(
            attempt = attempts,
            maxAttempts = MAX_RESTART_ATTEMPTS,
            delayMs = 0L,
            code = code,
            reason = reason,
            outcome = RESTART_EXHAUSTED,
        )
        return CaptureRestart.Exhausted
    }

    /**
     * Opens and starts one replacement, retiring it itself when it cannot start. Returning the source
     * only once it is recording keeps the loop free of half-opened state.
     */
    private fun openReplacement(epoch: Int): Replacement = when (val open = openMicSource()) {
        is MicOpenResult.Opened -> {
            val source = open.source
            captureEffects.attach(epoch, source.audioSessionId)
            val failure = try {
                source.startRecording()
                null
            } catch (denied: SecurityException) {
                captureEffects.release(epoch)
                Log.w(LOG_TAG, "RECORD_AUDIO is not granted", denied)
                MicFailure.PermissionDenied
            } catch (error: IllegalStateException) {
                captureEffects.release(epoch)
                Log.w(LOG_TAG, "AudioRecord.start failed type=${error.javaClass.simpleName}")
                MicFailure.StartFailed
            }
            if (failure == null) {
                Replacement.Opened(source)
            } else {
                releaseSource(source)
                Replacement.Failed(failure)
            }
        }
        is MicOpenResult.Failed -> Replacement.Failed(open.reason)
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
     * a successful restart clear the latched capture error on the mic chip. The stop is idempotent, so
     * a source the stall watchdog already stopped is only released here.
     */
    private fun detachFailedSource(epoch: Int, failed: MicSource) {
        stopSilenceWatcher()
        stopWatchdog()
        captureEffects.release(epoch)
        stopAndRelease(failed)
        publishMicConditions(MicCaptureConditions(active = false, error = true))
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
        stalledSource = null
        // A new session starts from a clean slate: every record from the previous one is already
        // detached and released, so nothing can race a stop for them any more.
        synchronized(stoppedSources) { stoppedSources.clear() }
        micDiagnostics.captureStarted(openInfo(source), atMs = clock())
        publishMicConditions(MicCaptureConditions(active = true))
        startSilenceWatcher(source.audioSessionId)
        startWatchdog()
    }

    /**
     * Re-attaches diagnostics for a replacement source without restarting the capture session. Returns
     * false when a concurrent stop claimed the phase first, and then leaves nothing attached, so a
     * stale `active = true`, a leaked watcher or a stale watchdog can never outlive the session.
     */
    private fun resumeMicSession(epoch: Int, source: MicSource, attempt: Int): Boolean {
        synchronized(micLock) {
            if (!micOpen) return false
            micCloseReason = MIC_REASON_LOOP_EXIT
        }
        if (!pipeline.captureOpen(epoch)) return false
        stalledSource = null
        micDiagnostics.reopened(openInfo(source), attempt = attempt, atMs = clock())
        publishMicConditions(MicCaptureConditions(active = true))
        startSilenceWatcher(source.audioSessionId)
        startWatchdog()
        if (pipeline.captureOpen(epoch)) return true
        // A stop landed while we were attaching: undo it and let [stopCapture] own the final publish.
        stopWatchdog()
        stopSilenceWatcher()
        return false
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
        watchdog.start(::onWatchdogTick)
    }

    /**
     * One watchdog tick. The `mic.stall` diagnostic is passive; this tick's recover step is active:
     * it stops the wedged source so its blocked `read` returns and the capture loop enters the
     * bounded restart path. A source that is already down, or a captured chunk that landed in the
     * meantime, is left alone.
     */
    private fun onWatchdogTick() {
        // A tick that was already in flight when the session ended or restarted must not touch the next
        // record, and must not log a stall for it either.
        if (!synchronized(micLock) { micWatchdogRunning }) return
        micDiagnostics.tick(clock()) { stall ->
            Log.w(LOG_TAG, "AudioRecord stall gapMs=${stall.gapMs}")
            if (!micDiagnostics.isStalled()) return@tick false
            val device = pipeline.currentCaptureDevice() ?: return@tick false
            if (device === stalledSource) return@tick false
            stalledSource = device
            // Stopping the record from here is what unblocks a `read` that will never return a code.
            stopOnce(device)
            true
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

    private fun openMicSource(): MicOpenResult = try {
        micSourceFactory()
    } catch (denied: SecurityException) {
        Log.w(LOG_TAG, "RECORD_AUDIO is not granted", denied)
        MicOpenResult.Failed(MicFailure.PermissionDenied)
    } catch (error: RuntimeException) {
        Log.w(LOG_TAG, "AudioRecord open failed type=${error.javaClass.simpleName}")
        MicOpenResult.Failed(MicFailure.NotInitialized)
    }

    private fun openInfo(source: MicSource): MicOpenInfo = source.openInfo.copy(
        effectsAvailable = captureEffects.availability(),
        effectsAttached = captureEffects.attachedNames(),
    )

    private fun playLoop(epoch: Int) {
        var outcome = PlaybackStep.Continue
        playbackFramesWritten = 0L
        // Reset on every write, so the deadline only ever bounds "nothing new arrived".
        var idleDeadline = 0L
        try {
            do {
                var failed = false
                var wrote = false
                while (true) {
                    val claimed = pipeline.pollPlayback(epoch) ?: break
                    val track = ensureTrack(epoch) ?: break
                    writeUnlessStale(
                        stale = { pipeline.isPlaybackStale(claimed.generation) },
                        write = {
                            try {
                                val written = track.write(
                                    claimed.samples,
                                    0,
                                    claimed.samples.size,
                                    AudioTrack.WRITE_BLOCKING,
                                )
                                if (written > 0) {
                                    playbackFramesWritten += written
                                    wrote = true
                                }
                            } catch (error: IllegalStateException) {
                                Log.w(LOG_TAG, "AudioTrack.write failed type=${error.javaClass.simpleName}")
                                failed = true
                            }
                        },
                        flush = { flushTrack(track) },
                    )
                    if (failed) break
                }
                outcome = when {
                    failed -> PlaybackStep.Stopped
                    !halfDuplex -> pipeline.continuePlayback(epoch)
                    else -> {
                        if (wrote || idleDeadline == 0L) idleDeadline = clock() + idleWaitMs(epoch)
                        pipeline.awaitPlayback(epoch, PLAYBACK_IDLE_POLL_MS, idleDeadline, clock)
                    }
                }
                if (outcome == PlaybackStep.Drain) {
                    drainSink(epoch)
                    idleDeadline = 0L
                    outcome = pipeline.continuePlayback(epoch)
                }
            } while (outcome == PlaybackStep.Continue || outcome == PlaybackStep.Drain)
        } finally {
            val retired = when (outcome) {
                PlaybackStep.Stopped ->
                    pipeline.finishStopPlayback(epoch) ?: pipeline.abandonPlayback(epoch)
                PlaybackStep.Idle -> if (halfDuplex) pipeline.takeIdlePlaybackDevice() else null
                else -> null
            }
            releaseTrack(retired)
            if (outcome == PlaybackStep.Idle || outcome == PlaybackStep.Stopped) {
                notifyIdle()
                notifyReleased()
            }
        }
    }

    private fun idleWaitMs(epoch: Int): Long {
        val track = pipeline.playbackDevice(epoch)
        val bufferedMs = if (track == null) 0L else (remainingPlaybackFrames(track) * 1_000L) / SAMPLE_RATE
        return bufferedMs + PLAYBACK_IDLE_GRACE_MS
    }

    /**
     * Plays the tail that is still inside the sink out loud before it is released, which is what makes
     * [onPlaybackReleased] mean "the assistant finished speaking" instead of "the last delta arrived".
     * Deltas for a full reply arrive in a few hundred milliseconds while their audio takes seconds, so
     * releasing on the queue draining would cut the reply and reopen the microphone into a live sink.
     */
    private fun drainSink(epoch: Int) {
        val track = pipeline.playbackDevice(epoch) ?: return
        val bufferedMs = (remainingPlaybackFrames(track) * 1_000L) / SAMPLE_RATE
        val deadline = clock() + bufferedMs + DRAIN_GRACE_MS
        while (pipeline.isPlaybackDraining(epoch)) {
            val live = pipeline.playbackDevice(epoch) ?: return
            if (remainingPlaybackFrames(live) <= 0) return
            if (clock() > deadline || !sleeper(DRAIN_POLL_MS)) return
        }
    }

    /** Frames the sink still holds, from the frames written minus the head position it has played. */
    private fun remainingPlaybackFrames(track: AudioTrack): Long = try {
        playbackFramesWritten - (track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL)
    } catch (_: IllegalStateException) {
        0L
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

    private fun notifyReleased() {
        if (notifyingReleased) return
        notifyingReleased = true
        try {
            onPlaybackReleased?.invoke()
        } finally {
            notifyingReleased = false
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
        stopOnce(source)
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

    private sealed interface Replacement {
        class Opened(val source: MicSource) : Replacement

        /** The source was retired by the opener, so nothing is left to release here. */
        data class Failed(val reason: MicFailure) : Replacement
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

        private const val DRAIN_POLL_MS = 10L
        private const val PLAYBACK_IDLE_POLL_MS = 50L
        private const val DRAIN_GRACE_MS = 1_500L

        /** Silence long enough that a reply with more deltas coming is still waited for. */
        private const val PLAYBACK_IDLE_GRACE_MS = 4_000L

        private const val RESTART_REASON_READ_ERROR = "read_error"
        private const val RESTART_REASON_STALL = "stall"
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
