package com.example.voiceapitest

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun interface BearerTokenProvider {
    suspend fun bearerToken(): String?
}

internal object RealtimeCredentials {
    const val MISSING_STATUS =
        "No xAI credentials configured. Set XAI_API_KEY in local.properties for a debug build, " +
            "or supply an ephemeral token."

    const val TOKEN_FAILED_STATUS = "Could not obtain an xAI credential."

    fun resolveDebugKey(debugApiKey: String): Resolution {
        val credential = debugApiKey.trim()
        if (credential.isEmpty()) {
            return Resolution.Missing(MISSING_STATUS)
        }
        return Resolution.Ready("Bearer $credential")
    }

    suspend fun resolve(debugApiKey: String, provider: BearerTokenProvider?): Resolution {
        val ephemeral = provider?.bearerToken()?.trim().orEmpty()
        if (ephemeral.isNotEmpty()) {
            return Resolution.Ready("Bearer $ephemeral")
        }
        return resolveDebugKey(debugApiKey)
    }

    sealed interface Resolution {
        data class Ready(val authorizationHeader: String) : Resolution
        data class Missing(val status: String) : Resolution
    }
}

internal suspend fun resolveVoiceCredential(
    debugApiKey: String,
    provider: BearerTokenProvider?,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): RealtimeCredentials.Resolution = withContext(dispatcher) {
    RealtimeCredentials.resolve(debugApiKey, provider)
}
