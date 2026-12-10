package com.example.voiceapitest

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UiTreeAwaitTest {
    @Test
    fun dumpEmittedFromTheTriggerIsNotLost() = runBlocking {
        val dumps = MutableSharedFlow<String>(replay = 0)
        val result = withTimeout(1_000) {
            awaitNextEmission(dumps, timeoutMs = 1_000) {
                dumps.emit("[]")
            }
        }
        assertEquals("[]", result)
    }

    @Test
    fun missingDumpReturnsNull() = runBlocking {
        val dumps = MutableSharedFlow<String>(replay = 0)
        val result = awaitNextEmission(dumps, timeoutMs = 50) {}
        assertNull(result)
    }
}
