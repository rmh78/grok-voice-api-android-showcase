package com.example.voiceapitest.protocol

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object RealtimeProtocol {
    private val json = Json

    private const val VOICE = "eve"
    private const val INSTRUCTIONS =
        "You are a voice assistance inside the car. Answer short and precise. Don't ask additional questions! Use tools for navigate to screens inside the app."
    private const val SERVER_VAD = "server_vad"
    private const val PCM_FORMAT = "audio/pcm"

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
            ServerEvent.ResponseAudioDelta.TYPE,
            ServerEvent.ResponseAudioDelta.LEGACY_TYPE ->
                ServerEvent.ResponseAudioDelta(obj.requireString("delta"))
            ServerEvent.ResponseAudioTranscriptDelta.TYPE,
            ServerEvent.ResponseAudioTranscriptDelta.LEGACY_TYPE ->
                ServerEvent.ResponseAudioTranscriptDelta(obj.requireString("delta"))
            ServerEvent.Error.TYPE -> parseError(obj)
            ServerEvent.ResponseFunctionCallArgumentsDone.TYPE ->
                ServerEvent.ResponseFunctionCallArgumentsDone(
                    name = obj.requireString("name"),
                    argumentsJson = obj.requireString("arguments"),
                    callId = obj.requireString("call_id"),
                )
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
            ClientEvent.ResponseCreate -> buildJsonObject {
                put("type", "response.create")
            }
        }
        return json.encodeToString(JsonElement.serializer(), element)
    }

    fun toolResultMessages(callId: String, output: String): List<ClientEvent> = listOf(
        ClientEvent.FunctionCallOutput(callId = callId, output = output),
        ClientEvent.ResponseCreate,
    )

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
                        put("input", audioFormat(sampleRate))
                        put("output", audioFormat(sampleRate))
                    },
                )
                put("tools", tools())
            },
        )
    }

    private fun parseError(obj: JsonObject): ServerEvent.Error {
        val detail = obj.requireObject("error")
        return ServerEvent.Error(
            errorType = detail.requireString("type"),
            code = detail.requireString("code"),
            message = detail.requireString("message"),
            param = detail.optionalString("param"),
            causeEventId = detail.optionalString("event_id"),
        )
    }

    private fun audioFormat(sampleRate: Int): JsonObject = buildJsonObject {
        put(
            "format",
            buildJsonObject {
                put("type", PCM_FORMAT)
                put("rate", sampleRate)
            },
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

private fun JsonObject.optionalString(key: String): String? {
    val value = this[key] ?: return null
    if (value !is JsonPrimitive || !value.isString) {
        throw RealtimeProtocolException("$key is not a string")
    }
    return value.content
}

private fun JsonObject.requireObject(key: String): JsonObject {
    val value = this[key] ?: throw RealtimeProtocolException("missing $key")
    return value as? JsonObject ?: throw RealtimeProtocolException("$key is not an object")
}
