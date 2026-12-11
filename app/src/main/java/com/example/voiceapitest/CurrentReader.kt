package com.example.voiceapitest

import kotlinx.coroutines.delay

internal class CurrentReader {
    private val lock = Object()
    private var readTree: (suspend () -> String?)? = null

    fun attach(readTree: suspend () -> String?) {
        synchronized(lock) {
            this.readTree = readTree
        }
    }

    fun detach(readTree: suspend () -> String?) {
        synchronized(lock) {
            if (this.readTree === readTree) {
                this.readTree = null
            }
        }
    }

    suspend fun read(): String? {
        while (true) {
            val current = synchronized(lock) { readTree }
            if (current != null) return current()
            delay(POLL_MS)
        }
    }

    private companion object {
        const val POLL_MS = 20L
    }
}
