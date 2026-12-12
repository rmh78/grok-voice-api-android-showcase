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

    /** Throws [IllegalStateException] when the record does not actually enter `RECORDSTATE_RECORDING`. */
    fun startRecording()

    /** Blocking read. Returns the number of samples read, or a zero/negative `AudioRecord` code. */
    fun read(buffer: FloatArray, offset: Int, size: Int): Int

    fun stop()

    fun release()
}

/** Why capture could not be established. Only [PermissionDenied] may blame `RECORD_AUDIO`. */
internal enum class MicFailure {
    /** `RECORD_AUDIO` was denied (`SecurityException`) while opening or starting the record. */
    PermissionDenied,

    /** No usable buffer size, an unsupported format, or a record that stayed uninitialised. */
    NotInitialized,

    /** A record was built but refused to enter `RECORDSTATE_RECORDING`. */
    StartFailed,
}

/**
 * Why a factory call did or did not produce a [MicSource]. Keeping the failure kind explicit is what
 * lets the UI say "permission missing" only when the grant was really denied, instead of blaming the
 * permission for a hardware or initialisation failure.
 */
internal sealed interface MicOpenResult {
    data class Opened(val source: MicSource) : MicOpenResult

    data class Failed(val reason: MicFailure) : MicOpenResult
}

/** Outcome of [AudioEngine.startCapture], so callers never have to infer a cause from a magic `0`. */
internal sealed interface MicStartResult {
    data class Started(val sampleRate: Int) : MicStartResult

    data class Failed(val reason: MicFailure) : MicStartResult
}

internal const val MIC_PERMISSION_MESSAGE = "Microphone permission is missing"

internal const val MIC_NOT_INITIALIZED_MESSAGE = "Microphone could not be initialized"

internal const val MIC_START_FAILED_MESSAGE = "Microphone failed to start"

/**
 * The status line for a capture that did not start. Only a denied `RECORD_AUDIO` grant may claim the
 * permission is missing; a hardware or initialisation failure says so instead of sending the user to
 * the permission settings for nothing.
 */
internal fun micFailureMessage(reason: MicFailure): String = when (reason) {
    MicFailure.PermissionDenied -> MIC_PERMISSION_MESSAGE
    MicFailure.NotInitialized -> MIC_NOT_INITIALIZED_MESSAGE
    MicFailure.StartFailed -> MIC_START_FAILED_MESSAGE
}
