package com.example.voiceapitest.protocol

internal class ToolCallBatch(
    private val send: (List<ClientEvent>) -> Unit,
) {
    private val callIds = LinkedHashSet<String>()
    private val outputs = LinkedHashMap<String, String>()
    private var responseDone = false

    @Synchronized
    fun onFunctionCall(callId: String) {
        callIds.add(callId)
    }

    @Synchronized
    fun onOutput(callId: String, output: String) {
        if (callId !in callIds || callId in outputs) return
        outputs[callId] = output
        flush()
    }

    @Synchronized
    fun onResponseDone() {
        responseDone = true
        flush()
    }

    private fun flush() {
        if (!responseDone || callIds.isEmpty() || callIds.any { it !in outputs }) {
            if (responseDone && callIds.isEmpty()) {
                responseDone = false
            }
            return
        }
        send(
            RealtimeProtocol.toolResultMessages(
                callIds.map { callId ->
                    ToolResult(callId = callId, output = outputs.getValue(callId))
                },
            ),
        )
        callIds.clear()
        outputs.clear()
        responseDone = false
    }
}
