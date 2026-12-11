package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeCredentialsTest {
    @Test
    fun providerTokenWinsOverDebugKey() {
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
    fun blankProviderFallsBackToDebugKey() {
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
    fun nullProviderFallsBackToDebugKey() {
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
    fun trimmedDebugKeyIsUsedWhenProviderIsBlank() {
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
    fun nullProviderAndBlankKeyAreMissing() {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "",
            provider = null,
        )
        assertTrue(resolution is RealtimeCredentials.Resolution.Missing)
    }

    @Test
    fun bothMissing() {
        val resolution = RealtimeCredentials.resolve(
            debugApiKey = "   ",
            provider = BearerTokenProvider { null },
        )
        val missing = resolution as RealtimeCredentials.Resolution.Missing
        assertTrue(missing.status.isNotBlank())
        assertFalse(missing.status.contains("Bearer"))
        assertEquals(
            "No xAI credentials configured. Set XAI_API_KEY in local.properties for a debug build, " +
                "or supply an ephemeral token.",
            missing.status,
        )
    }
}
