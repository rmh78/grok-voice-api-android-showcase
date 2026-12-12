package com.example.voiceapitest

/**
 * The slice of `AudioRecord` the capture loop actually needs, so `AudioStreamManager` can run on the
 * JVM with a scripted source instead of a real microphone. Implementations are not thread-safe; the
 * capture loop and [AudioStreamManager.stopCapture] synchronise through the pipeline state.
 */
internal interface MicSource {
    /** Diagnostics snapshot for the `mic.open` line, read lazily so capture effects are included. */
    val openInfo: MicOpenInfo

    val audioSessionId: Int

    fun startRecording()

    /** Blocking read. Returns the number of samples read, or a zero/negative `AudioRecord` code. */
    fun read(buffer: FloatArray, offset: Int, size: Int): Int

    fun stop()

    fun release()
}
