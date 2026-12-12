package com.example.voiceapitest

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.compose.rememberNavController
import com.example.voiceapitest.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class VoiceInspectorScrollTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun lateTranscriptScrollsTheCardsAndLeavesTheChromeInPlace() {
        var data by mutableStateOf(inspectorData(userTranscript = "", transcript = ""))
        composeRule.setContent {
            AppTheme {
                MainScreen(
                    data = data,
                    navController = rememberNavController(),
                    onConnectChange = {},
                    onSpeakChange = {},
                    onDumpClick = {},
                )
            }
        }
        val chromeBefore = CHROME_TEXTS.map(::topOf)
        val youCardBefore = topOf(YOU_LABEL)

        data = inspectorData(userTranscript = LONG_SPEECH, transcript = LONG_REPLY)
        composeRule.waitUntil(SCROLL_TIMEOUT_MS) { topOf(YOU_LABEL) < youCardBefore }

        CHROME_TEXTS.forEach { text ->
            composeRule.onNodeWithText(text).assertIsDisplayed()
        }
        composeRule.onNodeWithText(LONG_REPLY).assertIsDisplayed()
        assertEquals(chromeBefore, CHROME_TEXTS.map(::topOf))
    }

    private fun topOf(text: String): Float = boundsOf(text).top

    private fun boundsOf(text: String) =
        composeRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    private fun inspectorData(userTranscript: String, transcript: String) = MainScreenData(
        audioLevel = 0.4f,
        buttonsEnabled = true,
        isConnected = true,
        isSpeakActive = true,
        status = "Ready to speak \u00B7 session a3f9c2d1",
        lastTool = "navigate_to_screen",
        userTranscript = userTranscript,
        transcript = transcript,
    )

    private companion object {
        const val YOU_LABEL = "You"
        const val LAST_TOOL = "Last tool"
        const val SCROLL_TIMEOUT_MS = 5_000L
        val CHROME_TEXTS = listOf("Voice Inspector", "Mute", "Level", "Ready to speak", LAST_TOOL)

        const val LONG_SPEECH =
            "Navigate to the home screen and then open favorites. " +
                "Lorem ipsum dolor sit amet, consectetur adipiscing elit. Last word."
        const val LONG_REPLY =
            "Grok is listening and will narrate the screen. " +
                "Lorem ipsum dolor sit amet, consectetur adipiscing elit. " +
                "Sed do eiusmod tempor incididunt ut labore et dolore magna aliqua. " +
                "Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris. " +
                "Duis aute irure dolor in reprehenderit in voluptate velit esse cillum. " +
                "Excepteur sint occaecat cupidatat non proident, sunt in culpa qui officia. " +
                "Deserunt mollit anim id est laborum. Last word."
    }
}
