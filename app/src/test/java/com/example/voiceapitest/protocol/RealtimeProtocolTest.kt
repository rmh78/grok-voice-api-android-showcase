package com.example.voiceapitest.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class RealtimeProtocolTest {
    private val json = Json

    @Test
    fun conversationCreatedIgnoresExtraFields() {
        assertEquals(
            ServerEvent.ConversationCreated,
            RealtimeProtocol.parse("""{"type":"conversation.created","event_id":"evt_1"}"""),
        )
    }

    @Test
    fun sessionUpdatedIgnoresExtraFields() {
        assertEquals(
            ServerEvent.SessionUpdated,
            RealtimeProtocol.parse("""{"type":"session.updated","session":{"voice":"eve"}}"""),
        )
    }

    @Test
    fun speechStartedIgnoresExtraFields() {
        assertEquals(
            ServerEvent.SpeechStarted,
            RealtimeProtocol.parse("""{"type":"input_audio_buffer.speech_started","audio_start_ms":10}"""),
        )
    }

    @Test
    fun speechStoppedIgnoresExtraFields() {
        assertEquals(
            ServerEvent.SpeechStopped,
            RealtimeProtocol.parse("""{"type":"input_audio_buffer.speech_stopped","audio_end_ms":20}"""),
        )
    }

    @Test
    fun inputAudioBufferCommittedIgnoresExtraFields() {
        assertEquals(
            ServerEvent.InputAudioBufferCommitted,
            RealtimeProtocol.parse("""{"type":"input_audio_buffer.committed","item_id":"item_1"}"""),
        )
    }

    @Test
    fun responseCreatedIgnoresExtraFields() {
        assertEquals(
            ServerEvent.ResponseCreated,
            RealtimeProtocol.parse("""{"type":"response.created","response":{"id":"resp_1"}}"""),
        )
    }

    @Test
    fun conversationItemCreatedIgnoresExtraFields() {
        assertEquals(
            ServerEvent.ConversationItemCreated,
            RealtimeProtocol.parse("""{"type":"conversation.item.created","item":{"id":"item_1"}}"""),
        )
    }

    @Test
    fun responseAudioDeltaReturnsTheDeltaString() {
        val event = RealtimeProtocol.parse(
            """{"type":"response.audio.delta","delta":"YQ==","event_id":"e1"}""",
        )
        assertEquals(ServerEvent.ResponseAudioDelta("YQ=="), event)
    }

    @Test
    fun responseAudioDeltaKeepsAnEmptyDelta() {
        val event = RealtimeProtocol.parse("""{"type":"response.audio.delta","delta":""}""")
        assertEquals(ServerEvent.ResponseAudioDelta(""), event)
    }

    @Test
    fun responseOutputAudioDeltaReturnsTheDeltaString() {
        val event = RealtimeProtocol.parse(
            """{"type":"response.output_audio.delta","delta":"YQ==","event_id":"e1"}""",
        )
        assertEquals(ServerEvent.ResponseAudioDelta("YQ=="), event)
    }

    @Test
    fun responseAudioTranscriptDeltaReturnsTheDeltaString() {
        val event = RealtimeProtocol.parse(
            """{"type":"response.audio_transcript.delta","delta":"Say \"hi\""}""",
        )
        assertEquals(ServerEvent.ResponseAudioTranscriptDelta("Say \"hi\""), event)
    }

    @Test
    fun responseOutputAudioTranscriptDeltaReturnsTheDeltaString() {
        val event = RealtimeProtocol.parse(
            """{"type":"response.output_audio_transcript.delta","delta":"Say \"hi\""}""",
        )
        assertEquals(ServerEvent.ResponseAudioTranscriptDelta("Say \"hi\""), event)
    }

    @Test
    fun inputAudioTranscriptionUpdatedKeepsTheCumulativeTranscript() {
        assertEquals(
            ServerEvent.InputAudioTranscriptionUpdated(transcript = "hello there", itemId = "item_1"),
            RealtimeProtocol.parse(
                """{"type":"conversation.item.input_audio_transcription.updated","transcript":"hello there","item_id":"item_1","event_id":"e1"}""",
            ),
        )
    }

    @Test
    fun inputAudioTranscriptionCompletedKeepsTheFinalTranscript() {
        assertEquals(
            ServerEvent.InputAudioTranscriptionCompleted(transcript = "hello there", itemId = "item_9"),
            RealtimeProtocol.parse(
                """{"type":"conversation.item.input_audio_transcription.completed","transcript":"hello there","item_id":"item_9"}""",
            ),
        )
    }

    @Test
    fun inputAudioTranscriptionDeltaKeepsTheIncrementalText() {
        assertEquals(
            ServerEvent.InputAudioTranscriptionDelta(delta = "hel", itemId = "item_2"),
            RealtimeProtocol.parse(
                """{"type":"conversation.item.input_audio_transcription.delta","delta":"hel","item_id":"item_2"}""",
            ),
        )
    }

    @Test
    fun inputAudioTranscriptionAllowsMissingOrBlankFields() {
        assertEquals(
            ServerEvent.InputAudioTranscriptionUpdated(transcript = "", itemId = null),
            RealtimeProtocol.parse("""{"type":"conversation.item.input_audio_transcription.updated"}"""),
        )
        assertEquals(
            ServerEvent.InputAudioTranscriptionUpdated(transcript = "", itemId = null),
            RealtimeProtocol.parse(
                """{"type":"conversation.item.input_audio_transcription.updated","transcript":"","item_id":"","content_index":0}""",
            ),
        )
        assertEquals(
            ServerEvent.InputAudioTranscriptionUpdated(transcript = "", itemId = null),
            RealtimeProtocol.parse(
                """{"type":"conversation.item.input_audio_transcription.updated","transcript":null,"item_id":1}""",
            ),
        )
        assertEquals(
            ServerEvent.InputAudioTranscriptionCompleted(transcript = " ", itemId = null),
            RealtimeProtocol.parse(
                """{"type":"conversation.item.input_audio_transcription.completed","transcript":" ","item_id":" "}""",
            ),
        )
        assertEquals(
            ServerEvent.InputAudioTranscriptionCompleted(transcript = "", itemId = null),
            RealtimeProtocol.parse("""{"type":"conversation.item.input_audio_transcription.completed"}"""),
        )
        assertEquals(
            ServerEvent.InputAudioTranscriptionDelta(delta = "", itemId = null),
            RealtimeProtocol.parse("""{"type":"conversation.item.input_audio_transcription.delta"}"""),
        )
        assertEquals(
            ServerEvent.InputAudioTranscriptionDelta(delta = "", itemId = null),
            RealtimeProtocol.parse(
                """{"type":"conversation.item.input_audio_transcription.delta","delta":"","item_id":""}""",
            ),
        )
        assertEquals(
            ServerEvent.InputAudioTranscriptionDelta(delta = "", itemId = null),
            RealtimeProtocol.parse(
                """{"type":"conversation.item.input_audio_transcription.delta","delta":12,"item_id":true}""",
            ),
        )
    }

    @Test
    fun errorEventKeepsTheDocumentedFields() {
        val event = RealtimeProtocol.parse(
            """
            {
              "event_id": "event_err01",
              "type": "error",
              "error": {
                "type": "invalid_request_error",
                "code": "invalid_audio_format",
                "message": "Audio format not supported.",
                "param": "session.audio.output.format.type",
                "event_id": "evt_client_1"
              }
            }
            """.trimIndent(),
        )
        assertEquals(
            ServerEvent.Error(
                errorType = "invalid_request_error",
                code = "invalid_audio_format",
                message = "Audio format not supported.",
                param = "session.audio.output.format.type",
                causeEventId = "evt_client_1",
            ),
            event,
        )
    }

    @Test
    fun errorEventAllowsOmittedOptionalFields() {
        val event = RealtimeProtocol.parse(
            """{"type":"error","error":{"type":"timeout","code":"timeout","message":"Session timed out"}}""",
        )
        assertEquals(
            ServerEvent.Error(
                errorType = "timeout",
                code = "timeout",
                message = "Session timed out",
            ),
            event,
        )
    }

    @Test
    fun incompleteErrorPayloadParsesWithoutThrowing() {
        assertEquals(blankError(), RealtimeProtocol.parse("""{"type":"error"}"""))
        assertEquals(blankError(), RealtimeProtocol.parse("""{"type":"error","error":"boom"}"""))
        assertEquals(blankError(), RealtimeProtocol.parse("""{"type":"error","error":[]}"""))
        assertEquals(blankError(), RealtimeProtocol.parse("""{"type":"error","error":null}"""))
        assertEquals(
            ServerEvent.Error(errorType = "timeout", code = "timeout", message = null),
            RealtimeProtocol.parse(
                """{"type":"error","error":{"type":"timeout","code":"timeout"}}""",
            ),
        )
    }

    @Test
    fun unexpectedErrorFieldTypesParseAsAbsent() {
        assertEquals(
            blankError(),
            RealtimeProtocol.parse(
                """{"type":"error","error":{"type":1,"code":true,"message":{"text":"x"},"param":["p"],"event_id":{"id":"evt"}}}""",
            ),
        )
        assertEquals(
            ServerEvent.Error(
                errorType = "timeout",
                code = null,
                message = "x",
                param = null,
                causeEventId = null,
            ),
            RealtimeProtocol.parse(
                """{"type":"error","error":{"type":"timeout","code":1,"message":"x","param":null,"event_id":null}}""",
            ),
        )
        assertEquals(
            ServerEvent.Error(errorType = null, code = null, message = null),
            RealtimeProtocol.parse(
                """{"type":"error","error":{"type":null,"code":null,"message":null}}""",
            ),
        )
    }

    @Test
    fun functionCallArgumentsDoneKeepsTheArgumentsString() {
        val argumentsJson = """{ "z": 1, "a": 2 }"""
        val raw = json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("type", "response.function_call_arguments.done")
                put("name", "navigate_to_screen")
                put("call_id", "call_9")
                put("arguments", argumentsJson)
                put("event_id", "e1")
            },
        )
        val event = RealtimeProtocol.parse(raw)
        assertEquals(
            ServerEvent.ResponseFunctionCallArgumentsDone(
                name = "navigate_to_screen",
                argumentsJson = argumentsJson,
                callId = "call_9",
            ),
            event,
        )
    }

    @Test
    fun pingKeepsAnIntegerTimestamp() {
        assertEquals(
            ServerEvent.Ping(1_700_000_000_123),
            RealtimeProtocol.parse("""{"type":"ping","timestamp":1700000000123,"event_id":"evt_1"}"""),
        )
        assertEquals(ServerEvent.Ping(0), RealtimeProtocol.parse("""{"type":"ping","timestamp":0}"""))
    }

    @Test
    fun pingOmitsAMissingTimestamp() {
        assertEquals(ServerEvent.Ping(), RealtimeProtocol.parse("""{"type":"ping"}"""))
        assertEquals(ServerEvent.Ping(), RealtimeProtocol.parse("""{"type":"ping","timestamp":null}"""))
        assertEquals(ServerEvent.Ping(), RealtimeProtocol.parse("""{"type":"ping","timestamp":"170"}"""))
        assertEquals(ServerEvent.Ping(), RealtimeProtocol.parse("""{"type":"ping","timestamp":true}"""))
        assertEquals(ServerEvent.Ping(), RealtimeProtocol.parse("""{"type":"ping","timestamp":1.5}"""))
    }

    @Test
    fun pongEchoesThePingTimestamp() {
        assertJsonEquals(
            """{"type":"pong","ping_timestamp":1700000000123}""",
            RealtimeProtocol.pong(1_700_000_000_123),
        )
        assertJsonEquals("""{"type":"pong","ping_timestamp":0}""", RealtimeProtocol.pong(0))
    }

    @Test
    fun pongOmitsAMissingTimestamp() {
        assertJsonEquals("""{"type":"pong"}""", RealtimeProtocol.pong(null))
    }

    @Test
    fun unknownEventTypeIsPreserved() {
        val event = RealtimeProtocol.parse("""{"type":"response.done","response":{"id":"r1"}}""")
        assertEquals(ServerEvent.Unknown("response.done"), event)
    }

    @Test
    fun malformedPayloadIsRejected() {
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse("{")
        }
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse("[]")
        }
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse("""{"delta":"x"}""")
        }
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse("""{"type":1}""")
        }
    }

    @Test
    fun requiredStringFieldsAreNotCoerced() {
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse("""{"type":"response.audio.delta"}""")
        }
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse("""{"type":"response.audio.delta","delta":12}""")
        }
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse("""{"type":"response.output_audio.delta"}""")
        }
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse("""{"type":"response.output_audio_transcript.delta","delta":1}""")
        }
        assertThrows(RealtimeProtocolException::class.java) {
            RealtimeProtocol.parse(
                """{"type":"response.function_call_arguments.done","name":"goto_item","arguments":{"index":1},"call_id":"c"}""",
            )
        }
    }

    @Test
    fun sessionUpdateEnablesGrokTranscribe() {
        val encoded = RealtimeProtocol.encode(ClientEvent.SessionUpdate(24_000))
        val root = json.parseToJsonElement(encoded) as JsonObject
        val session = root.getValue("session") as JsonObject
        val audio = session.getValue("audio") as JsonObject
        val input = audio.getValue("input") as JsonObject
        val transcription = input.getValue("transcription") as JsonObject
        assertEquals(JsonPrimitive("grok-transcribe"), transcription.getValue("model"))
    }

    @Test
    fun sessionUpdateMatchesTheCurrentSessionAndOmitsTheScreenshotTool() {
        val encoded = RealtimeProtocol.encode(ClientEvent.SessionUpdate(24_000))
        assertJsonEquals(expectedSession(24_000), encoded)
        assertFalse(encoded.contains("analyze_ui_with_screenshot"))
        assertJsonEquals(
            expectedSession(16_000),
            RealtimeProtocol.encode(ClientEvent.SessionUpdate(16_000)),
        )
    }

    @Test
    fun audioAppendCarriesTheBase64Payload() {
        val audio = "abc+def/ghi="
        val encoded = RealtimeProtocol.encode(ClientEvent.InputAudioBufferAppend(audio))
        assertJsonEquals(
            """{"type":"input_audio_buffer.append","audio":"abc+def/ghi="}""",
            encoded,
        )
    }

    @Test
    fun responseCreateWithoutInstructionsStaysBare() {
        assertJsonEquals(
            """{"type":"response.create"}""",
            RealtimeProtocol.encode(ClientEvent.ResponseCreate()),
        )
    }

    @Test
    fun responseCreateCarriesPerResponseInstructions() {
        val instructions = "Begrüße den Nutzer einmal auf Deutsch."
        assertJsonEquals(
            """{"type":"response.create","response":{"instructions":"$instructions"}}""",
            RealtimeProtocol.encode(ClientEvent.ResponseCreate(instructions = instructions)),
        )
    }

    @Test
    fun toolResultMessagesAreFunctionOutputThenResponseCreate() {
        val output = "line\n\"quoted\" \\ slash/end"
        val encoded = RealtimeProtocol.toolResultMessages(
            listOf(ToolResult(callId = "call_1", output = output)),
        ).map {
            RealtimeProtocol.encode(it)
        }
        assertEquals(2, encoded.size)
        assertJsonEquals(
            """
            {
              "type": "conversation.item.create",
              "item": {
                "type": "function_call_output",
                "call_id": "call_1",
                "output": "line\n\"quoted\" \\ slash/end"
              }
            }
            """.trimIndent(),
            encoded[0],
        )
        assertJsonEquals("""{"type":"response.create"}""", encoded[1])
    }

    @Test
    fun toolResultMessagesPutOneResponseCreateAfterEveryOutput() {
        val encoded = RealtimeProtocol.toolResultMessages(
            listOf(
                ToolResult(callId = "c1", output = "one"),
                ToolResult(callId = "c2", output = "two"),
            ),
        ).map { RealtimeProtocol.encode(it) }
        assertEquals(3, encoded.size)
        assertJsonEquals(
            """
            {
              "type": "conversation.item.create",
              "item": { "type": "function_call_output", "call_id": "c1", "output": "one" }
            }
            """.trimIndent(),
            encoded[0],
        )
        assertJsonEquals(
            """
            {
              "type": "conversation.item.create",
              "item": { "type": "function_call_output", "call_id": "c2", "output": "two" }
            }
            """.trimIndent(),
            encoded[1],
        )
        assertJsonEquals("""{"type":"response.create"}""", encoded[2])
        assertEquals(emptyList<ClientEvent>(), RealtimeProtocol.toolResultMessages(emptyList()))
    }

    private fun blankError() = ServerEvent.Error()

    private fun assertJsonEquals(expected: String, actual: String) {
        assertEquals(json.parseToJsonElement(expected), json.parseToJsonElement(actual))
    }

    private fun expectedSession(sampleRate: Int) = """
        {
          "type": "session.update",
          "session": {
            "voice": "liora",
            "instructions": "You are a voice assistance inside the car. Answer short and precise. Don't ask additional questions! Use tools for navigate to screens inside the app.",
            "turn_detection": { "type": "server_vad" },
            "audio": {
              "input": {
                "format": { "type": "audio/pcm", "rate": $sampleRate },
                "transcription": { "model": "grok-transcribe" }
              },
              "output": { "format": { "type": "audio/pcm", "rate": $sampleRate } }
            },
            "tools": [
              { "type": "web_search" },
              {
                "type": "function",
                "name": "navigate_to_screen",
                "description": "Navigate to a specific screen inside the app.",
                "parameters": {
                  "type": "object",
                  "properties": {
                    "destination": {
                      "type": "string",
                      "enum": ["home", "favorites", "settings", "music"],
                      "description": "target screen to navigate to"
                    }
                  },
                  "required": ["destination"]
                }
              },
              {
                "type": "function",
                "name": "analyze_ui_with_ui_tree",
                "description": "Analyze the app ui-tree and describe its content elements."
              },
              {
                "type": "function",
                "name": "goto_item",
                "description": "Goto/select/scroll to an item in the list.",
                "parameters": {
                  "type": "object",
                  "properties": {
                    "index": { "type": "number" }
                  },
                  "required": ["index"]
                }
              }
            ]
          }
        }
    """.trimIndent()
}
