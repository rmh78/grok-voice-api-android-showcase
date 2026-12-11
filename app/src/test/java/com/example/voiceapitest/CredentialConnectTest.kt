package com.example.voiceapitest

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialConnectTest {
    @Test
    fun providerTokenOpensWithBearerHeader() = runBlocking {
        var opened: String? = null
        val connect = CredentialConnect(
            scope = this,
            resolve = {
                RealtimeCredentials.resolve(
                    debugApiKey = "debug-key",
                    provider = BearerTokenProvider { "ephemeral-token" },
                )
            },
            open = { opened = it },
            onBlocked = {},
        )
        connect.connect()
        yield()
        assertEquals("Bearer ephemeral-token", opened)
    }

    @Test
    fun providerExceptionSetsStatusAndDoesNotOpen() = runBlocking {
        val statuses = mutableListOf<String>()
        var opened = false
        val connect = CredentialConnect(
            scope = this,
            resolve = { throw IllegalStateException("secret-token") },
            open = { opened = true },
            onBlocked = { statuses.add(it) },
        )
        connect.connect()
        yield()
        assertFalse(opened)
        assertEquals(listOf(RealtimeCredentials.TOKEN_FAILED_STATUS), statuses)
        assertFalse(statuses.single().contains("secret-token"))
    }

    @Test
    fun disconnectDuringTokenFetchDoesNotOpen() = runBlocking {
        withTimeout(2_000) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val statuses = mutableListOf<String>()
            var opened = false
            val connect = CredentialConnect(
                scope = this,
                resolve = {
                    started.complete(Unit)
                    release.await()
                    RealtimeCredentials.Resolution.Ready("Bearer stale")
                },
                open = { opened = true },
                onBlocked = { statuses.add(it) },
            )
            connect.connect()
            started.await()
            connect.disconnect()
            yield()
            release.complete(Unit)
            yield()
            assertFalse(opened)
            assertTrue(statuses.isEmpty())
        }
    }

    @Test
    fun secondConnectDropsTheCancelledToken() = runBlocking {
        withTimeout(2_000) {
            val firstStarted = CompletableDeferred<Unit>()
            val firstRelease = CompletableDeferred<Unit>()
            val opened = mutableListOf<String>()
            var calls = 0
            val connect = CredentialConnect(
                scope = this,
                resolve = {
                    calls += 1
                    if (calls == 1) {
                        firstStarted.complete(Unit)
                        firstRelease.await()
                        RealtimeCredentials.Resolution.Ready("Bearer stale")
                    } else {
                        RealtimeCredentials.Resolution.Ready("Bearer fresh")
                    }
                },
                open = { opened.add(it) },
                onBlocked = {},
            )
            connect.connect()
            firstStarted.await()
            connect.connect()
            yield()
            firstRelease.complete(Unit)
            yield()
            assertEquals(listOf("Bearer fresh"), opened)
        }
    }
}
