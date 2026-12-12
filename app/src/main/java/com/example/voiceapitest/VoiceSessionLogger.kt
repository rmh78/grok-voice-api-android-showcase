package com.example.voiceapitest

import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

internal interface VoiceSessionLogger {
    val sessionId: String?
        get() = null

    fun start(targetRate: Int) = Unit

    fun log(kind: String, fields: Map<String, Any?> = emptyMap()) = Unit

    fun recordInput(samples: FloatArray) = Unit

    fun flushInput() = Unit

    fun markSpeechStopped() = Unit

    fun markResponseCreated(underrunCount: Int) = Unit

    fun recordOutputDelta(byteCount: Int, underrunCount: Int) = Unit

    fun markSilenced(silenced: Boolean) = Unit

    fun finishOutput(underrunCount: Int) = Unit

    fun stop(by: String, underrunCount: Int) = Unit

    fun flush() = Unit

    fun close() = Unit
}

internal object NoOpVoiceSessionLogger : VoiceSessionLogger

internal fun voiceSessionLogger(filesDir: File, debug: Boolean): VoiceSessionLogger {
    if (!debug) return NoOpVoiceSessionLogger
    return DebugVoiceSessionLogger(File(filesDir, VOICE_LOG_DIR))
}

internal fun voiceStatus(text: String, sessionId: String?): String =
    if (sessionId == null) text else "$text · session $sessionId"

internal fun voiceError(text: String, sessionId: String?): String =
    if (sessionId == null) text else "$text (voice session $sessionId)"

internal fun newVoiceSessionId(): String =
    UUID.randomUUID().toString().replace("-", "").substring(0, 8)

internal fun decodedBase64Length(value: String): Int {
    if (value.isEmpty()) return 0
    val padding = when {
        value.endsWith("==") -> 2
        value.endsWith("=") -> 1
        else -> 0
    }
    return ((value.length * 3) / 4 - padding).coerceAtLeast(0)
}

internal interface FlushScheduler {
    fun schedule(delayMs: Long, task: () -> Unit)

    fun cancel()
}

internal class ExecutorFlushScheduler : FlushScheduler {
    private val executor = lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "voice-session-log").apply { isDaemon = true }
        }
    }

    override fun schedule(delayMs: Long, task: () -> Unit) {
        executor.value.schedule(task, delayMs, TimeUnit.MILLISECONDS)
    }

    override fun cancel() {
        if (executor.isInitialized()) {
            executor.value.shutdownNow()
        }
    }
}

