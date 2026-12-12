package com.example.voiceapitest

import com.example.voiceapitest.protocol.ServerEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Startup hardening: a microphone that cannot be opened must fail cleanly with a reason the UI can
 * report truthfully, instead of surfacing as "permission missing" or as an exception on the caller.
 */
class MicStartupTest {
    @Test
    fun aNonPositiveMinimumBufferIsRejectedBeforeAnyRecordIsBuilt() {
        // `getMinBufferSize` returns an ERROR_* code instead of throwing on some devices.
        assertFalse(AndroidMicSource.isUsableMinBuffer(0))
        assertFalse(AndroidMicSource.isUsableMinBuffer(-1))
        assertFalse(AndroidMicSource.isUsableMinBuffer(-2))
        assertTrue(AndroidMicSource.isUsableMinBuffer(1))
        assertTrue(AndroidMicSource.isUsableMinBuffer(12_288))
    }

    @Test
    fun onlyStateInitializedCountsAsAUsableRecord() {
        assertTrue(AndroidMicSource.isInitializedState(1))
        assertFalse("STATE_UNINITIALIZED must not be used", AndroidMicSource.isInitializedState(0))
        assertFalse(AndroidMicSource.isInitializedState(-1))
    }

    @Test
    fun onlyRecordstateRecordingCountsAsAStartedRecord() {
        assertTrue(AndroidMicSource.isRecordingState(3))
        assertFalse("RECORDSTATE_STOPPED must not count", AndroidMicSource.isRecordingState(1))
        assertFalse(AndroidMicSource.isRecordingState(0))
    }

    @Test
    fun openingOnTheJvmFailsCleanlyInsteadOfThrowing() {
        // No Robolectric here: the platform stubs cannot produce a real record, which is exactly the
        // "cannot initialise" case and must be reported as such rather than escaping as an exception.
        val result = AndroidMicSource.open()
        assertTrue("expected a clean failure, got $result", result is MicOpenResult.Failed)
        assertEquals(MicFailure.NotInitialized, (result as MicOpenResult.Failed).reason)
    }

    @Test
    fun aDeniedGrantReportsThePermissionMessage() {
        assertEquals(MIC_PERMISSION_MESSAGE, micFailureMessage(MicFailure.PermissionDenied))
    }

    @Test
    fun anInitOrStartFailureNeverBlamesThePermission() {
        assertEquals(MIC_NOT_INITIALIZED_MESSAGE, micFailureMessage(MicFailure.NotInitialized))
        assertEquals(MIC_START_FAILED_MESSAGE, micFailureMessage(MicFailure.StartFailed))
        assertTrue(
            "only a denied grant may mention the permission",
            listOf(MicFailure.NotInitialized, MicFailure.StartFailed)
                .map(::micFailureMessage)
                .none { it.contains("permission", ignoreCase = true) },
        )
    }

    @Test
    fun aDeniedGrantReachesTheStatusLineAsAPermissionProblem() {
        val client = connectedClient(FailingAudio(MicFailure.PermissionDenied))
        assertEquals(MIC_PERMISSION_MESSAGE, client.status.value)
        assertFalse(client.isSpeakActive.value)
        assertEquals(MicHealthState.Error, client.micHealthState.value)
    }

    @Test
    fun anInitialisationFailureReachesTheStatusLineAsAHardwareProblem() {
        val client = connectedClient(FailingAudio(MicFailure.NotInitialized))
        assertEquals(MIC_NOT_INITIALIZED_MESSAGE, client.status.value)
        assertFalse(client.status.value.contains("permission", ignoreCase = true))
        assertFalse(client.isSpeakActive.value)
        assertEquals(MicHealthState.Error, client.micHealthState.value)
    }

    @Test
    fun aRefusedStartIsReportedSeparatelyFromAPermissionDenial() {
        val client = connectedClient(FailingAudio(MicFailure.StartFailed))
        assertEquals(MIC_START_FAILED_MESSAGE, client.status.value)
        assertFalse(client.status.value.contains("permission", ignoreCase = true))
        assertFalse(client.isSpeakActive.value)
    }

    /**
     * Connects the session first, because the mic chip is `Off` until the session is up; the failed
     * capture then has to be reported through the status line and the latched error.
     */
    private fun connectedClient(audio: AudioEngine): VoiceApiClient = client(audio).also {
        it.onServerEvent(ServerEvent.SessionUpdated)
    }

    private fun client(audio: AudioEngine): VoiceApiClient = VoiceApiClient(
        handleToolCall = { _, _, _ -> },
        debugApiKey = "",
        audio = audio,
    )

    /** An engine whose capture never starts, reporting the supplied reason. */
    private class FailingAudio(private val reason: MicFailure) : AudioEngine {
        private val level = MutableStateFlow(0f)

        override val audioLevel: StateFlow<Float> = level
        override var onPlaybackIdle: (() -> Unit)? = null

        override fun startCapture(onAudioData: (String) -> Unit): MicStartResult =
            MicStartResult.Failed(reason)

        override fun stopCapture() = Unit

        override fun isCapturing(): Boolean = false

        override fun isPlaybackActive(): Boolean = false

        override fun stopPlayback() = Unit

        override fun playAudio(base64Audio: String): Boolean = false

        override fun interruptPlayback() = Unit

        override fun openPlayback() = Unit
    }
}
