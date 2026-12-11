package com.example.voiceapitest

import android.Manifest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

class ScreenNavigationTest {
    @get:Rule(order = 0)
    val grantRecordAudio: TestRule = GrantRecordAudioRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun dismissAccessibilityPromptIfShown() {
        val deadline = System.currentTimeMillis() + ACCESSIBILITY_PROMPT_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            try {
                onView(withText(ACCESSIBILITY_PROMPT_TITLE))
                    .inRoot(isDialog())
                    .check(matches(isDisplayed()))
                onView(withText(ACCESSIBILITY_PROMPT_DISMISS))
                    .inRoot(isDialog())
                    .perform(click())
                composeRule.waitForIdle()
                return
            } catch (_: Throwable) {
                Thread.sleep(ACCESSIBILITY_PROMPT_POLL_MS)
            }
        }
    }

    @Test
    fun bottomBarOpensEachScreen() {
        screens.forEach { screen ->
            composeRule.onNodeWithText(screen.tab).performClick()
            composeRule.onNodeWithText(screen.visibleText).assertIsDisplayed()
            screen.contentDescriptions.forEach { description ->
                composeRule.onNodeWithContentDescription(description).assertIsDisplayed()
            }
        }
    }

    @Test
    fun favoritesListScrollsAndExpandsItems() {
        composeRule.onNodeWithText(FAVORITES_TAB).performClick()
        composeRule.onNodeWithText(itemTitle(1)).assertIsDisplayed()
        assertTextAbsent(itemDescription(1))

        composeRule.onNodeWithText(itemTitle(1)).performClick()
        composeRule.onNodeWithText(itemDescription(1)).assertIsDisplayed()

        composeRule.onNodeWithText(itemTitle(2)).performClick()
        assertTextAbsent(itemDescription(1))
        composeRule.onNodeWithText(itemDescription(2)).assertIsDisplayed()

        composeRule.onNodeWithText(itemTitle(2)).performClick()
        assertTextAbsent(itemDescription(2))

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(LAST_ITEM_INDEX)
        composeRule.onNodeWithText(itemTitle(LAST_ITEM_NUMBER)).assertIsDisplayed()
        assertTextOffScreen(itemTitle(1))

        composeRule.onNodeWithText(itemTitle(LAST_ITEM_NUMBER)).performClick()
        composeRule.onNodeWithText(itemDescription(LAST_ITEM_NUMBER)).assertIsDisplayed()

        composeRule.onNodeWithText(itemTitle(LAST_ITEM_NUMBER)).performClick()
        assertTextAbsent(itemDescription(LAST_ITEM_NUMBER))
    }

    private fun assertTextAbsent(text: String) {
        composeRule.onAllNodesWithText(text).assertCountEquals(0)
    }

    private fun assertTextOffScreen(text: String) {
        val nodes = composeRule.onAllNodesWithText(text)
        if (nodes.fetchSemanticsNodes().isEmpty()) {
            return
        }
        nodes[0].assertIsNotDisplayed()
    }

    private data class ScreenContent(
        val tab: String,
        val visibleText: String,
        val contentDescriptions: List<String> = emptyList(),
    )

    private companion object {
        const val FAVORITES_TAB = "Favorites"
        const val LAST_ITEM_NUMBER = 20
        const val LAST_ITEM_INDEX = LAST_ITEM_NUMBER - 1
        const val ACCESSIBILITY_PROMPT_TITLE = "Activate Accessibility Service"
        const val ACCESSIBILITY_PROMPT_DISMISS = "Cancel"
        const val ACCESSIBILITY_PROMPT_TIMEOUT_MS = 3_000L
        const val ACCESSIBILITY_PROMPT_POLL_MS = 100L

        val screens = listOf(
            ScreenContent(
                tab = "Home",
                visibleText = "Home Screen",
                contentDescriptions = listOf("red box", "blue box"),
            ),
            ScreenContent(
                tab = FAVORITES_TAB,
                visibleText = itemTitle(1),
            ),
            ScreenContent(
                tab = "Settings",
                visibleText = "Settings Screen",
                contentDescriptions = listOf("green box"),
            ),
            ScreenContent(
                tab = "Music",
                visibleText = "Music Screen",
            ),
        )

        fun itemTitle(number: Int): String = "$number. Item $number"

        fun itemDescription(number: Int): String = "Description for item $number..."
    }
}

private class GrantRecordAudioRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement {
        return object : Statement() {
            override fun evaluate() {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.uiAutomation.grantRuntimePermission(
                    instrumentation.targetContext.packageName,
                    Manifest.permission.RECORD_AUDIO,
                )
                base.evaluate()
            }
        }
    }
}
