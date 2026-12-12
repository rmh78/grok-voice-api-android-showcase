package com.example.voiceapitest

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Live microphone health for the Voice Inspector chip. Compose-free so the derivation and the
 * transitions stay unit-testable on the JVM.
 */
enum class MicHealthState(val label: String) {
    Idle("Off"),
    Active("Active"),
    Muted("Muted"),
    Silent("Silent"),
    Silenced("Silenced"),
    FocusLost("Focus lost"),
    Error("Error"),
}

internal fun micStatusLabel(state: MicHealthState): String = "Mic: ${state.label}"

/**
 * Signal order matters: a dead microphone or a lost focus is more actionable than the mute switch,
 * and a muted microphone never reports [MicHealthState.Silent].
 */
internal fun micHealthState(
    connected: Boolean,
    captureActive: Boolean,
    muted: Boolean,
    focusLost: Boolean,
    silenced: Boolean,
    silent: Boolean,
    error: Boolean,
): MicHealthState = when {
    !connected -> MicHealthState.Idle
    error -> MicHealthState.Error
    focusLost -> MicHealthState.FocusLost
    muted || !captureActive -> MicHealthState.Muted
    silenced -> MicHealthState.Silenced
    silent -> MicHealthState.Silent
    else -> MicHealthState.Active
}

/** What the capture path knows about the live microphone, independent of session and mute state. */
data class MicCaptureConditions(
    val active: Boolean = false,
    val silent: Boolean = false,
    val silenced: Boolean = false,
    val error: Boolean = false,
) {
    companion object {
        val Idle = MicCaptureConditions()
    }
}

/**
 * Combines session, mute, focus and capture conditions into one [MicHealthState].
 * Mute and capture conditions are kept separately so a muted microphone never shows a silence warning.
 */
internal class MicHealthMonitor {
    private val lock = Any()
    private var connected = false
    private var muted = false
    private var focusLost = false
    private var conditions = MicCaptureConditions.Idle
    private var errorLatched = false

    private val mutableState = MutableStateFlow(MicHealthState.Idle)
    val state: StateFlow<MicHealthState> = mutableState

    fun setConnected(value: Boolean) = update { connected = value }

    fun setMuted(value: Boolean) = update { muted = value }

    fun setFocusLost(value: Boolean) = update { focusLost = value }

    /**
     * A capture error outlives the capture it killed, so the chip keeps showing [MicHealthState.Error]
     * until the next capture starts or the session ends.
     */
    fun setConditions(value: MicCaptureConditions) = update {
        if (value.active && !conditions.active) errorLatched = false
        if (value.error) errorLatched = true
        conditions = value
    }

    fun markError() = update { errorLatched = true }

    /** Drops the latched error after a deliberate stop, so the chip follows the mute switch again. */
    fun clearError() = update { errorLatched = false }

    fun reset() = update {
        connected = false
        muted = false
        focusLost = false
        conditions = MicCaptureConditions.Idle
        errorLatched = false
    }

    private fun update(block: () -> Unit) {
        val next = synchronized(lock) {
            block()
            micHealthState(
                connected = connected,
                captureActive = conditions.active,
                muted = muted,
                focusLost = focusLost,
                silenced = conditions.silenced,
                silent = conditions.silent,
                error = errorLatched || conditions.error,
            )
        }
        if (mutableState.value != next) mutableState.value = next
    }
}

/** Applies a [MicWatchEvent] to the capture conditions, or returns null when it does not change them. */
internal fun MicCaptureConditions.apply(event: MicWatchEvent): MicCaptureConditions? = when (event) {
    is MicWatchEvent.Stall -> null
    is MicWatchEvent.Silent -> copy(silent = active)
    is MicWatchEvent.Audible -> copy(silent = false)
    is MicWatchEvent.ReadError -> copy(error = true)
}

/** Conditions and transitions the capture path reports for the NDJSON log and the mic chip. */
internal sealed interface MicWatchEvent {
    data class Stall(val gapMs: Long, val chunks: Long) : MicWatchEvent

    data class Silent(val silentMs: Long, val chunks: Long) : MicWatchEvent

