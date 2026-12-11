package com.example.voiceapitest.protocol

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal object RealtimeProtocol {
    private val json = Json

    private const val VOICE = "liora"
    private const val INSTRUCTIONS =
        "You are a voice assistance inside the car. Answer short and precise. Don't ask additional questions! Use tools for navigate to screens inside the app."
    private const val SERVER_VAD = "server_vad"
    private const val PCM_FORMAT = "audio/pcm"
    private const val TRANSCRIBE_MODEL = "grok-transcribe"

    fun parse(text: String): ServerEvent {
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw RealtimeProtocolException("invalid JSON", e)
        }
        val obj = element as? JsonObject
            ?: throw RealtimeProtocolException("expected a JSON object")
        return when (val type = obj.requireString("type")) {
            ServerEvent.ConversationCreated.type -> ServerEvent.ConversationCreated
            ServerEvent.SessionUpdated.type -> ServerEvent.SessionUpdated
            ServerEvent.SpeechStarted.type -> ServerEvent.SpeechStarted
            ServerEvent.SpeechStopped.type -> ServerEvent.SpeechStopped
            ServerEvent.InputAudioBufferCommitted.type -> ServerEvent.InputAudioBufferCommitted
            ServerEvent.ConversationItemCreated.type -> ServerEvent.ConversationItemCreated
            ServerEvent.ResponseCreated.type -> ServerEvent.ResponseCreated
            ServerEvent.ResponseAudioDelta.TYPE,
            ServerEvent.ResponseAudioDelta.LEGACY_TYPE ->
                ServerEvent.ResponseAudioDelta(obj.requireString("delta"))
            ServerEvent.ResponseAudioTranscriptDelta.TYPE,
            ServerEvent.ResponseAudioTranscriptDelta.LEGACY_TYPE ->
                ServerEvent.ResponseAudioTranscriptDelta(obj.requireString("delta"))
            ServerEvent.InputAudioTranscriptionUpdated.TYPE ->
                ServerEvent.InputAudioTranscriptionUpdated(
                    transcript = obj.textOrEmpty("transcript"),
                    itemId = obj.optionalItemId(),
                )
            ServerEvent.InputAudioTranscriptionCompleted.TYPE ->
                ServerEvent.InputAudioTranscriptionCompleted(
                    transcript = obj.textOrEmpty("transcript"),
                    itemId = obj.optionalItemId(),
                )
            ServerEvent.InputAudioTranscriptionDelta.TYPE ->
                ServerEvent.InputAudioTranscriptionDelta(
                    delta = obj.textOrEmpty("delta"),
                    itemId = obj.optionalItemId(),
                )
            ServerEvent.Error.TYPE -> parseError(obj)
            ServerEvent.ResponseFunctionCallArgumentsDone.TYPE ->
                ServerEvent.ResponseFunctionCallArgumentsDone(
                    name = obj.requireString("name"),
                    argumentsJson = obj.requireString("arguments"),
                    callId = obj.requireString("call_id"),
                )
            ServerEvent.Ping.TYPE -> ServerEvent.Ping(obj.optionalLong("timestamp"))
            else -> ServerEvent.Unknown(type)
        }
    }

    fun encode(event: ClientEvent): String {
        val element = when (event) {
            is ClientEvent.SessionUpdate -> sessionUpdate(event.sampleRate)
            is ClientEvent.InputAudioBufferAppend -> buildJsonObject {
                put("type", "input_audio_buffer.append")
                put("audio", event.audioBase64)
            }
            is ClientEvent.FunctionCallOutput -> buildJsonObject {
                put("type", "conversation.item.create")
                put(
                    "item",
                    buildJsonObject {
                        put("type", "function_call_output")
                        put("call_id", event.callId)
                        put("output", event.output)
                    },
                )
            }
            is ClientEvent.ResponseCreate -> buildJsonObject {
                put("type", "response.create")
                val instructions = event.instructions
                if (instructions != null) {
                    put(
                        "response",
                        buildJsonObject { put("instructions", instructions) },
                    )
                }
            }
        }
        return json.encodeToString(JsonElement.serializer(), element)
    }

    fun pong(timestamp: Long?): String {
        val element = buildJsonObject {
            put("type", "pong")
            if (timestamp != null) {
                put("ping_timestamp", timestamp)
            }
        }
        return json.encodeToString(JsonElement.serializer(), element)
    }

    fun toolResultMessages(results: List<ToolResult>): List<ClientEvent> = buildList {
        for (result in results) {
            add(ClientEvent.FunctionCallOutput(callId = result.callId, output = result.output))
        }
        if (results.isNotEmpty()) {
            add(ClientEvent.ResponseCreate())
        }
    }

    private fun sessionUpdate(sampleRate: Int): JsonObject = buildJsonObject {
        put("type", "session.update")
        put(
            "session",
            buildJsonObject {
                put("voice", VOICE)
                put("instructions", INSTRUCTIONS)
                put("turn_detection", buildJsonObject { put("type", SERVER_VAD) })
                put(
                    "audio",
                    buildJsonObject {
                        put("input", inputAudio(sampleRate))
                        put("output", audioFormat(sampleRate))
                    },
                )
                put("tools", tools())
            },
        )
    }

    private fun parseError(obj: JsonObject): ServerEvent.Error {
        val detail = obj["error"] as? JsonObject
        return ServerEvent.Error(
            errorType = detail?.lenientString("type"),
            code = detail?.lenientString("code"),
            message = detail?.lenientString("message"),
            param = detail?.lenientString("param"),
            causeEventId = detail?.lenientString("event_id"),
        )
    }

    private fun pcmFormat(sampleRate: Int): JsonObject = buildJsonObject {
        put("type", PCM_FORMAT)
        put("rate", sampleRate)
    }

    private fun audioFormat(sampleRate: Int): JsonObject = buildJsonObject {
        put("format", pcmFormat(sampleRate))
    }

    private fun inputAudio(sampleRate: Int): JsonObject = buildJsonObject {
        put("format", pcmFormat(sampleRate))
        put(
            "transcription",
            buildJsonObject { put("model", TRANSCRIBE_MODEL) },
        )
    }

    private fun tools(): JsonArray = buildJsonArray {
        add(buildJsonObject { put("type", "web_search") })
        add(
            buildJsonObject {
                put("type", "function")
                put("name", "navigate_to_screen")
                put("description", "Navigate to a specific screen inside the app.")
                put(
                    "parameters",
                    buildJsonObject {
                        put("type", "object")
                        put(
                            "properties",
                            buildJsonObject {
                                put(
                                    "destination",
                                    buildJsonObject {
                                        put("type", "string")
                                        put(
                                            "enum",
                                            buildJsonArray {
                                                add(JsonPrimitive("home"))
                                                add(JsonPrimitive("favorites"))
                                                add(JsonPrimitive("settings"))
                                                add(JsonPrimitive("music"))
                                            },
                                        )
                                        put("description", "target screen to navigate to")
                                    },
                                )
                            },
                        )
                        put("required", buildJsonArray { add(JsonPrimitive("destination")) })
                    },
                )
            },
        )
        add(
            buildJsonObject {
                put("type", "function")
                put("name", "analyze_ui_with_ui_tree")
                put("description", "Analyze the app ui-tree and describe its content elements.")
            },
        )
        add(
            buildJsonObject {
                put("type", "function")
                put("name", "goto_item")
                put("description", "Goto/select/scroll to an item in the list.")
                put(
                    "parameters",
                    buildJsonObject {
                        put("type", "object")
                        put(
                            "properties",
                            buildJsonObject {
                                put("index", buildJsonObject { put("type", "number") })
                            },
                        )
                        put("required", buildJsonArray { add(JsonPrimitive("index")) })
                    },
                )
            },
        )
    }
}

private fun JsonObject.requireString(key: String): String {
    val value = this[key] ?: throw RealtimeProtocolException("missing $key")
    if (value !is JsonPrimitive || !value.isString) {
        throw RealtimeProtocolException("$key is not a string")
    }
    return value.content
}

private fun JsonObject.lenientString(key: String): String? {
    val value = this[key] as? JsonPrimitive ?: return null
    return if (value.isString) value.content else null
}

private fun JsonObject.textOrEmpty(key: String): String = lenientString(key).orEmpty()

private fun JsonObject.optionalItemId(): String? =
    lenientString("item_id")?.takeIf { it.isNotBlank() }

private fun JsonObject.optionalLong(key: String): Long? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value.isString) return null
    return value.longOrNull
}
