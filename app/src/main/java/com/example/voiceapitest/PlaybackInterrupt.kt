package com.example.voiceapitest

internal interface PlaybackOutput {
    fun pause()

    fun flush()

    fun play()
}

internal fun flushPlaybackOutput(output: PlaybackOutput) {
    output.pause()
    output.flush()
    output.play()
}

internal fun writeUnlessStale(
    stale: () -> Boolean,
    write: () -> Unit,
    flush: () -> Unit,
) {
    if (stale()) {
        flush()
        return
    }
    write()
    if (stale()) {
        flush()
    }
}