    data class Audible(val silentMs: Long) : MicWatchEvent

    data class ReadError(val code: Int, val consecutive: Int) : MicWatchEvent
}

internal data class MicCaptureTotals(
    val chunks: Long,
    val bytes: Long,
    val durationMs: Long,
)

/**
 * Tracks the health of one capture session. [onChunk] and [onTick] are cheap and report at most one
 * transition each, so the capture loop can call them per read and per watchdog tick.
 *
 * A zero-RMS run only counts as [MicWatchEvent.Silent] once it has lasted at least [silentMs];
 * a read gap only counts as [MicWatchEvent.Stall] once it exceeds [stallMs], and repeats are limited
 * to one per [stallRepeatMs] so a dead stream cannot flood the log.
 */
internal class MicCaptureWatch(
    private val stallMs: Long = STALL_MS,
    private val silentMs: Long = SILENT_MS,
    private val stallRepeatMs: Long = STALL_REPEAT_MS,
) {
    private val lock = Any()
    private var active = false
    private var startedAt = 0L
    private var chunks = 0L
    private var bytes = 0L
    private var lastChunkAt: Long? = null
    private var lastStallAt = 0L
    private var stalled = false
    private var zeroSince: Long? = null
    private var zeroChunks = 0L
    private var silent = false
    private var silentSince: Long? = null
    private var readErrors = 0

    fun start(atMs: Long) {
        synchronized(lock) {
            active = true
            startedAt = atMs
            chunks = 0
            bytes = 0
            lastChunkAt = atMs
            lastStallAt = atMs
            stalled = false
            zeroSince = null
            zeroChunks = 0
            silent = false
            silentSince = null
            readErrors = 0
        }
    }

    fun onChunk(samples: FloatArray, atMs: Long): MicWatchEvent? = synchronized(lock) {
        if (!active) return null
        chunks += 1
        bytes += samples.size * 2L
        lastChunkAt = atMs
        stalled = false
        readErrors = 0
        if (!isDigitalZero(samples)) {
            zeroSince = null
            zeroChunks = 0
            if (!silent) return null
            silent = false
            val since = silentSince ?: atMs
            silentSince = null
            return MicWatchEvent.Audible(silentMs = (atMs - since).coerceAtLeast(0))
        }
        zeroChunks += 1
        val since = zeroSince ?: atMs.also { zeroSince = it }
        if (silent || atMs - since < silentMs) return null
        silent = true
        silentSince = since
        MicWatchEvent.Silent(silentMs = atMs - since, chunks = zeroChunks)
    }

    fun onTick(atMs: Long): MicWatchEvent.Stall? = synchronized(lock) {
        if (!active) return null
        val last = lastChunkAt ?: return null
        val gap = (atMs - last).coerceAtLeast(0)
        if (gap < stallMs) return null
        if (stalled && atMs - lastStallAt < stallRepeatMs) return null
        stalled = true
        lastStallAt = atMs
        MicWatchEvent.Stall(gapMs = gap, chunks = chunks)
    }

    fun onReadError(code: Int): MicWatchEvent.ReadError = synchronized(lock) {
        if (active) readErrors += 1
        MicWatchEvent.ReadError(code = code, consecutive = readErrors)
    }

    fun stop(atMs: Long): MicCaptureTotals = synchronized(lock) {
        active = false
        silent = false
        silentSince = null
        zeroSince = null
        MicCaptureTotals(
            chunks = chunks,
            bytes = bytes,
            durationMs = (atMs - startedAt).coerceAtLeast(0),
        )
    }

    /**
     * Keeps the session totals and the consecutive read-error count but drops the per-stream fault
     * state, so a replacement `AudioRecord` does not inherit the dead stream's stall window. The stall
     * clock restarts from [atMs] so a replacement that never delivers still reports a stall.
     */
    fun restart(atMs: Long) {
        synchronized(lock) {
            lastChunkAt = atMs
            lastStallAt = atMs
            stalled = false
            zeroSince = null
            zeroChunks = 0
            silent = false
            silentSince = null
        }
    }

    private companion object {
        const val STALL_MS = 750L
        const val SILENT_MS = 2_000L
        const val STALL_REPEAT_MS = 2_000L
    }
}

