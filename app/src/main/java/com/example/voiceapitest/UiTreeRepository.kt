package com.example.voiceapitest

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object UiTreeRepository {
    private val _uiTree = MutableSharedFlow<String>(replay = 0)
    val uiTree: SharedFlow<String> = _uiTree

    suspend fun sendUiTree(uiTreeString: String) {
        _uiTree.emit(uiTreeString)
    }
}

internal suspend fun awaitNextEmission(
    source: Flow<String>,
    timeoutMs: Long,
    trigger: () -> Unit,
): String? {
    trigger()
    return withContext(Dispatchers.IO) {
        withTimeoutOrNull(timeoutMs) { source.first() }
    }
}
