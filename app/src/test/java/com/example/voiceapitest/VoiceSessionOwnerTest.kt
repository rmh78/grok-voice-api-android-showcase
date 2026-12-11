package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class VoiceSessionOwnerTest {
    @Test
    fun recreationDeliversTheToolCallToTheNewUiAndDoesNotDisconnect() {
        var disconnects = 0
        val owner = VoiceSessionOwner<String>(disconnect = { disconnects += 1 })
        val seen = CopyOnWriteArrayList<String>()
        val first: (String) -> Unit = { seen.add("first:$it") }
        val second: (String) -> Unit = { seen.add("second:$it") }

        owner.attach(first)
        owner.dispatch("before")
        assertTrue(waitUntil(1_000) { seen.toList() == listOf("first:before") })
        owner.detach(first)
        assertEquals(0, disconnects)

        owner.dispatch("during-gap")
        owner.attach(second)
        owner.detach(first)
        owner.dispatch("after")
        assertTrue(
            waitUntil(1_000) {
                seen.toList() == listOf("first:before", "second:during-gap", "second:after")
            },
        )
        assertEquals(0, disconnects)

        owner.onCleared()
        owner.onCleared()
        assertEquals(1, disconnects)
        owner.dispatch("after-clear")
        assertEquals(
            listOf("first:before", "second:during-gap", "second:after"),
            seen.toList(),
        )
    }

    @Test
    fun dispatchFailsFastWhenTheOwnerIsCleared() {
        var disconnects = 0
        val missed = CopyOnWriteArrayList<String>()
        val owner = VoiceSessionOwner<String>(
            disconnect = { disconnects += 1 },
            onUndelivered = { missed.add(it) },
            awaitMillis = 5_000,
        )
        val caller = Thread { owner.dispatch("late") }
        caller.start()
        caller.join(200)
        assertFalse(caller.isAlive)
        owner.onCleared()
        assertEquals(1, disconnects)
        assertEquals(listOf("late"), missed.toList())
    }

    @Test
    fun detachedDispatchReturnsBeforeTheHandlerRuns() {
        val seen = CopyOnWriteArrayList<String>()
        val owner = VoiceSessionOwner<String>(
            disconnect = {},
            awaitMillis = 2_000,
        )
        val started = System.nanoTime()
        owner.dispatch("gap")
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs < 200)
        assertTrue(seen.isEmpty())
        owner.attach { seen.add(it) }
        assertTrue(waitUntil(1_000) { seen.toList() == listOf("gap") })
        owner.onCleared()
    }

    @Test
    fun handlerRunsOffTheCallingThread() {
        val owner = VoiceSessionOwner<String>(disconnect = {})
        val ranOn = AtomicReference<Thread>()
        val done = CountDownLatch(1)
        owner.attach {
            ranOn.set(Thread.currentThread())
            done.countDown()
        }
        val caller = Thread.currentThread()
        owner.dispatch("now")
        assertTrue(done.await(1, TimeUnit.SECONDS))
        assertTrue(ranOn.get() !== caller)
        owner.onCleared()
    }

    @Test
    fun timeoutAndClearAnswerUiUnavailable() {
        val missed = CopyOnWriteArrayList<String>()
        val owner = VoiceSessionOwner<String>(
            disconnect = {},
            onUndelivered = { missed.add(it) },
            awaitMillis = 80,
        )
        owner.dispatch("late")
        assertTrue(waitUntil(1_000) { missed.toList() == listOf("late") })

        val cleared = CopyOnWriteArrayList<String>()
        var disconnects = 0
        val held = VoiceSessionOwner<String>(
            disconnect = { disconnects += 1 },
            onUndelivered = { cleared.add(it) },
            awaitMillis = 5_000,
        )
        held.dispatch("still-waiting")
        held.onCleared()
        assertEquals(1, disconnects)
        assertEquals(listOf("still-waiting"), cleared.toList())
        owner.onCleared()
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }
}
