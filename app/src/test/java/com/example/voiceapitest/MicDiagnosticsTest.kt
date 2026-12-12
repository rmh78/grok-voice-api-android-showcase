package com.example.voiceapitest

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicDiagnosticsTest {
    private val json = Json

    @Test
    fun micOpenCarriesRecordStateSessionAndEffects() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.captureStarted(info(sessionId = 4711), atMs = 1_000L)

        val open = lines.single("mic.open")
        assertEquals(24_000L, open.long("sample_rate"))
        assertEquals("CHANNEL_IN_MONO", open.string("channels"))
        assertEquals("ENCODING_PCM_FLOAT", open.string("encoding"))
        assertEquals(9_600L, open.long("buffer_bytes"))
        assertEquals(4_800L, open.long("min_buffer_bytes"))
        assertEquals("VOICE_COMMUNICATION", open.string("audio_source"))
        assertEquals(4_711L, open.long("audio_session_id"))
        assertEquals("INITIALIZED", open.string("state"))
        assertEquals("RECORDING", open.string("recording_state"))
        val available = open.getValue("effects_available").jsonObject
        assertEquals("true", available.getValue("AcousticEchoCanceler").jsonPrimitive.content)
        assertEquals("false", available.getValue("NoiseSuppressor").jsonPrimitive.content)
        assertEquals(
            listOf("AcousticEchoCanceler"),
            open.getValue("effects_attached").jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun micOpenLogsRedactedFieldsThroughTheSessionLogger() {
        val recorder = SessionRecorder()
        recorder.logger.start(24_000)
        val diagnostics = MicDiagnostics(emit = recorder.logger::log)
        diagnostics.captureStarted(info(sessionId = 12), atMs = 0L)
        recorder.logger.flush()

        val open = recorder.lines().single { it.string("kind") == "mic.open" }
        assertEquals(24_000L, open.long("sample_rate"))
        assertEquals(12L, open.long("audio_session_id"))
        assertFalse(open.containsKey("token"))
    }

    @Test
    fun micCloseReportsReasonChunksBytesAndDuration() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.captureStarted(info(), atMs = 1_000L)
        diagnostics.chunk(FloatArray(8) { 0.5f }, atMs = 1_100L)
        diagnostics.chunk(FloatArray(8) { 0.5f }, atMs = 1_200L)
        diagnostics.captureStopped("stop", atMs = 2_000L)

        val close = lines.single("mic.close")
        assertEquals("stop", close.string("reason"))
        assertEquals(2L, close.long("chunks"))
        assertEquals(32L, close.long("bytes"))
        assertEquals(1_000L, close.long("duration_ms"))
    }

    @Test
    fun micCloseAfterAFailedStartNamesTheReason() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.captureFailed(info(), "IllegalStateException")

        assertEquals("false", lines.single("mic.open").getValue("started").jsonPrimitive.content)
        assertEquals(
            "IllegalStateException",
            lines.single("mic.open").string("error"),
        )
        assertEquals("start_failed", lines.single("mic.close").string("reason"))
    }

    @Test
    fun readErrorNamesEveryRecordCodeAndCountsConsecutiveFailures() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.captureStarted(info(), atMs = 0L)

        diagnostics.readError(-3)
        diagnostics.readError(-2)
        diagnostics.readError(-6)
        diagnostics.readError(0)

        val errors = lines.filter("mic.read_error")
        assertEquals(listOf(-3L, -2L, -6L, 0L), errors.map { it.long("code") })
        assertEquals(
            listOf(
                "ERROR_INVALID_OPERATION",
                "ERROR_BAD_VALUE",
                "ERROR_DEAD_OBJECT",
                "NO_DATA",
            ),
            errors.map { it.string("name") },
        )
        assertEquals(listOf(1L, 2L, 3L, 4L), errors.map { it.long("consecutive") })
    }

    @Test
    fun aGoodChunkResetsTheConsecutiveErrorCount() {
        val diagnostics = MicDiagnostics(emit = { _, _ -> })
        diagnostics.captureStarted(info(), atMs = 0L)
        assertEquals(1, diagnostics.readError(-3).consecutive)
        diagnostics.chunk(FloatArray(4) { 0.25f }, atMs = 100L)
        assertEquals(1, diagnostics.readError(-3).consecutive)
    }

    @Test
    fun stallIsLoggedOnceWhenReadsStopForMoreThanSevenHundredFiftyMilliseconds() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.captureStarted(info(), atMs = 0L)
        diagnostics.chunk(FloatArray(8) { 0.4f }, atMs = 100L)

        assertNull(diagnostics.tick(atMs = 800L))
        val stall = diagnostics.tick(atMs = 900L)
        assertEquals(800L, stall?.gapMs)
        assertEquals(1L, stall?.chunks)

        assertNull(diagnostics.tick(atMs = 1_100L))
        assertNull(diagnostics.tick(atMs = 2_400L))
        assertEquals(1, lines.filter("mic.stall").size)

        val repeated = diagnostics.tick(atMs = 2_900L)
        assertEquals(2_800L, repeated?.gapMs)
        assertEquals(2, lines.filter("mic.stall").size)
    }

    @Test
    fun aChunkAfterAStallClearsTheStallAndTheNextGapIsLoggedImmediately() {
        val diagnostics = MicDiagnostics(emit = { _, _ -> })
        diagnostics.captureStarted(info(), atMs = 0L)
        assertEquals(800L, diagnostics.tick(atMs = 800L)?.gapMs)
        diagnostics.chunk(FloatArray(8) { 0.4f }, atMs = 1_000L)
        assertEquals(800L, diagnostics.tick(atMs = 1_800L)?.gapMs)
    }

    @Test
    fun aStallIsNeverLoggedWithoutAnActiveCapture() {
        val diagnostics = MicDiagnostics(emit = { _, _ -> })
        assertNull(diagnostics.tick(atMs = 5_000L))
        diagnostics.captureStarted(info(), atMs = 0L)
        diagnostics.captureStopped("stop", atMs = 10L)
        assertNull(diagnostics.tick(atMs = 9_000L))
    }

    @Test
    fun digitalZeroPcmBecomesSilentAfterTwoSecondsAndClearsOnAudio() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.captureStarted(info(), atMs = 0L)

        assertNull(diagnostics.chunk(FloatArray(8) { 0f }, atMs = 100L))
        assertNull(diagnostics.chunk(FloatArray(8) { 0f }, atMs = 1_900L))
        val silent = diagnostics.chunk(FloatArray(8) { 0f }, atMs = 2_100L)
        assertEquals(MicWatchEvent.Silent(silentMs = 2_000L, chunks = 3), silent)
        assertNull(diagnostics.chunk(FloatArray(8) { 0f }, atMs = 2_200L))

        val audible = diagnostics.chunk(FloatArray(8) { 0.2f }, atMs = 2_500L)
        assertEquals(MicWatchEvent.Audible(silentMs = 2_400L), audible)
        assertEquals(1, lines.filter("mic.silent").count { it.string("silent") == "true" })
        assertEquals(1, lines.filter("mic.silent").count { it.string("silent") == "false" })
    }

    @Test
    fun silenceIsLoggedOncePerEpisodeAndReArmsAfterAudioResumes() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.captureStarted(info(), atMs = 0L)
        repeat(10) { step ->
            diagnostics.chunk(FloatArray(4) { 0f }, atMs = step * 500L)
        }
        diagnostics.chunk(FloatArray(4) { 0.3f }, atMs = 5_000L)
        diagnostics.chunk(FloatArray(4) { 0f }, atMs = 5_100L)
        repeat(6) { step ->
            diagnostics.chunk(FloatArray(4) { 0f }, atMs = 5_600L + step * 500L)
        }

        val transitions = lines.filter("mic.silent")
        assertEquals(listOf("true", "false", "true"), transitions.map { it.string("silent") })
    }

    @Test
    fun silencedTransitionsAreLoggedOncePerChange() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.captureStarted(info(), atMs = 0L)

        diagnostics.silencedChanged(true, 17)
        diagnostics.silencedChanged(true, 17)
        diagnostics.silencedChanged(false, 17)
        diagnostics.silencedChanged(false, 17)

        val transitions = lines.filter("mic.silenced")
        assertEquals(listOf("true", "false"), transitions.map { it.string("silenced") })
        assertEquals(17L, transitions[0].long("audio_session_id"))
    }

    @Test
    fun focusChangeLogsRequestResultCallbackAndAbandonment() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)

        diagnostics.focusRequested(true)
        diagnostics.focusRequested(false)
        diagnostics.focusCallback(PlatformFocusChange.Loss)
        diagnostics.focusCallback(PlatformFocusChange.LossTransient)
        diagnostics.focusCallback(PlatformFocusChange.Duck)
        diagnostics.focusCallback(PlatformFocusChange.Gain)
        diagnostics.focusAbandoned()

        val focus = lines.filter("focus.change")
        assertEquals(
            listOf("granted", "denied"),
            focus.filter { it.string("event") == "request" }.map { it.string("result") },
        )
        assertEquals(
            listOf(
                "AUDIOFOCUS_LOSS",
                "AUDIOFOCUS_LOSS_TRANSIENT",
                "AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK",
                "AUDIOFOCUS_GAIN",
            ),
            focus.filter { it.string("event") == "callback" }.map { it.string("change") },
        )
        assertEquals(
            listOf("stop_audio", "stop_audio", "none", "none"),
            focus.filter { it.string("event") == "callback" }.map { it.string("effect") },
        )
        assertEquals("false", focus.last().getValue("held").jsonPrimitive.content)
    }

    @Test
    fun focusRequestReflectsWhetherFocusIsHeld() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        diagnostics.focusRequested(true)
        diagnostics.focusRequested(false)
        assertEquals(
            listOf("true", "false"),
            lines.filter("focus.change").map { it.getValue("held").jsonPrimitive.content },
        )
    }

    @Test
    fun coordinatorLogsRequestGrantDenyAndAbandon() {
        val lines = Recorder()
        val diagnostics = MicDiagnostics(emit = lines::emit)
        val focus = object : AudioFocusDiagnostics {
            override fun focusRequested(granted: Boolean) = diagnostics.focusRequested(granted)
            override fun focusAbandoned() = diagnostics.focusAbandoned()
        }
        var grant = true
        val platform = object : AudioFocusPlatform {
            override fun request(): Boolean = grant
            override fun abandon() = Unit
        }
        val coordinator = AudioFocusCoordinator(platform, diagnostics = focus)

        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        grant = false
        coordinator.onSignal(AudioFocusSignal.SessionEnded)
        coordinator.onSignal(AudioFocusSignal.SessionStarted)
        coordinator.onSignal(AudioFocusSignal.SessionEnded)

        val focusLines = lines.filter("focus.change")
        assertEquals(
            listOf("request", "abandon", "request"),
            focusLines.map { it.string("event") },
        )
        assertEquals("granted", focusLines[0].string("result"))
        assertEquals("denied", focusLines[2].string("result"))
    }

    @Test
    fun readErrorNamesCoverTheAndroidConstants() {
        assertEquals("NO_DATA", readErrorName(0))
        assertEquals("ERROR", readErrorName(-1))
        assertEquals("ERROR_BAD_VALUE", readErrorName(-2))
        assertEquals("ERROR_INVALID_OPERATION", readErrorName(-3))
        assertEquals("ERROR_DEAD_OBJECT", readErrorName(-6))
        assertEquals("ERROR_-9", readErrorName(-9))
    }

    @Test
    fun recordStateNamesCoverTheAndroidConstants() {
        assertEquals("UNINITIALIZED", audioRecordStateName(0))
        assertEquals("INITIALIZED", audioRecordStateName(1))
        assertEquals("STOPPED", audioRecordingStateName(1))
        assertEquals("RECORDING", audioRecordingStateName(3))
    }

    @Test
    fun micFieldsSurviveTheRedactorUnchanged() {
        val recorder = SessionRecorder()
        val diagnostics = MicDiagnostics(emit = recorder.logger::log)
        diagnostics.captureStarted(info(), atMs = 0L)
        diagnostics.readError(-3)
        diagnostics.tick(atMs = 5_000L)
        recorder.logger.flush()

        val kinds = recorder.lines().map { it.string("kind") }
        assertTrue(kinds.contains("mic.open"))
        assertTrue(kinds.contains("mic.read_error"))
        assertTrue(kinds.contains("mic.stall"))
        val open = recorder.lines().single { it.string("kind") == "mic.open" }
        assertEquals(24_000L, open.long("sample_rate"))
    }

    private fun info(sessionId: Int = 3) = MicOpenInfo(
        sampleRate = 24_000,
        channels = "CHANNEL_IN_MONO",
        encoding = "ENCODING_PCM_FLOAT",
        bufferBytes = 9_600,
        minBufferBytes = 4_800,
        audioSource = "VOICE_COMMUNICATION",
        sessionId = sessionId,
        state = "INITIALIZED",
        recordingState = "RECORDING",
        effectsAvailable = mapOf(
            "AcousticEchoCanceler" to true,
            "NoiseSuppressor" to false,
            "AutomaticGainControl" to true,
        ),
        effectsAttached = listOf("AcousticEchoCanceler"),
    )

    private inner class Recorder {
        val entries = mutableListOf<Pair<String, Map<String, Any?>>>()

        fun emit(kind: String, fields: Map<String, Any?>) {
            entries.add(kind to fields)
        }

        fun filter(kind: String): List<JsonObject> = entries
            .filter { it.first == kind }
            .map { (_, fields) -> render(fields) }

        fun single(kind: String): JsonObject = filter(kind).single()

        private fun render(fields: Map<String, Any?>): JsonObject =
            json.parseToJsonElement(encode(fields)).jsonObject

        private fun encode(fields: Map<String, Any?>): String {
            val builder = StringBuilder("{")
            var first = true
            for ((key, value) in fields) {
                if (!first) builder.append(',')
                first = false
                builder.append('"').append(key).append("\":").append(encodeValue(value))
            }
            return builder.append('}').toString()
        }

        private fun encodeValue(value: Any?): String = when (value) {
            null -> "null"
            is Boolean -> value.toString()
            is Number -> value.toString()
            is String -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            is Map<*, *> -> encode(value.entries.associate { it.key.toString() to it.value })
            is Iterable<*> -> value.joinToString(",", "[", "]") { encodeValue(it) }
            else -> "\"$value\""
        }
    }

    private inner class SessionRecorder {
        val directory = java.nio.file.Files.createTempDirectory("mic-log").toFile()
        var now = 1_000L
        val logger = DebugVoiceSessionLogger(
            directory = directory,
            clock = { now },
            sessionIds = { "abcd1234" },
            scheduler = SilentScheduler(),
        )

        fun lines(): List<JsonObject> {
            val file = java.io.File(directory, "abcd1234.ndjson")
            if (!file.isFile) return emptyList()
            return file.readLines()
                .filter { it.isNotBlank() }
                .map { json.parseToJsonElement(it).jsonObject }
        }

    }

    private class SilentScheduler : FlushScheduler {
        override fun schedule(delayMs: Long, task: () -> Unit) = Unit

        override fun cancel() = Unit
    }

    private fun JsonObject.string(name: String): String = getValue(name).jsonPrimitive.content

    private fun JsonObject.long(name: String): Long = getValue(name).jsonPrimitive.content.toLong()
}
