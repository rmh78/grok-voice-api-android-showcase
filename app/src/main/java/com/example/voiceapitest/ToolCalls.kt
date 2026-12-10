package com.example.voiceapitest

import com.example.voiceapitest.protocol.ToolResult

internal data class GotoItemResult(
    val scrollIndex: Int?,
    val output: String,
)

internal fun gotoItem(index: Int): GotoItemResult {
    if (index !in 1..20) {
        return GotoItemResult(scrollIndex = null, output = "index $index is outside 1..20.")
    }
    val scrollIndex = index - 1
    return GotoItemResult(
        scrollIndex = scrollIndex,
        output = "scrolled to item with index: $scrollIndex",
    )
}

internal fun uiTreeReply(callId: String, dump: String?): ToolResult =
    ToolResult(callId = callId, output = dump ?: "no ui tree received")
