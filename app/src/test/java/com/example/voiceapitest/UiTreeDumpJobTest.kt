package com.example.voiceapitest

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UiTreeDumpJobTest {
    @Test
    fun activityDestroyDuringDumpStillSendsTheTreeOnce() {
        val session = SupervisorJob()
        val activity = SupervisorJob()
        val scope = CoroutineScope(session + Dispatchers.Default)
        val outputs = CopyOnWriteArrayList<String>()
        val started = CountDownLatch(1)
        val release = CompletableDeferred<String>()
        UiTreeDumpJob(
            scope = scope,
            awaitDump = {
                started.countDown()
                release.await()
            },
            send = { outputs.add(it.output) },
        ).start("call-1")
        assertTrueTimed(started.await(1, TimeUnit.SECONDS))
        activity.cancel()
        release.complete("[tree]")
        assertEquals(listOf("[tree]"), awaitOutputs(outputs, 1))
        session.cancel()
    }

    @Test
    fun ownerClearDuringDumpSendsUiUnavailableOnce() {
        val session = SupervisorJob()
        val scope = CoroutineScope(session + Dispatchers.Default)
        val outputs = CopyOnWriteArrayList<String>()
        val started = CountDownLatch(1)
        val job = UiTreeDumpJob(
            scope = scope,
            awaitDump = {
                started.countDown()
                CompletableDeferred<String>().await()
            },
            send = { outputs.add(it.output) },
        )
        job.start("call-9")
        assertTrueTimed(started.await(1, TimeUnit.SECONDS))
        job.abandon()
        session.cancel()
        assertEquals(listOf("ui unavailable"), awaitOutputs(outputs, 1))
    }

    @Test
    fun dumpTimeoutKeepsTheExistingReply() {
        val session = SupervisorJob()
        val scope = CoroutineScope(session + Dispatchers.Default)
        val outputs = CopyOnWriteArrayList<String>()
        UiTreeDumpJob(
            scope = scope,
            timeoutMs = 40,
            awaitDump = {
                delay(5_000)
                "late"
            },
            send = { outputs.add(it.output) },
        ).start("call-3")
        assertEquals(listOf("no ui tree received"), awaitOutputs(outputs, 1))
        assertEquals(5_000L, UiTreeDumpJob.TIMEOUT_MS)
        session.cancel()
    }

    @Test
    fun readUsesTheReaderAttachedAfterTheDumpStarts() = runBlocking {
        val readers = CurrentReader()
        val read = withTimeout(1_000) {
            val pending = CompletableDeferred<String?>()
            CoroutineScope(Dispatchers.Default).launch {
                pending.complete(readers.read())
            }
            delay(40)
            readers.attach { "[from-new-activity]" }
            pending.await()
        }
        assertEquals("[from-new-activity]", read)
    }

    private fun awaitOutputs(outputs: CopyOnWriteArrayList<String>, count: Int): List<String> {
        val deadline = System.currentTimeMillis() + 1_000
        while (outputs.size < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        return outputs.toList()
    }

    private fun assertTrueTimed(value: Boolean) {
        org.junit.Assert.assertTrue(value)
    }
}
