package com.example.voiceapitest

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class StudioSplitLayoutModeTest {
    @Test
    fun phonePortraitUsesVerticalSplit() {
        assertEquals(
            StudioSplitLayoutMode.Vertical,
            studioSplitLayoutMode(width = 411.dp, height = 891.dp),
        )
    }

    @Test
    fun phoneLandscapeUsesSideBySideSplit() {
        assertEquals(
            StudioSplitLayoutMode.SideBySide,
            studioSplitLayoutMode(width = 891.dp, height = 411.dp),
        )
    }

    @Test
    fun narrowPhoneLandscapeUsesSideBySideSplit() {
        assertEquals(
            StudioSplitLayoutMode.SideBySide,
            studioSplitLayoutMode(width = 560.dp, height = 320.dp),
        )
    }

    @Test
    fun tabletPortraitUsesSideBySideSplit() {
        assertEquals(
            StudioSplitLayoutMode.SideBySide,
            studioSplitLayoutMode(width = 800.dp, height = 1280.dp),
        )
    }

    @Test
    fun tabletLandscapeUsesSideBySideSplit() {
        assertEquals(
            StudioSplitLayoutMode.SideBySide,
            studioSplitLayoutMode(width = 1280.dp, height = 800.dp),
        )
    }

    @Test
    fun compactWidthBoundaryUsesSideBySideSplit() {
        assertEquals(
            StudioSplitLayoutMode.SideBySide,
            studioSplitLayoutMode(width = 600.dp, height = 900.dp),
        )
    }
}
