package com.example.voiceapitest

import org.junit.Assert.fail
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * JVM-only capture rig: scripted [MicSource] reads, a backoff sleeper the test drives by hand, and
 * bookkeeping for every source, effect handle and silence watcher the engine creates. No Robolectric,
 * no `AudioRecord`, no real sleeps, so every transition is deterministic.
 */

/** One NDJSON line, captured instead of written so assertions stay cheap. */
internal class CapturedLine(val kind: String, val fields: Map<String, Any?>)

internal class RecordingVoiceLog : VoiceSessionLogger {
    private val lines = CopyOnWriteArrayList<CapturedLine>()

    val recorded: List<CapturedLine> get() = lines.toList()

    private val chunks = AtomicInteger()

    /** Number of PCM buffers the capture loop handed to the logger; a JVM-safe "audio arrived" signal. */
    val inputChunks: Int get() = chunks.get()

    override fun log(kind: String, fields: Map<String, Any?>) {
        lines.add(CapturedLine(kind, fields))
    }

    override fun recordInput(samples: FloatArray) {
        chunks.incrementAndGet()
    }

    fun ofKind(kind: String): List<CapturedLine> = recorded.filter { it.kind == kind }

    fun int(line: CapturedLine, name: String): Int = (line.fields[name] as Number).toInt()

    fun long(line: CapturedLine, name: String): Long = (line.fields[name] as Number).toLong()

    fun string(line: CapturedLine, name: String): String? = line.fields[name] as String?

    fun bool(line: CapturedLine, name: String): Boolean? = line.fields[name] as Boolean?

    fun outcomes(kind: String, name: String): List<String> =
        ofKind(kind).mapNotNull { string(it, name) }

    /** The kind of the last `duplex.*` line, so a test can tell a resume from a hold. */
    fun lastDuplexKind(): String? = recorded.lastOrNull { it.kind.startsWith("duplex.") }?.kind
}

/**
 * A [MicSource] whose every read is decided by the test. [stop] and [release] wake a blocked read with
 * `ERROR_INVALID_OPERATION`, which mirrors how a stopped `AudioRecord` returns from a blocking read —
 * including the wedged TinyALSA / emulator `virtio-snd` case where the read never returns a code until
 * something stops the record.
 */
internal class ScriptedMicSource(
    val label: String,
    override val audioSessionId: Int,
) : MicSource {
    private class Feed(val count: Int, val zero: Boolean)

    private val queued = LinkedBlockingQueue<Any>()

    val startCount = AtomicInteger()
    val startAttempts = AtomicInteger()
    val stopCount = AtomicInteger()
    val releaseCount = AtomicInteger()

    @Volatile
    var released = false
        private set

    /** When set, [startRecording] throws so a test can script a source that cannot open. */
    @Volatile
    var failStart = false

    fun feedSamples(count: Int = 1) {
        repeat(count) { queued.put(Feed(SAMPLES, zero = false)) }
    }

    /** All-zero PCM, i.e. what a muted host mic or a dead emulator capture delivers. */
    fun feedSilence(count: Int = 1) {
        repeat(count) { queued.put(Feed(SAMPLES, zero = true)) }
    }

    fun feedError(code: Int) {
        queued.put(code)
    }

    override val openInfo: MicOpenInfo
        get() = MicOpenInfo(
            sampleRate = AudioStreamManager.SAMPLE_RATE,
            channels = "CHANNEL_IN_MONO",
            encoding = "ENCODING_PCM_FLOAT",
            bufferBytes = 8192,
            minBufferBytes = 4096,
            audioSource = "VOICE_COMMUNICATION",
            sessionId = audioSessionId,
            state = "INITIALIZED",
            recordingState = "RECORDING",
            effectsAvailable = emptyMap(),
            effectsAttached = emptyList(),
        )

    override fun startRecording() {
        startAttempts.incrementAndGet()
        if (failStart) throw IllegalStateException("scripted start failure")
        startCount.incrementAndGet()
    }

    override fun read(buffer: FloatArray, offset: Int, size: Int): Int {
        if (released) return ERROR_INVALID_OPERATION
        // Blocks until the test feeds a read or something stops/releases the source, which is exactly
        // how a wedged `AudioRecord.read` behaves.
        val next = queued.take()
        if (next is Int) return next
        val feed = next as Feed
        val count = minOf(feed.count, size)
        for (index in 0 until count) {
            buffer[offset + index] = if (feed.zero) {
                0f
            } else {
                AUDIBLE_SAMPLE * ((index % 5) + 1)
            }
        }
        return count
    }

    override fun stop() {
        stopCount.incrementAndGet()
        queued.offer(ERROR_INVALID_OPERATION)
    }

    override fun release() {
        releaseCount.incrementAndGet()
        released = true
        queued.offer(ERROR_INVALID_OPERATION)
    }

    companion object {
        const val ERROR_INVALID_OPERATION = -3
        const val ERROR_DEAD_OBJECT = -6
        const val SAMPLES = 1_200
        const val AUDIBLE_SAMPLE = 0.02f
    }
}

