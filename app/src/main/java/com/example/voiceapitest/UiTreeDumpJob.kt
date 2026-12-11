package com.example.voiceapitest

import com.example.voiceapitest.protocol.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class UiTreeDumpJob(
    private val scope: CoroutineScope,
    private val awaitDump: suspend () -> String?,
    private val send: (ToolResult) -> Unit,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    private val lock = Any()
    private val inFlight = mutableSetOf<String>()
    private var abandoned = false

    fun start(callId: String) {
        val giveUp = synchronized(lock) {
            if (abandoned) {
                true
            } else {
                inFlight.add(callId)
                false
            }
        }
        if (giveUp) {
            send(ToolResult(callId, UNAVAILABLE))
            return
        }
        scope.launch {
            try {
                val dump = withTimeoutOrNull(timeoutMs) { awaitDump() }
                if (claim(callId)) send(uiTreeReply(callId, dump))
            } catch (cancelled: CancellationException) {
                if (claim(callId)) send(ToolResult(callId, UNAVAILABLE))
                throw cancelled
            }
        }
    }

    fun abandon() {
        val ids = synchronized(lock) {
            abandoned = true
            val ids = inFlight.toList()
            inFlight.clear()
            ids
        }
        ids.forEach { send(ToolResult(it, UNAVAILABLE)) }
    }

    private fun claim(callId: String): Boolean = synchronized(lock) {
        inFlight.remove(callId)
    }

    companion object {
        const val TIMEOUT_MS = 5_000L
        const val UNAVAILABLE = "ui unavailable"
    }
}
