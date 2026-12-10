package com.example.voiceapitest.protocol

internal const val TOOL_RESULT_FALLBACK_MS = 100L

internal class ToolCallBatch(
    private val schedule: (delayMs: Long, action: () -> Unit) -> () -> Unit = { _, _ -> {} },
    private val send: (List<ClientEvent>) -> Unit,
) {
    private val callIds = LinkedHashSet<String>()
    private val outputs = LinkedHashMap<String, String>()
    private var responseDone = false
    private var fallbackGeneration = 0
    private var cancelScheduled: (() -> Unit)? = null

    @Synchronized
    fun onFunctionCall(callId: String) {
        callIds.add(callId)
        flushIfReady()
    }

    @Synchronized
    fun onOutput(callId: String, output: String) {
        if (callId !in callIds || callId in outputs) return
        outputs[callId] = output
        flushIfReady()
    }

    @Synchronized
    fun onResponseDone() {
        responseDone = true
        flushIfReady()
    }

    @Synchronized
    fun reset() {
        cancelFallback()
        callIds.clear()
        outputs.clear()
        responseDone = false
    }

    @Synchronized
    private fun onFallback(generation: Int) {
        if (generation != fallbackGeneration) return
        cancelScheduled = null
        if (callIds.isEmpty() || callIds.any { it !in outputs }) return
        emitNow()
    }

    private fun flushIfReady() {
        if (callIds.isEmpty()) {
            responseDone = false
            cancelFallback()
            return
        }
        if (callIds.any { it !in outputs }) {
            cancelFallback()
            return
        }
        if (responseDone) {
            emitNow()
        } else {
            armFallback()
        }
    }

    private fun emitNow() {
        val results = callIds.map { callId ->
            ToolResult(callId = callId, output = outputs.getValue(callId))
        }
        callIds.clear()
        outputs.clear()
        responseDone = false
        cancelFallback()
        send(RealtimeProtocol.toolResultMessages(results))
    }

    private fun armFallback() {
        cancelFallback()
        val generation = fallbackGeneration
        cancelScheduled = schedule(TOOL_RESULT_FALLBACK_MS) { onFallback(generation) }
    }

    private fun cancelFallback() {
        fallbackGeneration += 1
        cancelScheduled?.invoke()
        cancelScheduled = null
    }
}
