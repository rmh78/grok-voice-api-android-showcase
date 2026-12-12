package com.example.voiceapitest

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.voiceapitest.ui.theme.AppTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Guards the Dark Studio styling pass on the four demo screens: every contract that
 * Grok's voice navigation and screen analysis depend on must survive the restyle.
 */
class DemoShowcaseScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun homeScreenKeepsItsHeadingAndBothTiles() {
        setStageContent { HomeScreen() }

        composeRule.onNodeWithText("Home Screen").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("red box").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("blue box").assertIsDisplayed()
        assertTileInsideTheStage("red box")
        assertTileInsideTheStage("blue box")
    }

    @Test
    fun settingsScreenKeepsItsHeadingAndGreenTile() {
        setStageContent { SettingsScreen() }

        composeRule.onNodeWithText("Settings Screen").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("green box").assertIsDisplayed()
        assertTileInsideTheStage("green box")
    }

    @Test
    fun musicScreenKeepsItsHeading() {
        setStageContent { MusicScreen() }

        composeRule.onNodeWithText("Music Screen").assertIsDisplayed()
        composeRule.onNodeWithText(DemoShowcase.music.title).assertIsDisplayed()
    }

    @Test
    fun showcaseTileCaptionsClearTheInnerTrim() {
        setStageContent { HomeScreen() }

        DemoShowcase.homeTiles.forEach { tile ->
            assertCaptionClearsTheTrim(tile.contentDescription, tile.caption)
        }
    }

    @Test
    fun settingsTileCaptionClearsTheInnerTrim() {
        setStageContent { SettingsScreen() }

        assertCaptionClearsTheTrim(
            tile = DemoShowcase.settingsTile.contentDescription,
            caption = DemoShowcase.settingsTile.caption,
        )
    }

    @Test
    fun settingsMetadataStaysInsideTheStage() {
        setStageContent { SettingsScreen() }

        DemoShowcase.settingsFacts.forEach { fact ->
            composeRule.onNodeWithText(fact.label).assertIsDisplayed()
            composeRule.onNodeWithText(fact.value).assertIsDisplayed()
        }
        val stage = composeRule.onNodeWithContentDescription(STAGE_TAG)
            .getUnclippedBoundsInRoot()
        val lastRow = composeRule.onNodeWithText(DemoShowcase.settingsFacts.last().value)
            .getUnclippedBoundsInRoot()

        assertTrue(
            "the last metadata row ends below the stage",
            lastRow.bottom <= stage.bottom,
        )
        assertTrue(
            "the last metadata row is flush with the stage edge",
            stage.bottom - lastRow.bottom >= MIN_BOTTOM_CLEARANCE,
        )
    }

    @Test
    fun favoritesScreenScrollsAndExpandsASingleItem() {
        setStageContent { FavoritesScreen() }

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
        composeRule.onNodeWithText(itemTitle(LAST_ITEM_NUMBER)).performClick()
        composeRule.onNodeWithText(itemDescription(LAST_ITEM_NUMBER)).assertIsDisplayed()
    }

    @Test
    fun homeTilesStayReachableInANarrowSplitPane() {
        setStageContent(width = NARROW_PANE_WIDTH, height = NARROW_PANE_HEIGHT) { HomeScreen() }

        composeRule.onNodeWithContentDescription("red box").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("blue box").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun settingsTileStaysReachableInANarrowSplitPane() {
        setStageContent(width = NARROW_PANE_WIDTH, height = NARROW_PANE_HEIGHT) { SettingsScreen() }

        composeRule.onNodeWithContentDescription("green box").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun musicShowcaseStaysReachableInANarrowSplitPane() {
        setStageContent(width = NARROW_PANE_WIDTH, height = NARROW_PANE_HEIGHT) { MusicScreen() }

        composeRule.onNodeWithText(DemoShowcase.music.title).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun favoritesListStaysScrollableInANarrowSplitPane() {
        setStageContent(width = NARROW_PANE_WIDTH, height = NARROW_PANE_HEIGHT) { FavoritesScreen() }

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(LAST_ITEM_INDEX)
        composeRule.onNodeWithText(itemTitle(LAST_ITEM_NUMBER)).assertIsDisplayed()
    }

    private fun assertTileInsideTheStage(description: String) {
        val stage = composeRule.onNodeWithContentDescription(STAGE_TAG)
            .getUnclippedBoundsInRoot()
        val tile = composeRule.onNodeWithContentDescription(description)
            .getUnclippedBoundsInRoot()

        assertTrue("$description starts above the stage", tile.top >= stage.top)
        assertTrue("$description ends below the stage", tile.bottom <= stage.bottom)
        assertTrue("$description starts left of the stage", tile.left >= stage.left)
        assertTrue("$description ends right of the stage", tile.right <= stage.right)
    }

    /**
     * The tile draws its inner decorative trim at a fixed inset, so the caption has to
     * keep clear of it instead of sitting on the line.
     */
    private fun assertCaptionClearsTheTrim(tile: String, caption: String) {
        val tileBounds = composeRule.onNodeWithContentDescription(tile)
            .getUnclippedBoundsInRoot()
        val captionBounds = composeRule.onNodeWithText(caption).getUnclippedBoundsInRoot()

        val bottomGap = tileBounds.bottom - captionBounds.bottom
        val leftGap = captionBounds.left - tileBounds.left

        assertTrue("$caption sits $bottomGap dp above the tile edge", bottomGap >= MIN_TRIM_CLEARANCE)
        assertTrue("$caption sits $leftGap dp inside the tile edge", leftGap >= MIN_TRIM_CLEARANCE)
    }

    private fun setStageContent(
        width: Dp? = null,
        height: Dp? = null,
        content: @Composable () -> Unit,
    ) {
        composeRule.setContent {
            AppTheme {
                val paneModifier = if (width != null && height != null) {
                    Modifier.size(width, height)
                } else {
                    Modifier
                }
                Box(
                    modifier = paneModifier
                        .clipToBounds()
                        .semantics { contentDescription = STAGE_TAG },
                ) {
                    content()
                }
            }
        }
    }

    private fun assertTextAbsent(text: String) {
        composeRule.onAllNodesWithText(text).assertCountEquals(0)
    }

    private fun itemTitle(number: Int): String = "$number. Item $number"

    private fun itemDescription(number: Int): String = "Description for item $number..."

    private companion object {
        const val STAGE_TAG = "stage"
        const val LAST_ITEM_NUMBER = 20
        const val LAST_ITEM_INDEX = LAST_ITEM_NUMBER - 1
        val NARROW_PANE_WIDTH = 320.dp
        val NARROW_PANE_HEIGHT = 380.dp
        val MIN_TRIM_CLEARANCE = 12.dp
        val MIN_BOTTOM_CLEARANCE = 8.dp
    }
}
