package com.example.voiceapitest

/**
 * Which replies still owe the audio path to half duplex.
 *
 * Two replies can overlap. A tool call ends reply #1, the client asks for a follow-up (reply #2) at
 * once, and #1's audio is still draining when #2 is requested or has already started. A single "a reply
 * is pending" flag cannot describe that: #1's release then arrives after #2 owns the audio path, and a
 * flag lets that late release reopen the microphone under #2.
 *
 * The tracker keeps both windows a reply passes through:
 *
 * - a `response.create` this client sent that the server has not answered with `response.created` yet,
 *   counted by [onRequestSent].
 * - a `response.created` with no `response.done` yet, tracked by [onResponseStarted] and
 *   [onResponseFinished].
 *
 * It also tracks whether a reply's audio has been heard. Replies share one sink, and a sink drains once,
 * so a single release can finish several replies: reply #1's 1.9 s and reply #2's 3.8 s can be queued
 * into the same `AudioTrack` and leave it together in one [onSinkReleased]. A reply's audio is therefore
 * tagged with the sink it was written into, and a release only ends the replies in the sink that drained.
 *
 * Capture may reopen only when [isBusy] is false, which holds while a reply is requested, while a started
 * reply has not ended, or while its audio sits in a sink. A reply that ended and drained is finished, so a
 * release can never leave the gate engaged forever.
 */
internal class ReplyTracker {
    private val lock = Any()

    private class Reply {
        var done = false

        /** The sink holding this reply's audio, or null when it has none left to hear. */
        var sink: Int? = null
    }

    /** Requests this client sent that the server has not answered with `response.created` yet. */
    private var requested = 0

    /** Replies that started and have not both ended and drained, in start order. */
    private val live = LinkedHashMap<Int, Reply>()

    private var generation = 0

    /** The sink currently collecting audio. A drain closes it and opens the next one. */
    private var sink = 0

    /**
     * A `response.create` went out, so a reply is coming before the server confirms it. Capture has to
     * stay closed from here, not from the server's `response.created`.
     */
    fun onRequestSent() = synchronized(lock) {
        requested += 1
    }

    /**
     * A reply this client asked for was refused. Without this, a `response.create` the server rejects
     * would keep capture closed for the rest of the session.
     */
    fun onRequestFailed() = synchronized(lock) {
        if (requested > 0) requested -= 1
    }

    /**
     * A reply started. It consumes the client's own pending request when there is one, which is what
     * keeps a follow-up from counting twice. Returns the reply's generation.
     */
    fun onResponseStarted(): Int = synchronized(lock) {
        if (requested > 0) requested -= 1
        val started = ++generation
        live[started] = Reply()
        started
    }

    /**
     * Audio of the newest reply is reaching the sink. A reply that keeps writing stays in the same sink,
     * however many deltas it sends.
     */
    fun onAudioWritten() = synchronized(lock) {
        val newest = live.values.lastOrNull() ?: return@synchronized
        if (newest.sink == null) newest.sink = sink
    }

    /**
     * A reply reported `response.done`. The event carries no id, and because the server answers one reply
     * at a time, replies end in the order they started, so this is the newest reply that has not reported
     * it yet. A reply with no audio left to hear ends here; one still playing waits for its sink.
     */
    fun onResponseFinished() = synchronized(lock) {
        val ending = live.values.lastOrNull { !it.done } ?: return@synchronized
        ending.done = true
        pruneFinished()
    }

    /**
     * The sink drained, stopped and was released, so every reply whose audio was queued into it has now
     * been heard, however many replies that is.
     *
     * This is also the fallback for a `response.done` that never arrives: a reply in that sink has no
     * audio left, so nothing is left to wait for. Returns whether any reply is still busy.
     */
    fun onSinkReleased(): Boolean = synchronized(lock) {
        for (reply in live.values) {
            if (reply.sink == sink) reply.sink = null
        }
        sink += 1
        pruneFinished()
        requested > 0 || live.isNotEmpty()
    }

    /** Drops every window, for a disconnect or an error no reply can recover from. */
    fun reset() = synchronized(lock) {
        requested = 0
        live.clear()
        sink = 0
    }

    /** True while a reply is requested, or started and not both ended and drained. */
    fun isBusy(): Boolean = synchronized(lock) { requested > 0 || live.isNotEmpty() }

    private fun pruneFinished() {
        live.values.removeAll { it.done && it.sink == null }
    }
}