internal fun isDigitalZero(samples: FloatArray): Boolean {
    for (sample in samples) {
        if (sample != 0f) return false
    }
    return true
}

/** Periodic tick that lets a blocked `AudioRecord.read` still report as a stall. */
internal interface MicWatchdog {
    fun start(onTick: () -> Unit)

    fun stop()
}

internal class ThreadMicWatchdog(
    private val tickMs: Long = TICK_MS,
) : MicWatchdog {
    private val lock = Any()
    private var executor: ScheduledExecutorService? = null

    override fun start(onTick: () -> Unit) {
        stop()
        val created = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "voice-mic-watch").apply { isDaemon = true }
        }
        synchronized(lock) { executor = created }
        try {
            created.scheduleWithFixedDelay(
                {
                    try {
                        onTick()
                    } catch (_: Exception) {
                    }
                },
                tickMs,
                tickMs,
                TimeUnit.MILLISECONDS,
            )
        } catch (_: RejectedExecutionException) {
        }
    }

    override fun stop() {
        val current = synchronized(lock) {
            val held = executor
            executor = null
            held
        }
        current?.shutdownNow()
    }

    private companion object {
        const val TICK_MS = 250L
    }
}

internal fun readErrorName(code: Int): String = when (code) {
    0 -> "NO_DATA"
    -1 -> "ERROR"
    -2 -> "ERROR_BAD_VALUE"
    -3 -> "ERROR_INVALID_OPERATION"
    -6 -> "ERROR_DEAD_OBJECT"
    else -> "ERROR_$code"
}

internal fun audioRecordStateName(state: Int): String = when (state) {
    0 -> "UNINITIALIZED"
    1 -> "INITIALIZED"
    else -> "STATE_$state"
}

internal fun audioRecordingStateName(state: Int): String = when (state) {
    1 -> "STOPPED"
    3 -> "RECORDING"
    else -> "RECORDSTATE_$state"
}

internal fun platformFocusChangeName(change: PlatformFocusChange): String = when (change) {
    PlatformFocusChange.Gain -> "AUDIOFOCUS_GAIN"
    PlatformFocusChange.Loss -> "AUDIOFOCUS_LOSS"
    PlatformFocusChange.LossTransient -> "AUDIOFOCUS_LOSS_TRANSIENT"
    PlatformFocusChange.Duck -> "AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK"
    PlatformFocusChange.Other -> "AUDIOFOCUS_OTHER"
}

/** Describes one `AudioRecord` for the `mic.open` line. */
internal data class MicOpenInfo(
    val sampleRate: Int,
    val channels: String,
    val encoding: String,
    val bufferBytes: Int,
    val minBufferBytes: Int,
    val audioSource: String,
    val sessionId: Int,
    val state: String,
    val recordingState: String,
    val effectsAvailable: Map<String, Boolean>,
    val effectsAttached: List<String>,
) {
    fun fields(): Map<String, Any?> = mapOf(
        "sample_rate" to sampleRate,
        "channels" to channels,
        "encoding" to encoding,
        "buffer_bytes" to bufferBytes,
        "min_buffer_bytes" to minBufferBytes,
        "audio_source" to audioSource,
        "audio_session_id" to sessionId,
        "state" to state,
        "recording_state" to recordingState,
        "effects_available" to effectsAvailable,
        "effects_attached" to effectsAttached,
    )
}

/**
 * Turns capture and audio-focus signals into structured NDJSON diagnostic lines. The sink is
 * [VoiceSessionLogger.log], so redaction, buffering and the release no-op stay exactly as they are.
 */
