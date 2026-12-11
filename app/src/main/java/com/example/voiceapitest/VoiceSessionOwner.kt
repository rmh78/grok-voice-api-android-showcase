package com.example.voiceapitest

internal class VoiceSessionOwner<T>(
    private val disconnect: () -> Unit,
    private val onUndelivered: (T) -> Unit = {},
    private val awaitMillis: Long = 2_000,
) {
    private val lock = Object()
    private val pending = ArrayDeque<Pending<T>>()
    private var handler: ((T) -> Unit)? = null
    private var closed = false
    private var cleared = false
    private var workerExited = false

    private val worker = Thread(::loop, "voice-tools").apply {
        isDaemon = true
        start()
    }

    fun attach(handler: (T) -> Unit) {
        synchronized(lock) {
            this.handler = handler
            lock.notifyAll()
        }
    }

    fun detach(handler: (T) -> Unit) {
        synchronized(lock) {
            if (this.handler === handler) {
                this.handler = null
            }
        }
    }

    fun dispatch(call: T) {
        val inline = synchronized(lock) {
            if (workerExited) {
                true
            } else {
                pending.add(Pending(call, System.nanoTime() + awaitMillis * 1_000_000L))
                lock.notifyAll()
                false
            }
        }
        if (inline) onUndelivered(call)
    }

    fun onCleared() {
        val first = synchronized(lock) {
            if (cleared) {
                false
            } else {
                cleared = true
                closed = true
                lock.notifyAll()
                true
            }
        }
        if (Thread.currentThread() !== worker) {
            worker.join(2_000)
        }
        if (first) disconnect()
    }

    private fun loop() {
        while (true) {
            val action = synchronized(lock) { nextAction() } ?: break
            try {
                action()
            } catch (_: Throwable) {
            }
        }
    }

    private fun nextAction(): (() -> Unit)? {
        while (true) {
            if (closed) {
                if (pending.isEmpty()) {
                    workerExited = true
                    return null
                }
                val calls = pending.map { it.call }
                pending.clear()
                return { calls.forEach(onUndelivered) }
            }
            val current = handler
            if (pending.isEmpty()) {
                waitForSignal(0L)
                continue
            }
            if (current == null) {
                val remainingNs = pending.first().deadlineNs - System.nanoTime()
                if (remainingNs <= 0) {
                    val call = pending.removeFirst().call
                    return { onUndelivered(call) }
                }
                waitForSignal((remainingNs / 1_000_000L).coerceAtLeast(1L))
                continue
            }
            val call = pending.removeFirst().call
            return { current(call) }
        }
    }

    private fun waitForSignal(timeoutMs: Long) {
        try {
            if (timeoutMs <= 0L) lock.wait() else lock.wait(timeoutMs)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private data class Pending<T>(val call: T, val deadlineNs: Long)
}