/**
 * Creates a new [ScriptedMicSource] per call and remembers every one, so a test can prove that a
 * stopped capture never opens a replacement and that every created source was released.
 */
internal class ScriptedMicFactory : () -> MicOpenResult {
    val sources = CopyOnWriteArrayList<ScriptedMicSource>()
    val calls = AtomicInteger()

    /** When set, every call fails with this reason instead of producing a source. */
    @Volatile
    var openFailure: MicFailure? = null

    /** Convenience for the most common failure path: a revoked `RECORD_AUDIO` grant. */
    var denyAccess: Boolean
        get() = openFailure == MicFailure.PermissionDenied
        set(value) {
            openFailure = if (value) MicFailure.PermissionDenied else null
        }

    /** Fed to every newly created source, so a test can script an always-failing microphone. */
    @Volatile
    var onOpen: ((ScriptedMicSource) -> Unit)? = null

    /** Makes every created source fail in `startRecording`, to cover the restart `failed` outcome. */
    @Volatile
    var failStarts = false

    override fun invoke(): MicOpenResult {
        calls.incrementAndGet()
        openFailure?.let { return MicOpenResult.Failed(it) }
        val source = ScriptedMicSource(
            label = "mic-${sources.size}",
            audioSessionId = SESSION_BASE + sources.size,
        )
        source.failStart = failStarts
        sources.add(source)
        onOpen?.invoke(source)
        return MicOpenResult.Opened(source)
    }

    companion object {
        const val SESSION_BASE = 900
    }
}

/**
 * Backoff sleeper with a hand-driven gate. Every delay is recorded as it is requested via
 * [awaitEntered], and (unless the gate started open) each call blocks until the test allows the
 * attempt, so the abort-during-backoff race is deterministic rather than racy.
 */
internal class GatedSleeper(private val gateOpen: Boolean = false) : (Long) -> Boolean {
    private val entered = LinkedBlockingQueue<Long>()
    private val decisions = LinkedBlockingQueue<Boolean>()

    override fun invoke(delayMs: Long): Boolean {
        entered.offer(delayMs)
        if (gateOpen) return true
        return try {
            decisions.take()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    /** Blocks until the capture thread parks in a backoff sleep, then returns its delay. */
    fun awaitEntered(timeoutMs: Long = 5_000): Long =
        entered.poll(timeoutMs, TimeUnit.MILLISECONDS)
            ?: run {
                fail("backoff sleep was never entered")
                -1L
            }

    fun allow() {
        decisions.put(true)
    }
}

internal class CountingSilenceWatchers : (Int) -> RecordingSilenceWatcher {
    val created = CopyOnWriteArrayList<CountingWatcher>()

    val startedCount: Int get() = created.count { it.startCount.get() > 0 }

    val openCount: Int get() = created.count { it.startCount.get() > it.stopCount.get() }

    override fun invoke(sessionId: Int): RecordingSilenceWatcher =
        CountingWatcher(sessionId).also { created.add(it) }
}

internal class CountingWatcher(val sessionId: Int) : RecordingSilenceWatcher {
    val startCount = AtomicInteger()
    val stopCount = AtomicInteger()

    override fun start(onSilenced: (Boolean) -> Unit) {
        startCount.incrementAndGet()
    }

    override fun stop() {
        stopCount.incrementAndGet()
    }
}

/** Capture-effect source that reports every created handle so a test can prove none leak. */
internal class CountingEffectSource(override val name: String) : CaptureEffectSource {
    val created = CopyOnWriteArrayList<CountingEffectHandle>()

    val openCount: Int get() = created.count { it.releasedCount == 0 }

    override fun isAvailable(): Boolean = true

    override fun create(sessionId: Int): CaptureEffectHandle =
        CountingEffectHandle(sessionId).also { created.add(it) }
}

internal class CountingEffectHandle(val sessionId: Int) : CaptureEffectHandle {
    @Volatile
    var releasedCount = 0
        private set

    override fun enable() = Unit

    override fun release() {
        releasedCount += 1
    }
}

internal object QuietWatchdog : MicWatchdog {
    override fun start(onTick: () -> Unit) = Unit

    override fun stop() = Unit
}

/**
 * Watchdog the test ticks by hand. Nothing fires on its own, so a stall only happens when the test
 * says so, and [stopCount] proves no watcher survived a stop or a restart.
 */
internal class ManualMicWatchdog : MicWatchdog {
    private val lock = Any()
    private var tick: (() -> Unit)? = null
    private val stops = AtomicInteger()

    val running: Boolean get() = synchronized(lock) { tick != null }

    val stopCount: Int get() = stops.get()

    override fun start(onTick: () -> Unit) {
        synchronized(lock) { tick = onTick }
    }

    override fun stop() {
        synchronized(lock) { tick = null }
        stops.incrementAndGet()
    }

    /** Runs one watchdog tick; returns false when no watchdog is running. */
    fun tick(): Boolean {
        val current = synchronized(lock) { tick } ?: return false
        current()
        return true
    }
}

/** Fails the test instead of hanging when an expected capture transition never arrives. */
internal fun awaitUntil(
    message: String,
    timeoutMs: Long = 5_000,
    condition: () -> Boolean,
) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return
        Thread.sleep(2)
    }
    fail("timed out waiting for $message")
}