internal class MicDiagnostics(
    private val emit: (String, Map<String, Any?>) -> Unit,
    private val watch: MicCaptureWatch = MicCaptureWatch(),
) {
    private val lock = Any()
    private var silenced = false

    fun captureStarted(info: MicOpenInfo, atMs: Long) {
        synchronized(lock) {
            silenced = false
            watch.start(atMs)
        }
        emit("mic.open", info.fields())
    }

    /** Logs a refusal to start so a `read <= 0` stall is distinguishable from a mic that never opened. */
    fun captureFailed(info: MicOpenInfo, reason: String) {
        emit("mic.open", info.fields() + mapOf("started" to false, "error" to reason))
        emit(
            "mic.close",
            mapOf("reason" to "start_failed", "chunks" to 0L, "bytes" to 0L, "duration_ms" to 0L),
        )
    }

    fun captureStopped(reason: String, atMs: Long) {
        val totals = watch.stop(atMs)
        synchronized(lock) { silenced = false }
        emit(
            "mic.close",
            mapOf(
                "reason" to reason,
                "chunks" to totals.chunks,
                "bytes" to totals.bytes,
                "duration_ms" to totals.durationMs,
            ),
        )
    }

    fun chunk(samples: FloatArray, atMs: Long): MicWatchEvent? {
        val event = watch.onChunk(samples, atMs) ?: return null
        emitWatchEvent(event)
        return event
    }

    /**
     * Logs a replacement `AudioRecord` for a capture that is still open, so the `mic.open` fields are
     * always followed by the restart line that explains why the session id changed.
     */
    fun reopened(info: MicOpenInfo, attempt: Int, atMs: Long) {
        synchronized(lock) {
            silenced = false
            watch.restart(atMs)
        }
        emit("mic.open", info.fields() + mapOf("reopened" to true, "attempt" to attempt))
    }

    /**
     * One line per restart attempt and per restart outcome. [code] is the `read` return value that
     * triggered it; `delay_ms` is the backoff that precedes the attempt.
     */
    fun restart(attempt: Int, maxAttempts: Int, delayMs: Long, code: Int, outcome: String) {
        emit(
            "mic.restart",
            buildMap {
                put("attempt", attempt)
                put("max_attempts", maxAttempts)
                put("delay_ms", delayMs)
                put("reason", "read_error")
                put("code", code)
                put("name", readErrorName(code))
                put("outcome", outcome)
            },
        )
    }

    fun tick(atMs: Long): MicWatchEvent.Stall? {
        val event = watch.onTick(atMs) ?: return null
        emitWatchEvent(event)
        return event
    }

    fun readError(code: Int): MicWatchEvent.ReadError {
        val event = watch.onReadError(code)
        emit(
            "mic.read_error",
            mapOf(
                "code" to event.code,
                "name" to readErrorName(event.code),
                "consecutive" to event.consecutive,
            ),
        )
        return event
    }

    /** Logs a transition of `AudioManager.AudioRecordingCallback.isClientSilenced`. */
    fun silencedChanged(value: Boolean, sessionId: Int?) {
        val changed = synchronized(lock) {
            if (silenced == value) false else {
                silenced = value
                true
            }
        }
        if (!changed) return
        emit(
            "mic.silenced",
            buildMap {
                put("silenced", value)
                sessionId?.let { put("audio_session_id", it) }
            },
        )
    }

    fun focusRequested(granted: Boolean) {
        emit(
            "focus.change",
            mapOf(
                "event" to "request",
                "result" to if (granted) "granted" else "denied",
                "held" to granted,
            ),
        )
    }

    fun focusCallback(change: PlatformFocusChange) {
        emit(
            "focus.change",
            mapOf(
                "event" to "callback",
                "change" to platformFocusChangeName(change),
                "effect" to if (focusLossEffect(change) == FocusLossEffect.StopAudio) "stop_audio" else "none",
            ),
        )
    }

    fun focusAbandoned() {
        emit("focus.change", mapOf("event" to "abandon", "held" to false))
    }

    private fun emitWatchEvent(event: MicWatchEvent) {
        when (event) {
            is MicWatchEvent.Stall -> emit(
                "mic.stall",
                mapOf("gap_ms" to event.gapMs, "chunks" to event.chunks),
            )
            is MicWatchEvent.Silent -> emit(
                "mic.silent",
                mapOf("silent" to true, "silent_ms" to event.silentMs, "chunks" to event.chunks),
            )
            is MicWatchEvent.Audible -> emit(
                "mic.silent",
                mapOf("silent" to false, "silent_ms" to event.silentMs),
            )
            is MicWatchEvent.ReadError -> Unit
        }
    }
}
