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

    data class ResponseAudioDelta(
        val delta: String,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "response.audio.delta"
        }
    }

    data class ResponseAudioTranscriptDelta(
        val delta: String,
    ) : ServerEvent {
        override val type: String get() = TYPE

        companion object {
            const val TYPE = "response.audio_transcript.delta"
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

    data class Unknown(
        override val type: String,
    ) : ServerEvent
}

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

    data object ResponseCreate : ClientEvent
}

internal class RealtimeProtocolException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)
