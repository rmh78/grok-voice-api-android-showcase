package com.example.voiceapitest

import com.example.voiceapitest.protocol.ServerEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class VoiceSessionLoggerTest {
    private val json = Json

    @Test
    fun sessionIdIsEightLowerHex() {
        repeat(20) {
            val id = newVoiceSessionId()
            assertTrue(id, Regex("^[a-f0-9]{8}$").matches(id))
        }
    }

    @Test
    fun redactsSecretsDepthArraysAndLongStrings() = withTempDir { dir ->
        val logger = logger(dir, clock = { 1_000L })
        val audio = "A".repeat(80)
        val token = "live-token-value"
        val apiKey = "xai-abcdefghijklmnopqrstuvwxyz"
        val longText = "hello " + "w".repeat(395)
        val nested = mapOf(
            "l1" to mapOf(
                "l2" to mapOf(
                    "l3" to mapOf(
                        "l4" to mapOf(
                            "l5" to "hidden-leaf",
                        ),
                    ),
                ),
            ),
        )
        logger.log(
            "server",
            mapOf(
                "type" to "error",
                "authorization" to "Bearer $token",
                "api_key" to apiKey,
                "audio" to audio,
                "payload" to audio,
                "note" to "prefix Bearer $token suffix",
                "long" to longText,
                "nested" to nested,
                "items" to (0 until 51).map { "item-$it" },
            ),
        )
        logger.flush()

        val text = logFile(dir).readText()
        assertFalse(text.contains(token))
        assertFalse(text.contains(apiKey))
        assertFalse(text.contains(audio))
        assertFalse(text.contains("hidden-leaf"))
        assertFalse(text.contains("item-50"))
        assertTrue(text.contains("item-49"))
        assertTrue(text.contains("[redacted]"))
        assertTrue(text.contains("[depth]"))
        assertTrue(text.contains("…[401 chars]"))
        assertFalse(text.contains("w".repeat(395)))

        val items = lines(logFile(dir)).single().getValue("items").jsonArray
        assertEquals(50, items.size)
    }

    @Test
    fun writesNdjsonAndFlushesOnTimerOrBatch() = withTempDir { dir ->
        var now = 5_000L
        val scheduler = ManualFlushScheduler()
        val logger = logger(dir, clock = { now }, scheduler = scheduler)
        logger.log("ws.connecting")
        assertFalse(logFile(dir).exists())
        assertEquals(1_000L, scheduler.delayMs)

        now = 5_250L
        logger.log("ws.open", mapOf("ms" to 250))
        scheduler.fire()

        val written = lines(logFile(dir))
        assertEquals(listOf("ws.connecting", "ws.open"), written.map { it.string("kind") })
        assertEquals(0L, written[0].longValue("t"))
        assertEquals(5_000L, written[0].longValue("ts"))
        assertEquals(250L, written[1].longValue("t"))
        assertEquals(5_250L, written[1].longValue("ts"))
        assertEquals(250L, written[1].longValue("ms"))

        val batched = logger(dir, clock = { 0L }, sessionId = "batch123")
        repeat(200) { index ->
            batched.log("server", mapOf("type" to "ping", "n" to index))
        }
        val batchLines = lines(File(dir, "batch123.ndjson"))
        assertEquals(200, batchLines.size)
        assertEquals("server", batchLines.first().string("kind"))
        assertEquals(0L, batchLines.first().longValue("n"))
        assertEquals(199L, batchLines.last().longValue("n"))
    }

    @Test
    fun dropsLinesOverSixteenThousandChars() = withTempDir { dir ->
        val logger = logger(dir, clock = { 5_000L })
        logger.log("kept", mapOf("name" to "visible"))
        logger.log("bulk", mapOf("items" to List(50) { "a ".repeat(200) }))
        logger.flush()

        val text = logFile(dir).readText()
        assertTrue(text.contains("\"kind\":\"kept\""))
        assertFalse(text.contains("\"kind\":\"bulk\""))
        assertFalse(text.contains("a ".repeat(200)))
        assertEquals(1, lines(logFile(dir)).size)
    }

    @Test
    fun swallowsIoErrors() = withTempDir { dir ->
        val blocker = File(dir, "not-a-directory")
        blocker.writeText("blocked")
        val logger = DebugVoiceSessionLogger(
            directory = blocker,
            clock = { 0L },
            sessionIds = { "abcd1234" },
            scheduler = ManualFlushScheduler(),
        )
        logger.start(24_000)
        logger.log("server", mapOf("type" to "ping"))
        logger.recordInput(floatArrayOf(0.25f))
        logger.stop("client", 0)
        logger.flush()
        logger.close()
        assertTrue(blocker.isFile)
    }

    @Test
    fun rejectsSessionIdsThatAreNotSafeFileNames() = withTempDir { dir ->
        val logger = DebugVoiceSessionLogger(
            directory = dir,
            clock = { 0L },
            sessionIds = { "../evil" },
            scheduler = ManualFlushScheduler(),
        )
        logger.start(24_000)
        logger.log("server", mapOf("type" to "ping"))
        logger.flush()
        logger.close()
        assertNull(logger.sessionId)
        assertTrue(dir.walkTopDown().none { it.isFile })
    }

    @Test
    fun aggregatesTwoSecondInputWindows() = withTempDir { dir ->
        var now = 10_000L
        val logger = logger(dir, clock = { now })
        logger.start(24_000)
        logger.recordInput(FloatArray(4) { 0f })
        now = 10_500L
        logger.recordInput(FloatArray(4) { 0.5f })
        now = 12_000L
        logger.recordInput(FloatArray(4) { 0f })
        now = 13_000L
        logger.stop("client", 0)

        val windows = lines(logFile(dir)).filter { it.string("kind") == "audio.in" }
        assertEquals(2, windows.size)
        assertEquals(2L, windows[0].longValue("chunks"))
        assertEquals(16L, windows[0].longValue("bytes"))
        assertEquals(0.5, windows[0].doubleValue("rms_max"), 0.0001)
        assertEquals(0.25, windows[0].doubleValue("rms_avg"), 0.0001)
        assertEquals(12_000L, windows[0].longValue("ts"))
        assertEquals(1L, windows[1].longValue("chunks"))
        assertEquals(8L, windows[1].longValue("bytes"))
        assertEquals(0.0, windows[1].doubleValue("rms_max"), 0.0001)
        assertEquals(0.0, windows[1].doubleValue("rms_avg"), 0.0001)
    }

    @Test
    fun inputWindowCountsZeroChunksGapsAndSilencing() = withTempDir { dir ->
        var now = 10_000L
        val logger = logger(dir, clock = { now })
        logger.start(24_000)
        logger.recordInput(FloatArray(4) { 0f })
        now = 10_300L
        logger.markSilenced(true)
        logger.recordInput(FloatArray(4) { 0.5f })
        now = 10_900L
        logger.recordInput(FloatArray(4) { 0f })
        now = 12_100L
        logger.recordInput(FloatArray(4) { 0f })
        now = 12_150L
        logger.markSilenced(false)
        logger.recordInput(FloatArray(4) { 0f })
        now = 12_200L
        logger.stop("client", 0)

        val windows = lines(logFile(dir)).filter { it.string("kind") == "audio.in" }
        assertEquals(2, windows.size)
        assertEquals(3L, windows[0].longValue("chunks"))
        assertEquals(2L, windows[0].longValue("zero_chunks"))
        assertEquals(1L, windows[0].longValue("non_zero_chunks"))
        assertEquals(600L, windows[0].longValue("max_read_gap_ms"))
        assertEquals("true", windows[0].getValue("silenced").jsonPrimitive.content)
        assertEquals(2L, windows[1].longValue("chunks"))
        assertEquals(0L, windows[1].longValue("non_zero_chunks"))
        assertEquals(50L, windows[1].longValue("max_read_gap_ms"))
        assertEquals("false", windows[1].getValue("silenced").jsonPrimitive.content)
    }

    @Test
    fun aHealthyWindowReportsNoZeroChunksAndAShortGap() = withTempDir { dir ->
        var now = 0L
        val logger = logger(dir, clock = { now })
        logger.start(24_000)
        logger.recordInput(FloatArray(4) { 0.4f })
        now = 100L
        logger.recordInput(FloatArray(4) { 0.2f })
        now = 200L
        logger.recordInput(FloatArray(4) { 0.3f })
        logger.flushInput()
        logger.flush()

        val window = lines(logFile(dir)).single { it.string("kind") == "audio.in" }
        assertEquals(0L, window.longValue("zero_chunks"))
        assertEquals(3L, window.longValue("non_zero_chunks"))
        assertEquals(100L, window.longValue("max_read_gap_ms"))
        assertEquals("false", window.getValue("silenced").jsonPrimitive.content)
    }

    @Test
    fun summarizesOutputTimingAndUnderruns() = withTempDir { dir ->
        var now = 1_000L
        val logger = logger(dir, clock = { now })
        logger.start(24_000)
        logger.markSpeechStopped()
        now = 1_200L
        logger.markResponseCreated(5)
        now = 1_350L
        logger.recordOutputDelta(960, 5)
        now = 1_600L
        logger.recordOutputDelta(480, 6)
        now = 2_000L
        logger.finishOutput(8)
        logger.finishOutput(9)
        logger.flush()

        val written = lines(logFile(dir))
        val first = written.single { it.string("kind") == "audio.out.first" }
        assertEquals(960L, first.longValue("bytes"))
        assertEquals(150L, first.longValue("since_response_created_ms"))
        assertEquals(350L, first.longValue("since_speech_stopped_ms"))

        val summary = written.single { it.string("kind") == "audio.out" }
        assertEquals(2L, summary.longValue("deltas"))
        assertEquals(1_440L, summary.longValue("bytes"))
        assertEquals(30L, summary.longValue("audio_ms"))
        assertEquals(650L, summary.longValue("wall_ms"))
        assertEquals(250L, summary.longValue("max_gap_ms"))
        assertEquals(3L, summary.longValue("underruns"))
    }

    @Test
    fun noOpLoggerLeavesNoFileAndDoesNotChangeStatus() = withTempDir { dir ->
        val logger = voiceSessionLogger(dir, debug = false)
        logger.start(24_000)
        logger.log("server", mapOf("authorization" to "Bearer secret-value"))
        logger.recordInput(FloatArray(8) { 1f })
        logger.markSpeechStopped()
        logger.markResponseCreated(1)
        logger.recordOutputDelta(8, 1)
        logger.finishOutput(2)
        logger.stop("client", 2)
        logger.flush()
        logger.close()

        assertNull(logger.sessionId)
        assertEquals("Connected", voiceStatus("Connected", logger.sessionId))
        assertEquals("rate limit", voiceError("rate limit", logger.sessionId))
        assertTrue(dir.list().isNullOrEmpty())
    }

    @Test
    fun debugFactoryWritesASessionFileUnderVoiceLogs() = withTempDir { dir ->
        val logger = voiceSessionLogger(dir, debug = true)
        try {
            logger.start(24_000)
            logger.flush()
            val files = File(dir, "voice-logs").listFiles { file -> file.isFile }
            assertEquals(1, files?.size)
            assertTrue(files!!.single().name.matches(Regex("^[a-f0-9]{8}\\.ndjson$")))
            assertTrue(logger.sessionId?.matches(Regex("^[a-f0-9]{8}$")) == true)
        } finally {
            logger.close()
        }
    }

    @Test
    fun clientLogsTimelineWithoutAudioOrCloseReason() = withTempDir { dir ->
        val logger = logger(dir, clock = { System.currentTimeMillis() })
        logger.start(24_000)
        val audio = FakeAudio()
        val client = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = audio,
            voiceLog = logger,
        )
        val socket = ScriptedSocket()
        lateinit var listener: WebSocketListener
        client.establishSocket { created ->
            listener = created
            socket
        }
        client.startSpeak()
        listener.onMessage(socket, """{"type":"conversation.created"}""")
        listener.onMessage(socket, """{"type":"session.updated"}""")
        assertEquals("Connected · session abcd1234", client.status.value)

        listener.onMessage(socket, """{"type":"input_audio_buffer.speech_stopped"}""")
        audio.underruns = 4
        listener.onMessage(socket, """{"type":"response.created"}""")
        val delta = "A".repeat(80)
        listener.onMessage(
            socket,
            """{"type":"response.output_audio.delta","delta":"$delta"}""",
        )
        audio.underruns = 7
        listener.onMessage(socket, """{"type":"input_audio_buffer.speech_started"}""")
        assertEquals("You are speaking · session abcd1234", client.status.value)
        assertEquals(listOf(delta), audio.played)

        listener.onClosed(socket, 1001, "ephemeral-token-secret")
        assertEquals("Disconnected · session abcd1234", client.status.value)

        val text = logFile(dir).readText()
        assertFalse(text.contains(delta))
        assertFalse(text.contains("ephemeral-token-secret"))
        assertFalse(text.contains("input_audio_buffer.append"))
        assertFalse(text.contains("response.output_audio.delta"))
        assertFalse(text.contains("response.audio.delta"))
        assertFalse(text.contains("You are a voice assistance"))
        assertFalse(text.contains("Begrüße"))
        val written = lines(logFile(dir))
        val kinds = written.map { it.string("kind") }
        val clients = written.filter { it.string("kind") == "client" }
        assertEquals(
            listOf("session.update", "response.create"),
            clients.map { it.string("type") },
        )
        assertTrue(clients[1].longValue("instructions_chars") > 0)
        assertTrue(kinds.contains("ws.connecting"))
        assertTrue(kinds.contains("audio.out.first"))
        assertTrue(kinds.contains("audio.out"))
        assertTrue(kinds.contains("play.stop"))
        assertTrue(kinds.contains("stop"))
        assertTrue(text.contains("\"reason\":\"barge-in\""))
        assertTrue(text.contains("\"reason_chars\":22"))
        assertTrue(text.contains("\"underruns\":3"))
        assertTrue(text.contains("\"bytes\":60"))
        assertTrue(text.contains("\"target_rate\":24000"))
    }

    @Test
    fun serverLogIncludesUserTranscriptionFields() = withTempDir { dir ->
        val logger = logger(dir, clock = { 2_000L })
        logger.start(24_000)
        val client = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = FakeAudio(),
            voiceLog = logger,
        )
        client.onServerEvent(
            ServerEvent.InputAudioTranscriptionUpdated(transcript = "hello", itemId = "item_1"),
        )
        client.onServerEvent(
            ServerEvent.InputAudioTranscriptionCompleted(transcript = "hello there", itemId = "item_1"),
        )
        client.onServerEvent(
            ServerEvent.InputAudioTranscriptionDelta(delta = "hel", itemId = "item_2"),
        )
        client.onServerEvent(
            ServerEvent.InputAudioTranscriptionDelta(delta = "lo", itemId = null),
        )
        logger.flush()

        val servers = lines(logFile(dir)).filter { it.string("kind") == "server" }
        assertEquals(
            listOf(
                "conversation.item.input_audio_transcription.updated",
                "conversation.item.input_audio_transcription.completed",
                "conversation.item.input_audio_transcription.delta",
                "conversation.item.input_audio_transcription.delta",
            ),
            servers.map { it.string("type") },
        )
        assertEquals("hello", servers[0].string("transcript"))
        assertEquals("item_1", servers[0].string("item_id"))
        assertEquals("hello there", servers[1].string("transcript"))
        assertEquals("item_1", servers[1].string("item_id"))
        assertEquals("hel", servers[2].string("delta"))
        assertEquals("item_2", servers[2].string("item_id"))
        assertEquals("lo", servers[3].string("delta"))
        assertFalse(servers[3].containsKey("item_id"))
        logger.close()
    }

    @Test
    fun debugStatusAndErrorsNameTheSession() = withTempDir { dir ->
        val logger = logger(dir, clock = { 0L })
        logger.start(24_000)
        val client = VoiceApiClient(
            handleToolCall = { _, _, _ -> },
            debugApiKey = "",
            audio = FakeAudio(captureRate = 0),
            voiceLog = logger,
        )
        client.startSpeak()
        assertEquals(
            "Microphone permission is missing (voice session abcd1234)",
            client.status.value,
        )
        client.onServerEvent(
            ServerEvent.Error(message = "rate limit", errorType = "rate_limit"),
        )
        assertEquals("rate limit (voice session abcd1234)", client.status.value)
        logger.close()
    }

    private fun logger(
        directory: File,
        clock: () -> Long,
        sessionId: String = "abcd1234",
        scheduler: FlushScheduler = ManualFlushScheduler(),
    ): DebugVoiceSessionLogger = DebugVoiceSessionLogger(
        directory = directory,
        clock = clock,
        sessionIds = { sessionId },
        scheduler = scheduler,
    )

    private fun logFile(directory: File): File = File(directory, "abcd1234.ndjson")

    private fun lines(file: File): List<JsonObject> =
        file.readLines().filter { it.isNotBlank() }.map { json.parseToJsonElement(it).jsonObject }

    private fun JsonObject.string(name: String): String = getValue(name).jsonPrimitive.content

    private fun JsonObject.longValue(name: String): Long = getValue(name).jsonPrimitive.content.toLong()

    private fun JsonObject.doubleValue(name: String): Double = getValue(name).jsonPrimitive.content.toDouble()

    private fun withTempDir(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("voice-log").toFile()
        try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    private class ManualFlushScheduler : FlushScheduler {
        var delayMs: Long = -1
        private var task: (() -> Unit)? = null

        override fun schedule(delayMs: Long, task: () -> Unit) {
            this.delayMs = delayMs
            this.task = task
        }

        override fun cancel() {
            task = null
        }

        fun fire() {
            val pending = task ?: return
            task = null
            pending()
        }
    }

    private class FakeAudio(
        private val captureRate: Int = AudioStreamManager.SAMPLE_RATE,
    ) : AudioEngine {
        val played = mutableListOf<String>()
        var underruns = 0
        private val level = MutableStateFlow(0f)

        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null

        override fun startCapture(onAudioData: (String) -> Unit): MicStartResult {
            if (captureRate == 0) return MicStartResult.Failed(MicFailure.PermissionDenied)
            onAudioData("A".repeat(80))
            return MicStartResult.Started(captureRate)
        }

        override fun stopCapture() = Unit

        override fun isCapturing(): Boolean = false

        override fun isPlaybackActive(): Boolean = false

        override fun stopPlayback() = Unit

        override fun playAudio(base64Audio: String): Boolean {
            played += base64Audio
            return true
        }

        override fun interruptPlayback() = Unit

        override fun openPlayback() = Unit

        override fun playbackUnderrunCount(): Int = underruns
    }

    private class ScriptedSocket : WebSocket {
        override fun request(): Request = Request.Builder().url("https://example.com/").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean = true

        override fun send(bytes: ByteString): Boolean = true

        override fun close(code: Int, reason: String?): Boolean = true

        override fun cancel() = Unit
    }
}