internal class DebugVoiceSessionLogger(
    private val directory: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sessionIds: () -> String = { newVoiceSessionId() },
    private val scheduler: FlushScheduler = ExecutorFlushScheduler(),
    private val flushIntervalMs: Long = FLUSH_INTERVAL_MS,
    private val flushEvery: Int = FLUSH_EVERY,
    private val lineLimit: Int = LINE_LIMIT,
) : VoiceSessionLogger {
    private val lock = Any()
    private val buffer = ArrayList<String>(flushEvery)
    private val input = AudioInputWindow()
    private var startedAt = 0L
    private var sampleRate = AudioStreamManager.SAMPLE_RATE
    private var flushArmed = false
    private var speechStoppedAt: Long? = null
    private var output = OutputTurn()
    private var silenced = false

    override var sessionId: String? = null
        private set

    override fun start(targetRate: Int) {
        guarded {
            val at = clock()
            val previous = synchronized(lock) {
                val drained = drainLocked()
                sampleRate = if (targetRate > 0) targetRate else AudioStreamManager.SAMPLE_RATE
                input.reset()
                speechStoppedAt = null
                silenced = false
                output = OutputTurn()
                sessionId = acceptSessionId(sessionIds())
                startedAt = at
                drained
            }
            if (previous != null) write(previous)
            emit("start", mapOf("target_rate" to sampleRate), at)
        }
    }

    override fun log(kind: String, fields: Map<String, Any?>) {
        guarded { emit(kind, fields, clock()) }
    }

    override fun recordInput(samples: FloatArray) {
        guarded {
            val at = clock()
            val closed = synchronized(lock) {
                ensureSessionLocked(at)
                input.add(samples, at, silenced)
            }
            if (closed != null) emit("audio.in", closed, at)
        }
    }

    override fun markSilenced(silenced: Boolean) {
        guarded {
            synchronized(lock) {
                this.silenced = silenced
                input.markSilenced(silenced)
            }
        }
    }

    override fun flushInput() {
        guarded {
            val at = clock()
            val closed = synchronized(lock) { input.flush() }
            if (closed != null) emit("audio.in", closed, at)
        }
    }

    override fun markSpeechStopped() {
        guarded {
            val at = clock()
            synchronized(lock) { speechStoppedAt = at }
        }
    }

    override fun markResponseCreated(underrunCount: Int) {
        guarded {
            val at = clock()
            val prior = synchronized(lock) {
                ensureSessionLocked(at)
                val finished = output.finish(at, underrunCount, sampleRate)
                output.open(at, underrunCount)
                finished
            }
            if (prior != null) emit("audio.out", prior, at)
        }
    }

    override fun recordOutputDelta(byteCount: Int, underrunCount: Int) {
        guarded {
            val at = clock()
            val first = synchronized(lock) {
                ensureSessionLocked(at)
                output.delta(byteCount, underrunCount, at, speechStoppedAt)
            }
            if (first != null) emit("audio.out.first", first, at)
        }
    }

    override fun finishOutput(underrunCount: Int) {
        guarded {
            val at = clock()
            val summary = synchronized(lock) { output.finish(at, underrunCount, sampleRate) }
            if (summary != null) emit("audio.out", summary, at)
        }
    }

    override fun stop(by: String, underrunCount: Int) {
        guarded {
            val at = clock()
            val inputSummary: Map<String, Any?>?
            val outputSummary: Map<String, Any?>?
            synchronized(lock) {
                inputSummary = input.flush()
                outputSummary = output.finish(at, underrunCount, sampleRate)
            }
            if (inputSummary != null) emit("audio.in", inputSummary, at)
            if (outputSummary != null) emit("audio.out", outputSummary, at)
            emit("stop", mapOf("by" to by), at)
            flush()
        }
    }

    override fun flush() {
        guarded {
            val pending = synchronized(lock) { drainLocked() } ?: return@guarded
            write(pending)
        }
    }

    override fun close() {
        guarded {
            flushInput()
            flush()
            scheduler.cancel()
        }
    }

    private fun emit(kind: String, fields: Map<String, Any?>, atMs: Long) {
        val line = synchronized(lock) {
            ensureSessionLocked(atMs)
            if (sessionId == null) return@synchronized null
            serialize(kind, redactFields(fields), atMs, startedAt)
        } ?: return
        enqueue(line)
    }

    private fun ensureSessionLocked(atMs: Long) {
        if (sessionId != null) return
        sessionId = acceptSessionId(sessionIds())
        startedAt = atMs
    }

    private fun enqueue(line: String) {
        if (line.length > lineLimit) return
        val flushNow: Boolean
        val arm: Boolean
        synchronized(lock) {
            if (sessionId == null) return
            buffer.add(line)
            flushNow = buffer.size >= flushEvery
            arm = !flushNow && !flushArmed
            if (arm) flushArmed = true
        }
        if (flushNow) flush()
        if (!arm) return
        try {
            scheduler.schedule(flushIntervalMs) {
                synchronized(lock) { flushArmed = false }
                flush()
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun drainLocked(): PendingWrite? {
        val id = sessionId ?: return null
        if (buffer.isEmpty()) return null
        val payload = buffer.joinToString(separator = "\n", postfix = "\n")
        buffer.clear()
        return PendingWrite(id, payload)
    }

    private fun write(pending: PendingWrite) {
        try {
            if (!SESSION_ID.matches(pending.sessionId)) return
            if (!directory.isDirectory && !directory.mkdirs()) return
            FileOutputStream(File(directory, "${pending.sessionId}.ndjson"), true).use { stream ->
                stream.write(pending.payload.toByteArray(Charsets.UTF_8))
            }
        } catch (_: Exception) {
        }
    }

    private class PendingWrite(val sessionId: String, val payload: String)
}

private class AudioInputWindow(
    private val windowMs: Long = INPUT_WINDOW_MS,
) {
    private var origin: Long? = null
    private var chunks = 0
    private var bytes = 0
    private var samples = 0
    private var rmsMax = 0.0
    private var rmsWeighted = 0.0
    private var zeroChunks = 0
    private var maxReadGapMs = 0L
    private var lastChunkAt: Long? = null
    private var silenced = false

    fun add(pcm: FloatArray, atMs: Long, silenced: Boolean): Map<String, Any?>? {
        if (pcm.isEmpty()) return null
        val start = origin
        if (start != null && atMs - start >= windowMs && chunks > 0) {
            val closed = snapshot()
            reset(atMs)
            accumulate(pcm, atMs, silenced)
            return closed
        }
        if (origin == null) origin = atMs
        accumulate(pcm, atMs, silenced)
        return null
    }

    fun markSilenced(silenced: Boolean) {
        this.silenced = silenced
    }

    fun flush(): Map<String, Any?>? {
        if (chunks == 0) return null
        val closed = snapshot()
        reset(null)
        return closed
    }

    fun reset() {
        reset(null)
    }

    private fun reset(atMs: Long?) {
        origin = atMs
        chunks = 0
        bytes = 0
        samples = 0
        rmsMax = 0.0
        rmsWeighted = 0.0
        zeroChunks = 0
        maxReadGapMs = 0L
        lastChunkAt = null
    }

    private fun accumulate(pcm: FloatArray, atMs: Long, silenced: Boolean) {
        val level = rms(pcm)
        val count = pcm.size
        chunks += 1
        samples += count
        bytes += count * 2
        if (level > rmsMax) rmsMax = level
        rmsWeighted += level * count
        if (level == 0.0) zeroChunks += 1
        lastChunkAt?.let { previous ->
            val gap = (atMs - previous).coerceAtLeast(0)
            if (gap > maxReadGapMs) maxReadGapMs = gap
        }
        if (silenced) this.silenced = true
        lastChunkAt = atMs
    }

    private fun snapshot(): Map<String, Any?> {
        val average = if (samples == 0) 0.0 else rmsWeighted / samples
        return mapOf(
            "chunks" to chunks,
            "bytes" to bytes,
            "rms_max" to rmsMax,
            "rms_avg" to average,
            "zero_chunks" to zeroChunks,
            "non_zero_chunks" to (chunks - zeroChunks),
            "max_read_gap_ms" to maxReadGapMs,
            "silenced" to silenced,
        )
    }
}

private class OutputTurn {
    private var open = false
    private var createdAt: Long? = null
    private var deltas = 0
    private var bytes = 0
    private var firstAt: Long? = null
    private var lastAt: Long? = null
    private var maxGap = 0L
    private var underrunBase = 0

    fun open(atMs: Long, underrunCount: Int) {
        open = true
        createdAt = atMs
        deltas = 0
        bytes = 0
        firstAt = null
        lastAt = null
        maxGap = 0L
        underrunBase = underrunCount
    }

    fun delta(
        byteCount: Int,
        underrunCount: Int,
        atMs: Long,
        speechStoppedAt: Long?,
    ): Map<String, Any?>? {
        if (!open) open(atMs, underrunCount)
        val previous = lastAt
        if (previous != null) {
            val gap = (atMs - previous).coerceAtLeast(0)
            if (gap > maxGap) maxGap = gap
        } else {
            firstAt = atMs
        }
        lastAt = atMs
        deltas += 1
        bytes += byteCount
        if (deltas != 1) return null
        return buildMap {
            put("bytes", byteCount)
            createdAt?.let { put("since_response_created_ms", atMs - it) }
            speechStoppedAt?.let { put("since_speech_stopped_ms", atMs - it) }
        }
    }

    fun finish(atMs: Long, underrunCount: Int, sampleRate: Int): Map<String, Any?>? {
        if (!open) return null
        open = false
        val origin = firstAt ?: createdAt ?: atMs
        return mapOf(
            "deltas" to deltas,
            "bytes" to bytes,
            "audio_ms" to pcm16Millis(bytes, sampleRate),
            "wall_ms" to (atMs - origin).coerceAtLeast(0),
            "max_gap_ms" to maxGap,
            "underruns" to (underrunCount - underrunBase).coerceAtLeast(0),
        )
    }
}

private fun rms(samples: FloatArray): Double {
    if (samples.isEmpty()) return 0.0
    var sum = 0.0
    for (sample in samples) sum += sample * sample
    return sqrt(sum / samples.size)
}

private fun pcm16Millis(bytes: Int, sampleRate: Int): Long {
    if (sampleRate <= 0 || bytes <= 0) return 0
    return (bytes / 2) * 1_000L / sampleRate
}

private fun acceptSessionId(raw: String): String? =
    if (SESSION_ID.matches(raw)) raw else null

private fun redactFields(fields: Map<String, Any?>): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>(fields.size)
    for ((key, value) in fields) {
        if (key == "t" || key == "ts" || key == "kind") continue
        out[key] = if (isSecretKey(key)) REDACTED else redactLogValue(value, depth = 1)
    }
    return out
}

private fun redactLogValue(value: Any?, depth: Int): Any? {
    if (depth > MAX_DEPTH) return DEPTH_MARKER
    return when (value) {
        null -> null
        is String -> redactString(value)
        is Boolean -> value
        is Byte, is Short, is Int, is Long -> (value as Number).toLong()
        is Float -> value.toDouble()
        is Double -> value
        is Map<*, *> -> redactMap(value, depth)
        is Iterable<*> -> redactList(value, depth)
        is Array<*> -> redactList(value.asList(), depth)
        else -> redactString(value.toString())
    }
}

private fun redactMap(value: Map<*, *>, depth: Int): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>(value.size)
    for ((key, child) in value) {
        val name = key?.toString() ?: "null"
        out[name] = if (isSecretKey(name)) REDACTED else redactLogValue(child, depth + 1)
    }
    return out
}

private fun redactList(values: Iterable<*>, depth: Int): List<Any?> =
    values.take(MAX_ARRAY).map { redactLogValue(it, depth + 1) }

private fun redactString(value: String): String {
    if (isRawAudio(value)) return REDACTED
    val scrubbed = value
        .replace(BEARER, REDACTED)
        .replace(XAI_KEY, REDACTED)
        .replace(ASSIGNED_SECRET, REDACTED)
    if (scrubbed.length <= MAX_STRING) return scrubbed
    return scrubbed.take(MAX_STRING) + "…[${scrubbed.length} chars]"
}

private fun isSecretKey(name: String): Boolean {
    val canonical = name.lowercase().replace("-", "_")
    return canonical in SECRET_KEYS
}

private fun isRawAudio(value: String): Boolean {
    if (value.length < RAW_AUDIO_MIN) return false
    for (character in value) {
        val audioChar = character in 'A'..'Z' ||
            character in 'a'..'z' ||
            character in '0'..'9' ||
            character == '+' ||
            character == '/' ||
            character == '='
        if (!audioChar) return false
    }
    return true
}

private fun serialize(
    kind: String,
    fields: Map<String, Any?>,
    atMs: Long,
    startedAt: Long,
): String {
    val builder = StringBuilder()
    builder.append("{\"t\":").append(atMs - startedAt)
    builder.append(",\"ts\":").append(atMs)
    builder.append(",\"kind\":").append(jsonString(kind))
    for ((key, value) in fields) {
        builder.append(',').append(jsonString(key)).append(':').append(jsonValue(value))
    }
    builder.append('}')
    return builder.toString()
}

private fun jsonValue(value: Any?): String = when (value) {
    null -> "null"
    is String -> jsonString(value)
    is Boolean -> if (value) "true" else "false"
    is Byte, is Short, is Int, is Long -> (value as Number).toLong().toString()
    is Float, is Double -> jsonNumber((value as Number).toDouble())
    is Map<*, *> -> jsonObject(value)
    is Iterable<*> -> jsonArray(value)
    is Array<*> -> jsonArray(value.asList())
    else -> jsonString(value.toString())
}

private fun jsonObject(value: Map<*, *>): String {
    val builder = StringBuilder()
    builder.append('{')
    var first = true
    for ((key, child) in value) {
        if (!first) builder.append(',')
        first = false
        builder.append(jsonString(key?.toString() ?: "null"))
        builder.append(':')
        builder.append(jsonValue(child))
    }
    builder.append('}')
    return builder.toString()
}

private fun jsonArray(values: Iterable<*>): String {
    val builder = StringBuilder()
    builder.append('[')
    var first = true
    for (value in values) {
        if (!first) builder.append(',')
        first = false
        builder.append(jsonValue(value))
    }
    builder.append(']')
    return builder.toString()
}

private fun jsonString(value: String): String {
    val builder = StringBuilder(value.length + 2)
    builder.append('"')
    for (character in value) {
        when (character) {
            '"' -> builder.append("\\\"")
            '\\' -> builder.append("\\\\")
            '\n' -> builder.append("\\n")
            '\r' -> builder.append("\\r")
            '\t' -> builder.append("\\t")
            else -> if (character.code < 0x20) {
                builder.append("\\u").append("%04x".format(character.code))
            } else {
                builder.append(character)
            }
        }
    }
    builder.append('"')
    return builder.toString()
}

private fun jsonNumber(value: Double): String {
    if (value.isNaN() || value.isInfinite()) return "null"
    val trimmed = String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')
    return if (trimmed.isEmpty() || trimmed == "-") "0" else trimmed
}

private inline fun guarded(body: () -> Unit) {
    try {
        body()
    } catch (_: Exception) {
    }
}

private const val VOICE_LOG_DIR = "voice-logs"
private const val FLUSH_INTERVAL_MS = 1_000L
private const val FLUSH_EVERY = 200
private const val LINE_LIMIT = 16_000
private const val INPUT_WINDOW_MS = 2_000L
private const val MAX_DEPTH = 4
private const val MAX_ARRAY = 50
private const val MAX_STRING = 400
private const val RAW_AUDIO_MIN = 64
private const val REDACTED = "[redacted]"
private const val DEPTH_MARKER = "[depth]"

private val SESSION_ID = Regex("^[a-z0-9]{4,64}$")
private val BEARER = Regex("(?i)bearer\\s+\\S+")
private val XAI_KEY = Regex("xai-[A-Za-z0-9_\\-]{8,}")
private val ASSIGNED_SECRET = Regex(
    "(?i)(api[_-]?key|access[_-]?token|authorization|password)\\s*[=:]\\s*\\S+",
)
private val SECRET_KEYS = setOf(
    "authorization",
    "token",
    "api_key",
    "apikey",
    "secret",
    "password",
    "access_token",
    "bearer",
    "x_api_key",
    "client_secret",
    "xai_api_key",
)
