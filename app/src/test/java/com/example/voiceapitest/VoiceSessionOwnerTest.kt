package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionOwnerTest {
    @Test
    fun recreationDeliversTheToolCallToTheNewUiAndDoesNotDisconnect() {
        var disconnects = 0
        val owner = VoiceSessionOwner<String>(disconnect = { disconnects += 1 })
        val seen = mutableListOf<String>()
        val first: (String) -> Unit = { seen.add("first:$it") }
        val second: (String) -> Unit = { seen.add("second:$it") }

        owner.attach(first)
        assertTrue(owner.dispatch("before"))
        owner.detach(first)
        assertEquals(0, disconnects)

        val delivered = Thread { assertTrue(owner.dispatch("during-gap")) }
        delivered.start()
        owner.attach(second)
        delivered.join(2_000)
        assertFalse(delivered.isAlive)
        owner.detach(first)
        assertTrue(owner.dispatch("after"))
        assertEquals(listOf("first:before", "second:during-gap", "second:after"), seen)
        assertEquals(0, disconnects)

        owner.onCleared()
        owner.onCleared()
        assertEquals(1, disconnects)
        assertFalse(owner.dispatch("after-clear"))
    }

    @Test
    fun dispatchFailsFastWhenTheOwnerIsCleared() {
        var disconnects = 0
        val owner = VoiceSessionOwner<String>(
            disconnect = { disconnects += 1 },
            awaitMillis = 5_000,
        )
        val waiter = Thread { assertFalse(owner.dispatch("late")) }
        waiter.start()
        owner.onCleared()
        waiter.join(1_000)
        assertFalse(waiter.isAlive)
        assertEquals(1, disconnects)
    }
}
