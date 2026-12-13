package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reply overlap a tool call creates, at the level of [ReplyTracker]. A live session on `voice37`
 * hung because two replies shared one `AudioTrack`: reply #1's 1.9 s and reply #2's 3.8 s were queued
 * into the same sink, the sink drained once, and the tracker waited for a second release that never
 * came.
 */
class ReplyTrackerTest {
    @Test
    fun oneReleaseFinishesBothRepliesThatSharedASink() {
        val replies = trackerWithTwoRepliesSharingOneSink()

        val stillBusy = replies.onSinkReleased()

        assertFalse("one drained sink finishes every reply that shared it", stillBusy)
        assertFalse(replies.isBusy())
    }

    @Test
    fun aReleaseBeforeTheSecondReplyFinishesHoldsTheGate() {
        val replies = ReplyTracker()
        replies.onResponseStarted()
        replies.onAudioWritten()
        replies.onResponseFinished()
        replies.onRequestSent()
        replies.onResponseStarted()
        replies.onAudioWritten()

        val stillBusy = replies.onSinkReleased()

        assertTrue("reply #2 has not reported response.done", stillBusy)

        replies.onResponseFinished()
        assertFalse("reply #2 ended and its audio already drained", replies.isBusy())
    }

    @Test
    fun aRequestWithNoReplyYetHoldsTheGate() {
        val replies = ReplyTracker()
        replies.onResponseStarted()
        replies.onAudioWritten()
        replies.onResponseFinished()

        replies.onRequestSent()

        assertTrue("a response.create is still coming", replies.isBusy())
        assertTrue(replies.onSinkReleased())

        replies.onResponseStarted()
        assertTrue("the follow-up reply owns the audio path now", replies.isBusy())
        replies.onAudioWritten()
        replies.onResponseFinished()
        assertFalse(replies.onSinkReleased())
    }

    @Test
    fun aTextOnlyReplyEndsWithoutASink() {
        val replies = ReplyTracker()
        replies.onResponseStarted()

        replies.onResponseFinished()

        assertFalse("a reply with no audio ends on response.done", replies.isBusy())
    }

    @Test
    fun aRefusedRequestDoesNotHoldTheGate() {
        val replies = ReplyTracker()
        replies.onRequestSent()

        replies.onRequestFailed()

        assertFalse(replies.isBusy())
    }

    @Test
    fun aReleaseBeforeResponseDoneHoldsTheGateUntilItArrives() {
        val replies = ReplyTracker()
        replies.onResponseStarted()
        replies.onAudioWritten()

        val stillBusy = replies.onSinkReleased()

        assertTrue("the reply is still in flight on the server", stillBusy)

        // The late `response.done` is what finally ends it, so the gate cannot stay engaged.
        replies.onResponseFinished()
        assertFalse(replies.isBusy())
    }

    @Test
    fun threeRepliesSharingOneSinkEndTogether() {
        val replies = ReplyTracker()
        repeat(3) {
            replies.onResponseStarted()
            replies.onAudioWritten()
            replies.onResponseFinished()
        }
        assertTrue("nothing drained yet", replies.isBusy())

        assertFalse("one sink, one release, three replies", replies.onSinkReleased())
    }

    /**
     * The exact sequence from the hung session: reply #1 plays and calls a tool, the client asks for a
     * follow-up, reply #2 is queued into the same still-draining sink, and both leave it together.
     */
    private fun trackerWithTwoRepliesSharingOneSink(): ReplyTracker {
        val replies = ReplyTracker()
        replies.onResponseStarted()
        replies.onAudioWritten()
        replies.onResponseFinished()
        replies.onRequestSent()
        replies.onResponseStarted()
        replies.onAudioWritten()
        replies.onResponseFinished()
        return replies
    }
}
