package com.example.voiceapitest

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class CredentialConnect(
    private val scope: CoroutineScope,
    private val resolve: suspend () -> RealtimeCredentials.Resolution,
    private val open: (authorizationHeader: String) -> Unit,
    private val onBlocked: (status: String) -> Unit,
) {
    private val lock = Any()
    private var attempt = 0
    private var job: Job? = null

    fun connect() {
        val current: Int
        val previous: Job?
        synchronized(lock) {
            current = ++attempt
            previous = job
            job = null
        }
        previous?.cancel()
        val next = scope.launch {
            val resolution = try {
                resolve()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                synchronized(lock) {
                    if (current == attempt) {
                        onBlocked(RealtimeCredentials.TOKEN_FAILED_STATUS)
                    }
                }
                return@launch
            }
            synchronized(lock) {
                if (current != attempt) {
                    return@launch
                }
                when (resolution) {
                    is RealtimeCredentials.Resolution.Missing -> onBlocked(resolution.status)
                    is RealtimeCredentials.Resolution.Ready -> open(resolution.authorizationHeader)
                }
            }
        }
        synchronized(lock) {
            if (current == attempt) {
                job = next
            } else {
                next.cancel()
            }
        }
    }

    fun disconnect() {
        val running: Job?
        synchronized(lock) {
            attempt++
            running = job
            job = null
        }
        running?.cancel()
    }
}
