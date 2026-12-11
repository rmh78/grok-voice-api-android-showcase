package com.example.voiceapitest

import com.example.voiceapitest.protocol.ServerEvent
import com.example.voiceapitest.protocol.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LastToolRetentionTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun toolNameStaysAfterTheResultAndTheNextSpeechTurn() {
        val client = client()
        client.onServerEvent(tool("navigate_to_screen", "call_1"))
        assertEquals("navigate_to_screen", client.lastTool.value)

        client.onServerEvent(ServerEvent.Unknown("response.done"))
        client.sendToolCallResponse(ToolResult(callId = "call_1", output = "ok"))
        assertEquals("navigate_to_screen", client.lastTool.value)

        client.onServerEvent(ServerEvent.SessionUpdated)
        assertEquals("navigate_to_screen", client.lastTool.value)
        assertTrue(client.isSpeakActive.value)

        client.onServerEvent(ServerEvent.SpeechStarted)
        client.stopSpeak()
        client.startSpeak()
        assertEquals("navigate_to_screen", client.lastTool.value)
    }

    @Test
    fun aLaterToolReplacesTheRetainedName() {
        val client = client()
        client.onServerEvent(tool("navigate_to_screen", "call_1"))
        client.onServerEvent(tool("goto_item", "call_2"))

        client.onServerEvent(ServerEvent.Unknown("response.done"))
        client.sendToolCallResponse(ToolResult(callId = "call_1", output = "ok"))
        client.sendToolCallResponse(ToolResult(callId = "call_2", output = "ok"))
        client.startSpeak()

        assertEquals("goto_item", client.lastTool.value)
    }

    @Test
    fun disconnectAndANewConversationClearLastTool() {
        val client = client()
        client.onServerEvent(tool("navigate_to_screen", "call_1"))
        client.disconnect()
        assertEquals("", client.lastTool.value)
        assertEquals("Disconnected", client.status.value)

        client.onServerEvent(tool("goto_item", "call_2"))
        client.onServerEvent(ServerEvent.ConversationCreated)
        assertEquals("", client.lastTool.value)
    }

    @Test
    fun connectStartsAFreshSessionAndClearsLastTool() {
        val client = client()
        client.onServerEvent(tool("navigate_to_screen", "call_1"))
        client.connect()
        assertEquals("", client.lastTool.value)
        client.disconnect()
    }

    private fun tool(name: String, callId: String): ServerEvent {
        return ServerEvent.ResponseFunctionCallArgumentsDone(
            name = name,
            argumentsJson = "{}",
            callId = callId,
        )
    }

    private fun client(): VoiceApiClient = VoiceApiClient(
        handleToolCall = { _, _, _ -> },
        debugApiKey = "",
        audio = IdleAudio(),
    )

    private class IdleAudio : AudioEngine {
        private val level = MutableStateFlow(0f)
        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null

        override fun startCapture(onAudioData: (String) -> Unit): Int = AudioStreamManager.SAMPLE_RATE

        override fun stopCapture() = Unit

        override fun isCapturing(): Boolean = false

        override fun isPlaybackActive(): Boolean = false

        override fun stopPlayback() = Unit

        override fun playAudio(base64Audio: String): Boolean = false

        override fun interruptPlayback() = Unit

        override fun openPlayback() = Unit
    }
}