/**
 * Everything one capture session needs: the real [AudioStreamManager] with scripted sources, a gated
 * backoff, counted effects and watchers, and a capturing NDJSON sink. [clock] and [watchdog] are
 * injectable so the stall and digital-zero watchdogs can be driven deterministically.
 */
internal class MicRig(
    val sleeper: GatedSleeper = GatedSleeper(gateOpen = true),
    val factory: ScriptedMicFactory = ScriptedMicFactory(),
    val log: RecordingVoiceLog = RecordingVoiceLog(),
    val watchdog: MicWatchdog = QuietWatchdog,
    val clock: () -> Long = { System.currentTimeMillis() },
    watch: MicCaptureWatch = MicCaptureWatch(),
) {
    val effects = listOf(
        CountingEffectSource("AcousticEchoCanceler"),
        CountingEffectSource("NoiseSuppressor"),
        CountingEffectSource("AutomaticGainControl"),
    )
    val watchers = CountingSilenceWatchers()
    val delivered = CopyOnWriteArrayList<String>()

    val manager = AudioStreamManager(
        voiceLog = log,
        silenceWatcher = watchers,
        watchdog = watchdog,
        clock = clock,
        micSourceFactory = factory,
        sleeper = sleeper,
        captureEffects = CaptureEffectSession(effects, { _, _, _ -> }),
        encodePcm = { chunk -> "pcm-${chunk.size}" },
        micWatch = watch,
    )

    /**
     * Escalations are counted from the NDJSON stream rather than [AudioEngine.onCaptureFailed],
     * because [VoiceApiClient] owns that single callback once it wraps the manager.
     */
    val captureFailures: Int
        get() = log.ofKind("mic.close").count { log.string(it, "reason") == "read_error" }

    fun start(): MicStartResult = manager.startCapture { delivered.add(it) }

    /** Starts capture and asserts it really began, so each test can stay focused on the fault path. */
    fun startCapture() {
        check(start() == MicStartResult.Started(AudioStreamManager.SAMPLE_RATE)) {
            "capture did not start: ${manager.micConditions.value}"
        }
    }

    fun awaitSource(index: Int): ScriptedMicSource {
        awaitUntil("source $index to be created") { factory.sources.size > index }
        return factory.sources[index]
    }

    fun awaitRestartOutcome(outcome: String) {
        awaitUntil("mic.restart outcome=$outcome") {
            log.outcomes("mic.restart", "outcome").contains(outcome)
        }
    }

    fun awaitDelivered(count: Int) {
        awaitUntil("$count delivered PCM chunks") { delivered.size >= count }
    }

    /** Waits for the capture loop to hand real samples to the logger, independent of the consumer. */
    fun awaitInputChunks(count: Int = 1) {
        awaitUntil("$count input chunks") { log.inputChunks >= count }
    }

    fun restartOutcomes(): List<String> = log.outcomes("mic.restart", "outcome")

    fun restartDelays(): List<Long> = log.ofKind("mic.restart")
        .filter { log.string(it, "outcome") == "scheduled" }
        .map { log.long(it, "delay_ms") }

    /** The delay each restart attempt must wait, in order. */
    fun expectedDelays(): List<Long> = AudioStreamManager.RESTART_DELAYS_MS.toList()

    /** Asserts the whole rig is quiescent: no live source, no held effect, no stopped watcher. */
    fun assertNoLeaks() {
        awaitUntil("capture to end") { !manager.isCapturing() }
        for (source in factory.sources) {
            check(source.releaseCount.get() >= 1) { "${source.label} was never released" }
            check(source.stopCount.get() == source.startCount.get()) {
                "${source.label} stop=${source.stopCount.get()} start=${source.startCount.get()}"
            }
        }
        for (effect in effects) {
            check(effect.openCount == 0) { "${effect.name} still holds ${effect.openCount} handles" }
        }
        check(watchers.openCount == 0) { "silence watchers still open=${watchers.openCount}" }
    }
}

