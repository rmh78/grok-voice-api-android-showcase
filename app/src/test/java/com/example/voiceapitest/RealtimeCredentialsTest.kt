package com.example.voiceapitest

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Executors

class RealtimeCredentialsTest {
    @Test
    fun providerTokenWinsOverDebugKey() = runBlocking {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "debug-key",
            provider = BearerTokenProvider { " ephemeral-token " },
        )
        assertEquals(
            RealtimeCredentials.Resolution.Ready("Bearer ephemeral-token"),
            resolution,
        )
    }

    @Test
    fun blankProviderFallsBackToDebugKey() = runBlocking {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "debug-key",
            provider = BearerTokenProvider { "   " },
        )
        assertEquals(
            RealtimeCredentials.Resolution.Ready("Bearer debug-key"),
            resolution,
        )
    }

    @Test
    fun nullProviderFallsBackToDebugKey() = runBlocking {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "debug-key",
            provider = null,
        )
        assertEquals(
            RealtimeCredentials.Resolution.Ready("Bearer debug-key"),
            resolution,
        )
    }

    @Test
    fun nullTokenFallsBackToDebugKey() = runBlocking {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "debug-key",
            provider = BearerTokenProvider { null },
        )
        assertEquals(
            RealtimeCredentials.Resolution.Ready("Bearer debug-key"),
            resolution,
        )
    }

    @Test
    fun trimmedDebugKeyIsUsedWhenProviderIsBlank() = runBlocking {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "  debug-key  ",
            provider = BearerTokenProvider { "" },
        )
        assertEquals(
            RealtimeCredentials.Resolution.Ready("Bearer debug-key"),
            resolution,
        )
    }

    @Test
    fun nullProviderAndBlankKeyAreMissing() = runBlocking {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "",
            provider = null,
        )
        assertTrue(resolution is RealtimeCredentials.Resolution.Missing)
    }

    @Test
    fun bothMissing() = runBlocking {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "   ",
            provider = BearerTokenProvider { null },
        )
        val missing = resolution as RealtimeCredentials.Resolution.Missing
        assertTrue(missing.status.isNotBlank())
        assertFalse(missing.status.contains("Bearer"))
        assertEquals(RealtimeCredentials.MISSING_STATUS, missing.status)
    }

    @Test
    fun providerExceptionPropagates() = runBlocking {
        val provider = BearerTokenProvider { throw IllegalStateException("secret-token") }
        try {
            RealtimeCredentials.resolve("debug-key", provider)
            fail("expected the provider exception")
        } catch (error: IllegalStateException) {
            assertEquals("secret-token", error.message)
        }
    }

    @Test
    fun voiceCredentialResolveLeavesTheCallerThread() = runBlocking {
        val caller = Thread.currentThread()
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            val resolution = resolveVoiceCredential(
                debugApiKey = "debug-key",
                provider = BearerTokenProvider {
                    assertTrue(Thread.currentThread() !== caller)
                    "ephemeral-token"
                },
                dispatcher = dispatcher,
            )
            assertEquals(
                RealtimeCredentials.Resolution.Ready("Bearer ephemeral-token"),
                resolution,
            )
        } finally {
            dispatcher.close()
        }
    }
}
