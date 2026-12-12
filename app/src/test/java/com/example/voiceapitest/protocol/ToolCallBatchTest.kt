package com.example.voiceapitest.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolCallBatchTest {
    @Test
    fun outputsAreSentWhenResponseDoneNeverArrives() {
        val sent = mutableListOf<ClientEvent>()
        val clock = ManualClock()
        val batch = ToolCallBatch(schedule = clock::schedule) { sent += it }

        batch.onFunctionCall("c1")
        batch.onFunctionCall("c2")
        batch.onOutput("c1", "one")
        batch.onOutput("c2", "two")
        assertEquals(emptyList<ClientEvent>(), sent)

        clock.advance(TOOL_RESULT_FALLBACK_MS - 1)
        assertEquals(emptyList<ClientEvent>(), sent)

        clock.advance(1)
        assertEquals(completedTurn("c1" to "one", "c2" to "two"), sent)

        clock.advance(TOOL_RESULT_FALLBACK_MS)
        batch.onResponseDone()
        assertEquals(completedTurn("c1" to "one", "c2" to "two"), sent)
    }

    @Test
    fun aCallRecordedBeforeTheFallbackJoinsTheSameResponse() {
        val sent = mutableListOf<ClientEvent>()
        val clock = ManualClock()
        val batch = ToolCallBatch(schedule = clock::schedule) { sent += it }

        batch.onFunctionCall("c1")
        batch.onOutput("c1", "one")
        clock.advance(TOOL_RESULT_FALLBACK_MS - 1)
        assertEquals(emptyList<ClientEvent>(), sent)

        batch.onFunctionCall("c2")
        batch.onOutput("c2", "two")
        clock.advance(TOOL_RESULT_FALLBACK_MS - 1)
        assertEquals(emptyList<ClientEvent>(), sent)

        clock.advance(1)
        assertEquals(completedTurn("c1" to "one", "c2" to "two"), sent)
    }

    @Test
    fun responseDoneStillSendsOneResponseCreateAfterAllOutputs() {
        val sent = mutableListOf<ClientEvent>()
        val clock = ManualClock()
        val batch = ToolCallBatch(schedule = clock::schedule) { sent += it }

        batch.onFunctionCall("c1")
        batch.onFunctionCall("c2")
        batch.onOutput("c1", "one")
        batch.onOutput("c2", "two")
        batch.onResponseDone()
        assertEquals(completedTurn("c1" to "one", "c2" to "two"), sent)

        clock.advance(TOOL_RESULT_FALLBACK_MS)
        assertEquals(completedTurn("c1" to "one", "c2" to "two"), sent)
    }

    @Test
    fun resetLeavesNoOldCallForTheNextTurn() {
        val sent = mutableListOf<ClientEvent>()
        val clock = ManualClock()
        val batch = ToolCallBatch(schedule = clock::schedule) { sent += it }

        batch.onFunctionCall("old")
        batch.onOutput("old", "stale")
        batch.reset()
        clock.advance(TOOL_RESULT_FALLBACK_MS)
        batch.onOutput("old", "late")
        batch.onResponseDone()
        assertEquals(emptyList<ClientEvent>(), sent)

        batch.onFunctionCall("new")
        batch.onOutput("new", "fresh")
        clock.advance(TOOL_RESULT_FALLBACK_MS)
        assertEquals(completedTurn("new" to "fresh"), sent)
    }

    @Test
    fun oneResponseCreateFollowsEveryOutputOfTheTurn() {
        val sent = mutableListOf<ClientEvent>()
        val batch = ToolCallBatch { sent += it }

        batch.onFunctionCall("c1")
        batch.onOutput("c1", "one")
        batch.onFunctionCall("c2")
        batch.onOutput("c2", "two")
        assertEquals(emptyList<ClientEvent>(), sent)

        batch.onResponseDone()
        assertEquals(
            listOf(
                ClientEvent.FunctionCallOutput(callId = "c1", output = "one"),
                ClientEvent.FunctionCallOutput(callId = "c2", output = "two"),
                ClientEvent.ResponseCreate(),
            ),
            sent,
        )
    }

    @Test
    fun singleToolCallSendsOneResponseCreateAfterItsOutput() {
        val sent = mutableListOf<ClientEvent>()
        val batch = ToolCallBatch { sent += it }

        batch.onFunctionCall("c1")
        batch.onOutput("c1", "only")
        assertEquals(emptyList<ClientEvent>(), sent)

        batch.onResponseDone()
        assertEquals(
            listOf(
                ClientEvent.FunctionCallOutput(callId = "c1", output = "only"),
                ClientEvent.ResponseCreate(),
            ),
            sent,
        )
    }

    @Test
    fun responseCreateWaitsForAnOutputThatArrivesAfterResponseDone() {
        val sent = mutableListOf<ClientEvent>()
        val batch = ToolCallBatch { sent += it }

        batch.onFunctionCall("c1")
        batch.onFunctionCall("c2")
        batch.onOutput("c1", "one")
        batch.onResponseDone()
        assertEquals(emptyList<ClientEvent>(), sent)

        batch.onOutput("c2", "two")
        assertEquals(
            listOf(
                ClientEvent.FunctionCallOutput(callId = "c1", output = "one"),
                ClientEvent.FunctionCallOutput(callId = "c2", output = "two"),
                ClientEvent.ResponseCreate(),
            ),
            sent,
        )
    }

    @Test
    fun theNextTurnGetsItsOwnResponseCreate() {
        val sent = mutableListOf<ClientEvent>()
        val batch = ToolCallBatch { sent += it }

        batch.onFunctionCall("c1")
        batch.onOutput("c1", "one")
        batch.onResponseDone()
        sent.clear()

        batch.onFunctionCall("c2")
        batch.onOutput("c2", "two")
        assertEquals(emptyList<ClientEvent>(), sent)

        batch.onResponseDone()
        assertEquals(
            listOf(
                ClientEvent.FunctionCallOutput(callId = "c2", output = "two"),
                ClientEvent.ResponseCreate(),
            ),
            sent,
        )
    }

    @Test
    fun aTurnWithNoToolCallDoesNotCreateAResponse() {
        val sent = mutableListOf<ClientEvent>()
        val batch = ToolCallBatch { sent += it }

        batch.onResponseDone()

        assertEquals(emptyList<ClientEvent>(), sent)
    }

    @Test
    fun aSecondOutputForTheSameCallIsIgnored() {
        val sent = mutableListOf<ClientEvent>()
        val batch = ToolCallBatch { sent += it }

        batch.onFunctionCall("c1")
        batch.onOutput("c1", "one")
        batch.onOutput("c1", "other")
        batch.onResponseDone()

        assertEquals(
            listOf(
                ClientEvent.FunctionCallOutput(callId = "c1", output = "one"),
                ClientEvent.ResponseCreate(),
            ),
            sent,
        )
    }

    private fun completedTurn(vararg results: Pair<String, String>): List<ClientEvent> =
        results.map { (callId, output) ->
            ClientEvent.FunctionCallOutput(callId = callId, output = output)
        } + ClientEvent.ResponseCreate()
}

private class ManualClock {
    private var now = 0L
    private val tasks = mutableListOf<Scheduled>()

    private class Scheduled(
        val at: Long,
        val action: () -> Unit,
        var cancelled: Boolean = false,
    )

    fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
        val scheduled = Scheduled(at = now + delayMs, action = action)
        tasks += scheduled
        return { scheduled.cancelled = true }
    }

    fun advance(ms: Long) {
        val target = now + ms
        while (true) {
            val due = tasks
                .filter { !it.cancelled && it.at <= target }
                .minByOrNull { it.at }
                ?: break
            tasks.remove(due)
            now = due.at
            due.action()
        }
        now = target
        tasks.removeAll { it.cancelled }
    }
}
