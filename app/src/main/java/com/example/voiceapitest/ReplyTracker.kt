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
 * It also keeps the order in which replies put audio into the shared sink. Every reply that wrote audio
 * produces exactly one release, in the order it wrote, so [onSinkReleased] ends the oldest reply holding
 * audio rather than whichever reply happens to be newest. That is what stops a superseded reply's late
 * release from opening the record under its successor.
 *
 * Capture may reopen only when [isBusy] is false.
 */
internal class ReplyTracker {
    private val lock = Any()

    /** Requests this client sent that the server has not answered with `response.created` yet. */
    private var requested = 0

    /** Replies that started and have not ended. */
    private val live = LinkedHashSet<Int>()

    /** Replies that wrote audio into the sink and whose release has not arrived yet, in write order. */
    private val audioOwners = ArrayDeque<Int>()

    private var generation = 0

    /** The newest reply, which is the one a reply-starting event or a delta belongs to. */
    private var newest = 0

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
        live += started
        newest = started
        started
    }

    /** Audio of the newest reply is reaching the sink, so a later release belongs to it. */
    fun onAudioWritten() = synchronized(lock) {
        if (newest == 0 || audioOwners.contains(newest)) return@synchronized
        audioOwners.addLast(newest)
    }

    /**
     * A reply reported `response.done`. The event carries no id, and the server finishes a reply before
     * it starts the next, so this is the newest live reply. A reply that still holds audio in the sink is
     * left for its release, because capture may only reopen once that audio has really been heard.
     */
    fun onResponseFinished() = synchronized(lock) {
        live.lastOrNull { !audioOwners.contains(it) }?.let(live::remove)
    }

    /**
     * The sink drained, stopped and was released, which ends the oldest reply still holding audio in it.
     * A superseded reply's late release therefore ends a reply whose audio already drained, and changes
     * nothing about the reply still playing.
     *
     * This is also the fallback for a `response.done` that never arrives: a reply whose audio drained
     * without it is finished here, so the microphone cannot stay paused for the session. Returns whether
     * any reply is still busy.
     */
    fun onSinkReleased(): Boolean = synchronized(lock) {
        audioOwners.removeFirstOrNull()?.let(live::remove)
        requested > 0 || live.isNotEmpty()
    }

    /** Drops every window, for a disconnect or an error no reply can recover from. */
    fun reset() = synchronized(lock) {
        requested = 0
        live.clear()
        audioOwners.clear()
        newest = 0
    }

    /** True while a reply is requested or has started and not ended. */
    fun isBusy(): Boolean = synchronized(lock) { requested > 0 || live.isNotEmpty() }
}
