package com.example.voiceapitest

import com.example.voiceapitest.protocol.ClientEvent
import com.example.voiceapitest.protocol.RealtimeProtocol
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolCallsTest {
    private val json = Json

    @Test
    fun uiTreeTimeoutKeepsTheCallIdOnTheToolResult() {
        val reply = uiTreeReply("call_9", null)
        val encoded = RealtimeProtocol.encode(
            ClientEvent.FunctionCallOutput(callId = reply.callId, output = reply.output),
        )
        assertJsonEquals(
            """
            {
              "type": "conversation.item.create",
              "item": {
                "type": "function_call_output",
                "call_id": "call_9",
                "output": "no ui tree received"
              }
            }
            """.trimIndent(),
            encoded,
        )
    }

    @Test
    fun uiTreeDumpKeepsTheCallIdOnTheToolResult() {
        val reply = uiTreeReply("call_9", "[]")
        val encoded = RealtimeProtocol.encode(
            ClientEvent.FunctionCallOutput(callId = reply.callId, output = reply.output),
        )
        assertJsonEquals(
            """
            {
              "type": "conversation.item.create",
              "item": {
                "type": "function_call_output",
                "call_id": "call_9",
                "output": "[]"
              }
            }
            """.trimIndent(),
            encoded,
        )
    }

    @Test
    fun gotoItemOutside1To20StillReplies() {
        val below = gotoItem(0)
        assertNull(below.scrollIndex)
        assertEquals("index 0 is outside 1..20.", below.output)

        val above = gotoItem(21)
        assertNull(above.scrollIndex)
        assertEquals("index 21 is outside 1..20.", above.output)
    }

    @Test
    fun gotoItemScrollsTheInclusiveEnds() {
        val first = gotoItem(1)
        assertEquals(0, first.scrollIndex)
        assertEquals("scrolled to item with index: 0", first.output)

        val last = gotoItem(20)
        assertEquals(19, last.scrollIndex)
        assertEquals("scrolled to item with index: 19", last.output)
    }

    private fun assertJsonEquals(expected: String, actual: String) {
        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(actual))
    }
}
