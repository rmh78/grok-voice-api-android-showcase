package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class VisionApiClientTest {
    @Test
    fun missingKeyThrowsTheCredentialStatus() {
        val client = VisionApiClient(debugApiKey = "  ")
        try {
            client.authorizationHeader()
            fail("expected missing credential")
        } catch (error: IllegalStateException) {
            assertEquals(RealtimeCredentials.MISSING_STATUS, error.message)
        }
    }

    @Test
    fun debugKeyBecomesBearerHeader() {
        val client = VisionApiClient(debugApiKey = " debug-key ")
        assertEquals("Bearer debug-key", client.authorizationHeader())
    }
}
