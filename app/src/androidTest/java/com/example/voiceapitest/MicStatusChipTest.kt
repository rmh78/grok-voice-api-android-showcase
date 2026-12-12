package com.example.voiceapitest

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.compose.rememberNavController
import com.example.voiceapitest.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test

class MicStatusChipTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun disconnectedInspectorShowsTheSubtleOffChip() {
        show(micHealth = MicHealthState.Idle, isConnected = false, isSpeakActive = false)
        composeRule.onNodeWithText("Mic: Off").assertIsDisplayed()
    }

    @Test
    fun listeningInspectorShowsActive() {
        show(micHealth = MicHealthState.Active)
        composeRule.onNodeWithText("Mic: Active").assertIsDisplayed()
    }

    @Test
    fun mutedInspectorShowsMuted() {
        show(micHealth = MicHealthState.Muted, isSpeakActive = false)
        composeRule.onNodeWithText("Mic: Muted").assertIsDisplayed()
    }

    @Test
    fun digitalSilenceShowsSilent() {
        show(micHealth = MicHealthState.Silent)
        composeRule.onNodeWithText("Mic: Silent").assertIsDisplayed()
    }

    @Test
    fun osSilencingShowsSilenced() {
        show(micHealth = MicHealthState.Silenced)
        composeRule.onNodeWithText("Mic: Silenced").assertIsDisplayed()
    }

    @Test
    fun audioFocusLossShowsFocusLost() {
        show(micHealth = MicHealthState.FocusLost)
        composeRule.onNodeWithText("Mic: Focus lost").assertIsDisplayed()
    }

    @Test
    fun transientFocusLossShowsSuspendedWithAResumeHint() {
        show(micHealth = MicHealthState.Suspended)
        composeRule.onNodeWithText("Mic: Suspended").assertIsDisplayed()
        composeRule.onNodeWithText("Paused for audio focus - resumes automatically").assertIsDisplayed()
    }

    @Test
    fun digitalSilenceChipExplainsTheHostMicHint() {
        show(micHealth = MicHealthState.Silent)
        composeRule.onNodeWithText("Mic: Silent").assertIsDisplayed()
        composeRule.onNodeWithText("All-zero PCM - check the host/emulator mic").assertIsDisplayed()
    }

    @Test
    fun anActiveChipShowsNoHint() {
        show(micHealth = MicHealthState.Active)
        composeRule.onNodeWithText("Mic: Active").assertIsDisplayed()
        composeRule.onNodeWithText("All-zero PCM - check the host/emulator mic").assertDoesNotExist()
    }

    @Test
    fun captureFailureShowsError() {
        show(micHealth = MicHealthState.Error)
        composeRule.onNodeWithText("Mic: Error").assertIsDisplayed()
    }

    @Test
    fun theChipKeepsTheInspectorChromeVisible() {
        show(micHealth = MicHealthState.Silent)
        composeRule.onNodeWithText("Voice Inspector").assertIsDisplayed()
        composeRule.onNodeWithText("Listening").assertIsDisplayed()
        composeRule.onNodeWithText("Mute").assertIsDisplayed()
        composeRule.onNodeWithText("Level").assertIsDisplayed()
        composeRule.onNodeWithText("Last tool").assertIsDisplayed()
    }

    private fun show(
        micHealth: MicHealthState,
        isConnected: Boolean = true,
        isSpeakActive: Boolean = true,
    ) {
        composeRule.setContent {
            AppTheme {
                MainScreen(
                    data = MainScreenData(
                        audioLevel = 0.4f,
                        buttonsEnabled = true,
                        isConnected = isConnected,
                        isSpeakActive = isSpeakActive,
                        status = "Ready to speak \u00B7 session a3f9c2d1",
                        lastTool = "navigate_to_screen",
                        transcript = "Grok is listening.",
                        userTranscript = "Navigate to the home screen.",
                        micHealth = micHealth,
                    ),
                    navController = rememberNavController(),
                    onConnectChange = {},
                    onSpeakChange = {},
                    onDumpClick = {},
                )
            }
        }
    }
}
