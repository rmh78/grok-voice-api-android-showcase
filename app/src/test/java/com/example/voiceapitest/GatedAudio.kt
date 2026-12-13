package com.example.voiceapitest

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fake [AudioEngine] that models the one thing the real one gets wrong in tests: the sink.
 *
 * [AudioStreamManager] keeps a single `AudioTrack` per playback session, so replies queued back to back
 * share it and leave it in one release. A fake that fires a release whenever a test asks hid that: it
 * let every reply look like its own sink, so a merged drain never appeared in a test. Here a release
 * needs audio in the sink and closes that sink, so a test cannot invent a release the real engine would
 * never emit, and cannot fake two drains for one batch of audio.
 */
internal class GatedAudio : AudioEngine {
    /** Every `startCapture`/`stopCapture` call, in order, so a test can count record opens. */
    val calls = mutableListOf<String>()

    private var capturing = false
    private var onAudioData: ((String) -> Unit)? = null
    private val level = MutableStateFlow(0f)

    @Volatile
    var playbackActive = false

    /** Replies' audio waiting in the current sink, cleared only by a drain. */
    private var queued = 0

    /** Releases the engine actually emitted, which is at most one per drained sink. */
    var releases = 0
        private set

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
        queued = 0
    }

    override fun playAudio(base64Audio: String): Boolean {
        queued += 1
        return true
    }

    override fun interruptPlayback() {
        playbackActive = false
        queued = 0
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

    /**
     * The sink drains, stops and is released, which is the one release that covers every reply queued
     * into it. Refuses when nothing is queued, because the engine has no sink to release then.
     */
    fun drainSink() {
        check(queued > 0) { "no queued audio: the engine has no sink to release" }
        queued = 0
        releases += 1
        onPlaybackIdle?.invoke()
        onPlaybackReleased?.invoke()
    }
}
