package com.example.voiceapitest

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fake [AudioEngine] for half duplex. It records what the client asked of the audio path and lets a test
 * drive a capture callback by hand, so "did this PCM leave the app" stays an observable of the client
 * rather than something the test infers from a private flag.
 */
internal class GatedAudio : AudioEngine {
    /** Every `startCapture`/`stopCapture` call, in order, so a test can count record opens. */
    val calls = mutableListOf<String>()

    private var capturing = false
    private var onAudioData: ((String) -> Unit)? = null
    private val level = MutableStateFlow(0f)

    @Volatile
    var playbackActive = false

    override val audioLevel: StateFlow<Float> = level
    override var onPlaybackIdle: (() -> Unit)? = null
    override var onPlaybackReleased: (() -> Unit)? = null
    override var halfDuplex: Boolean = false

    @Volatile
    override var inputGated: Boolean = false

    /** How many times the record was opened, which is the number that matters on the emulator. */
    val opens: Int get() = calls.count { it == "startCapture" }

    override fun startCapture(onAudioData: (String) -> Unit): MicStartResult {
        calls += "startCapture"
        capturing = true
        this.onAudioData = onAudioData
        return MicStartResult.Started(AudioStreamManager.SAMPLE_RATE)
    }

    override fun stopCapture() {
        calls += "stopCapture"
        capturing = false
        onAudioData = null
    }

    override fun isCapturing(): Boolean = capturing

    override fun isPlaybackActive(): Boolean = playbackActive

    override fun stopPlayback() {
        calls += "stopPlayback"
        playbackActive = false
    }

    override fun playAudio(base64Audio: String): Boolean = true

    override fun interruptPlayback() {
        playbackActive = false
    }

    override fun openPlayback() = Unit

    /**
     * One captured chunk arriving from the record. A gated engine drops it the way
     * [AudioStreamManager] does, so the client sees exactly what production sees.
     */
    fun captureChunk(sample: String = "pcm") {
        val callback = onAudioData ?: return
        if (inputGated) return
        callback(sample)
    }

    /** What the engine does once `AudioTrack` has drained, stopped and been released. */
    fun releasePlayback() {
        onPlaybackIdle?.invoke()
        onPlaybackReleased?.invoke()
    }
}
