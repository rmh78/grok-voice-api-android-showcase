package com.example.voiceapitest

import com.example.voiceapitest.protocol.RealtimeProtocol
import com.example.voiceapitest.protocol.ServerEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class UserTranscriptTest {
    @Test
    fun updatedTranscriptIsReplacedUntilCompleted() {
        val client = client()
        client.onServerEvent(parse(updated("helo", "item_1")))
        assertEquals("helo", client.userTranscript.value)
        client.onServerEvent(parse(updated("hello", "item_1")))
        assertEquals("hello", client.userTranscript.value)
        client.onServerEvent(
            parse(
                """{"type":"conversation.item.input_audio_transcription.completed","transcript":"hello there","item_id":"item_1"}""",
            ),
        )
        assertEquals("hello there", client.userTranscript.value)
        assertEquals("", client.transcript.value)
    }

    @Test
    fun deltaAppendsWithoutChangingTheAssistantTranscript() {
        val client = client()
        client.onServerEvent(parse("""{"type":"response.output_audio_transcript.delta","delta":"Hi"}"""))
        client.onServerEvent(
            parse(
                """{"type":"conversation.item.input_audio_transcription.delta","delta":"hel","item_id":"item_2"}""",
            ),
        )
        client.onServerEvent(parse("""{"type":"conversation.item.input_audio_transcription.delta","delta":"lo"}"""))
        client.onServerEvent(parse("""{"type":"conversation.item.input_audio_transcription.delta"}"""))
        client.onServerEvent(
            parse("""{"type":"conversation.item.input_audio_transcription.delta","delta":"","item_id":""}"""),
        )

        assertEquals("hello", client.userTranscript.value)
        assertEquals("Hi", client.transcript.value)
    }

    @Test
    fun speechStartedFreshSessionAndDisconnectClearUserTranscript() {
        val client = client()
        client.onServerEvent(parse(updated("first")))
        client.onServerEvent(ServerEvent.SpeechStarted)
        assertEquals("", client.userTranscript.value)
        assertEquals("You are speaking", client.status.value)

        client.onServerEvent(parse(updated("second")))
        client.startSpeak()
        assertEquals("", client.userTranscript.value)

        client.onServerEvent(parse(updated("third")))
        client.onServerEvent(ServerEvent.ConversationCreated)
        assertEquals("", client.userTranscript.value)

        client.onServerEvent(
            parse("""{"type":"conversation.item.input_audio_transcription.delta","delta":"fourth"}"""),
        )
        client.disconnect()
        assertEquals("", client.userTranscript.value)
        assertEquals("Disconnected", client.status.value)
    }

    private fun client(): VoiceApiClient = VoiceApiClient(
        handleToolCall = { _, _, _ -> },
        debugApiKey = "",
        audio = IdleAudio(),
    )

    private fun parse(text: String): ServerEvent = RealtimeProtocol.parse(text)

    private fun updated(transcript: String, itemId: String? = null): String {
        val id = if (itemId == null) "" else ""","item_id":"$itemId""""
        return """{"type":"conversation.item.input_audio_transcription.updated","transcript":"$transcript"$id}"""
    }

    private class IdleAudio : AudioEngine {
        private val level = MutableStateFlow(0f)
        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null

        override fun startCapture(onAudioData: (String) -> Unit): MicStartResult =
            MicStartResult.Started(AudioStreamManager.SAMPLE_RATE)

        override fun stopCapture() = Unit

        override fun isCapturing(): Boolean = false

        override fun isPlaybackActive(): Boolean = false

        override fun stopPlayback() = Unit

        override fun playAudio(base64Audio: String): Boolean = false

        override fun interruptPlayback() = Unit

        override fun openPlayback() = Unit
    }
}
