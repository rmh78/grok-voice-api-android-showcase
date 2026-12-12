package com.example.voiceapitest.protocol

internal sealed interface ServerEvent {
    val type: String

    data object ConversationCreated : ServerEvent {
        override val type = "conversation.created"
    }

    data object SessionUpdated : ServerEvent {
        override val type = "session.updated"
    }

    data object SpeechStarted : ServerEvent {
        override val type = "input_audio_buffer.speech_started"
    }

    data object SpeechStopped : ServerEvent {
        override val type = "input_audio_buffer.speech_stopped"
    }

    data object InputAudioBufferCommitted : ServerEvent {
        override val type = "input_audio_buffer.committed"
    }

    data object ConversationItemCreated : ServerEvent {
        override val type = "conversation.item.created"
    }

    data object ResponseCreated : ServerEvent {
        override val type = "response.created"
    }

    data class ResponseAudioDelta(
        val delta: String,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "response.output_audio.delta"
            const val LEGACY_TYPE = "response.audio.delta"
        }
    }

    data class ResponseAudioTranscriptDelta(
        val delta: String,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "response.output_audio_transcript.delta"
            const val LEGACY_TYPE = "response.audio_transcript.delta"
        }
    }

    data class InputAudioTranscriptionUpdated(
        val transcript: String,
        val itemId: String? = null,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "conversation.item.input_audio_transcription.updated"
        }
    }

    data class InputAudioTranscriptionCompleted(
        val transcript: String,
        val itemId: String? = null,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "conversation.item.input_audio_transcription.completed"
        }
    }

    data class InputAudioTranscriptionDelta(
        val delta: String,
        val itemId: String? = null,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "conversation.item.input_audio_transcription.delta"
        }
    }

    data class Error(
        val errorType: String? = null,
        val code: String? = null,
        val message: String? = null,
        val param: String? = null,
        val causeEventId: String? = null,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "error"
        }
    }

    data class ResponseFunctionCallArgumentsDone(
        val name: String,
        val argumentsJson: String,
        val callId: String,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "response.function_call_arguments.done"
        }
    }

    data class Ping(
        val timestamp: Long? = null,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "ping"
        }
    }

    data class Unknown(
        override val type: String,
    ) : ServerEvent
}

internal data class ToolResult(
    val callId: String,
    val output: String,
)

internal sealed interface ClientEvent {
    data class SessionUpdate(
        val sampleRate: Int,
    ) : ClientEvent

    data class InputAudioBufferAppend(
        val audioBase64: String,
    ) : ClientEvent

    data class FunctionCallOutput(
        val callId: String,
        val output: String,
    ) : ClientEvent

    data class ResponseCreate(
        val instructions: String? = null,
    ) : ClientEvent
}

internal class RealtimeProtocolException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)
