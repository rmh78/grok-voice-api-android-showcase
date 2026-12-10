package com.example.voiceapitest.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolCallBatchTest {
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
                ClientEvent.ResponseCreate,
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
                ClientEvent.ResponseCreate,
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
                ClientEvent.ResponseCreate,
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
                ClientEvent.ResponseCreate,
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
                ClientEvent.ResponseCreate,
            ),
            sent,
        )
    }
}
