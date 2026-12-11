package com.example.voiceapitest

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class StudioSplitLayoutMode {
    Vertical,
    SideBySide,
}

private val StudioCompactWidth: Dp = 600.dp

fun studioSplitLayoutMode(width: Dp, height: Dp): StudioSplitLayoutMode {
    val compactPortrait = width < StudioCompactWidth && width <= height
    return if (compactPortrait) {
        StudioSplitLayoutMode.Vertical
    } else {
        StudioSplitLayoutMode.SideBySide
    }
}
