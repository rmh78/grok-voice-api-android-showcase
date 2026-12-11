package com.example.voiceapitest

fun interface BearerTokenProvider {
    fun bearerToken(): String?
}

internal object RealtimeCredentials {
    const val MISSING_STATUS =
        "No xAI credentials configured. Set XAI_API_KEY in local.properties for a debug build, " +
            "or supply an ephemeral token."

    fun resolve(debugApiKey: String, provider: BearerTokenProvider?): Resolution {
        val ephemeral = provider?.bearerToken()?.trim().orEmpty()
        val credential = ephemeral.ifBlank { debugApiKey.trim() }
        if (credential.isEmpty()) {
            return Resolution.Missing(MISSING_STATUS)
        }
        return Resolution.Ready("Bearer $credential")
    }

    sealed interface Resolution {
        data class Ready(val authorizationHeader: String) : Resolution
        data class Missing(val status: String) : Resolution
    }
}