/**
 * [AudioEngine] for a long multi-turn session: capture is the real [AudioStreamManager] with scripted
 * sources, so restart recovery is exercised for real, while playback is faked because a JVM test
 * cannot create an `AudioTrack`. Playback still runs through [AudioPipelineState], so barge-in and
 * stale-delta handling behave exactly as in production.
 */
internal class MultiTurnMicEngine(val rig: MicRig) : AudioEngine {
    private val playback = AudioPipelineState<Unit, PlaybackOutput>()

    /** Base64 chunks the engine "played", in order. */
    val played = CopyOnWriteArrayList<String>()

    /** Pause/flush/play calls issued by barge-in, in order. */
    val playbackCalls = CopyOnWriteArrayList<String>()

    private val output = object : PlaybackOutput {
        override fun pause() {
            playbackCalls.add("pause")
        }

        override fun flush() {
            playbackCalls.add("flush")
        }

        override fun play() {
            playbackCalls.add("play")
        }
    }

    private val manager get() = rig.manager

    override val audioLevel = manager.audioLevel

    override var onPlaybackIdle: (() -> Unit)? = null

    override var onCaptureFailed: (() -> Unit)?
        get() = manager.onCaptureFailed
        set(value) {
            manager.onCaptureFailed = value
        }

    override val micConditions = manager.micConditions

    override fun setMicConditionListener(listener: ((MicCaptureConditions) -> Unit)?) =
        manager.setMicConditionListener(listener)

    override fun startCapture(onAudioData: (String) -> Unit): MicStartResult =
        manager.startCapture(onAudioData)

    override fun stopCapture() = manager.stopCapture()

    override fun isCapturing(): Boolean = manager.isCapturing()

    override fun isPlaybackActive(): Boolean = playback.isPlaybackActive()

    override fun stopPlayback() {
        val stopping = playback.beginStopPlayback()
        if (stopping == null) {
            playback.takeIdlePlaybackDevice()
            notifyIdle()
            return
        }
        if (stopping.thread === Thread.currentThread()) return
        stopping.thread?.join()
        playback.finishStopPlayback(stopping.epoch)
        notifyIdle()
    }

    override fun playAudio(base64Audio: String): Boolean {
        if (!playback.acceptsPlayback()) return false
        return when (val enqueued = playback.enqueuePlayback(floatArrayOf(1f))) {
            is PlaybackEnqueue.Start -> {
                // No real track and no consumer thread: the chunk stays queued so playback reads as
                // active until a barge-in flushes it or the session stops. That keeps the turn
                // sequence deterministic instead of racing a drain thread.
                playback.installPlaybackDevice(enqueued.epoch, output)
                played.add(base64Audio)
                true
            }
            PlaybackEnqueue.Queued -> {
                played.add(base64Audio)
                true
            }
            PlaybackEnqueue.Rejected -> false
        }
    }

    override fun interruptPlayback() {
        val track = playback.interruptPlayback() ?: return
        flushPlaybackOutput(track)
    }

    override fun openPlayback() = playback.openPlayback()

    override fun playbackUnderrunCount(): Int = 0

    private fun notifyIdle() {
        onPlaybackIdle?.invoke()
    }
}
