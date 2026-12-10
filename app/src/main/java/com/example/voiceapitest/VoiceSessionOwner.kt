package com.example.voiceapitest

internal class VoiceSessionOwner<T>(
    private val disconnect: () -> Unit,
    private val awaitMillis: Long = 2_000,
) {
    private val lock = Object()
    private var handler: ((T) -> Unit)? = null
    private var closed = false
    private var cleared = false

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

    fun dispatch(call: T): Boolean {
        val target = synchronized(lock) {
            val deadline = System.nanoTime() + awaitMillis * 1_000_000L
            while (handler == null && !closed && System.nanoTime() < deadline) {
                val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
                try {
                    lock.wait(remainingMs)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@synchronized null
                }
            }
            if (closed) null else handler
        } ?: return false
        target(call)
        return true
    }

    fun onCleared() {
        val first = synchronized(lock) {
            if (cleared) {
                false
            } else {
                cleared = true
                closed = true
                handler = null
                lock.notifyAll()
                true
            }
        }
        if (first) disconnect()
    }
}
