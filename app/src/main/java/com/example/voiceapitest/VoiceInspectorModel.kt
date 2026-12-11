package com.example.voiceapitest

import kotlin.math.ceil

internal enum class InspectorLiveState(val label: String) {
    Listening("Listening"),
    Muted("Muted"),
    Disconnected("Disconnected"),
}

internal enum class TranscriptRole {
    You,
    Grok,
}

internal data class InspectorStatusLine(
    val message: String,
    val sessionBadge: String?,
)

internal data class InspectorStatusDisplay(
    val message: String?,
    val sessionBadge: String?,
)

internal const val InspectorMeterBarCount = 18

private val StatusSessionSuffix = Regex(" \u00B7 session ([a-z0-9]{4,64})$")
private val ErrorSessionSuffix = Regex(" \\(voice session ([a-z0-9]{4,64})\\)$")

internal fun inspectorLiveState(isConnected: Boolean, isSpeakActive: Boolean): InspectorLiveState {
    return when {
        !isConnected -> InspectorLiveState.Disconnected
        isSpeakActive -> InspectorLiveState.Listening
        else -> InspectorLiveState.Muted
    }
}

internal fun activeMeterBars(level: Float, barCount: Int): Int {
    if (barCount <= 0) return 0
    val span = meterSpan(level, barCount)
    return ceil(span.toDouble()).toInt().coerceIn(0, barCount)
}

internal fun meterBarFill(level: Float, index: Int, barCount: Int): Float {
    if (barCount <= 0 || index !in 0 until barCount) return 0f
    return (meterSpan(level, barCount) - index).coerceIn(0f, 1f)
}

internal fun inspectorStatusLine(status: String): InspectorStatusLine {
    ErrorSessionSuffix.find(status)?.let { match ->
        return statusLine(status, match)
    }
    StatusSessionSuffix.find(status)?.let { match ->
        return statusLine(status, match)
    }
    return InspectorStatusLine(message = status, sessionBadge = null)
}

internal fun inspectorStatusDisplay(
    live: InspectorLiveState,
    line: InspectorStatusLine,
): InspectorStatusDisplay? {
    val repeated = live == InspectorLiveState.Disconnected &&
        line.message.equals(InspectorLiveState.Disconnected.label, ignoreCase = true)
    val message = if (repeated) null else line.message
    if (message == null && line.sessionBadge == null) return null
    return InspectorStatusDisplay(message = message, sessionBadge = line.sessionBadge)
}

internal fun transcriptHint(role: TranscriptRole, live: InspectorLiveState): String {
    if (role == TranscriptRole.Grok) return "Replies show up here"
    return when (live) {
        InspectorLiveState.Listening -> "Say something to navigate or analyze the screen\u2026"
        InspectorLiveState.Muted -> "Speak is muted"
        InspectorLiveState.Disconnected -> "Connect to start a session"
    }
}

internal fun clampedMeterLevel(level: Float): Float {
    if (level.isNaN()) return 0f
    return level.coerceIn(0f, 1f)
}

private fun meterSpan(level: Float, barCount: Int): Float {
    if (barCount <= 0) return 0f
    return clampedMeterLevel(level) * barCount.toFloat()
}

private fun statusLine(status: String, match: MatchResult): InspectorStatusLine {
    return InspectorStatusLine(
        message = status.removeRange(match.range).trimEnd(),
        sessionBadge = "session ${match.groupValues[1]}",
    )
}

internal enum class InspectorPillEmphasis {
    Primary,
    Tonal,
    Accent,
}

internal data class InspectorPill(
    val label: String,
    val enabled: Boolean,
    val emphasis: InspectorPillEmphasis,
)

internal data class LastToolPill(
    val text: String,
    val present: Boolean,
)

internal fun inspectorSessionPill(isConnected: Boolean): InspectorPill {
    return if (isConnected) {
        InspectorPill(
            label = "Disconnect",
            enabled = true,
            emphasis = InspectorPillEmphasis.Tonal,
        )
    } else {
        InspectorPill(
            label = "Connect",
            enabled = true,
            emphasis = InspectorPillEmphasis.Primary,
        )
    }
}

internal fun inspectorMicPill(isConnected: Boolean, isSpeakActive: Boolean): InspectorPill {
    return if (isSpeakActive) {
        InspectorPill(
            label = "Mute",
            enabled = isConnected,
            emphasis = InspectorPillEmphasis.Tonal,
        )
    } else {
        InspectorPill(
            label = "Unmute",
            enabled = isConnected,
            emphasis = if (isConnected) InspectorPillEmphasis.Accent else InspectorPillEmphasis.Tonal,
        )
    }
}

internal fun lastToolPill(lastTool: String): LastToolPill {
    val present = lastTool.isNotBlank()
    return LastToolPill(
        text = if (present) lastTool else "None",
        present = present,
    )
}
