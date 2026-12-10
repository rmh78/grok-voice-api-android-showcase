package com.example.voiceapitest.protocol

internal class ToolCallBatch(
    private val send: (List<ClientEvent>) -> Unit,
) {
    fun onFunctionCall(callId: String) = Unit

    fun onOutput(callId: String, output: String) {
        send(RealtimeProtocol.toolResultMessages(callId, output))
    }

    fun onResponseDone() = Unit
}
