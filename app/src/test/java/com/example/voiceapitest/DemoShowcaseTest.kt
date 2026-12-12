package com.example.voiceapitest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoShowcaseTest {

    @Test
    fun favoritesItemsKeepTheVoiceNavigationContract() {
        val items = DemoShowcase.favoritesItems()

        assertEquals(20, items.size)
        items.forEachIndexed { index, item ->
            val number = index + 1
            assertEquals(number, item.number)
            assertEquals("Item $number", item.name)
            assertEquals("Description for item $number...", item.description)
        }
        assertEquals(20, items.last().number)
        assertEquals("Description for item 20...", items.last().description)
    }

    @Test
    fun favoritesItemsCanBeBuiltWithAnotherCount() {
        val items = DemoShowcase.favoritesItems(count = 3)

        assertEquals(listOf(1, 2, 3), items.map { it.number })
        assertEquals("Description for item 3...", items[2].description)
    }

    @Test
    fun homeTilesKeepTheScreenAnalysisDescriptions() {
        val descriptions = DemoShowcase.homeTiles.map { it.contentDescription }

        assertEquals(listOf("red box", "blue box"), descriptions)
        assertEquals(
            listOf(ShowcaseAccent.Red, ShowcaseAccent.Blue),
            DemoShowcase.homeTiles.map { it.accent },
        )
        DemoShowcase.homeTiles.forEach { tile ->
            assertTrue(tile.label.isNotBlank())
            assertTrue(tile.caption.isNotBlank())
        }
    }

    @Test
    fun settingsTileKeepsTheGreenScreenAnalysisDescription() {
        assertEquals("green box", DemoShowcase.settingsTile.contentDescription)
        assertEquals(ShowcaseAccent.Green, DemoShowcase.settingsTile.accent)
    }

    @Test
    fun headingsStayVisibleInTheStage() {
        assertEquals("Home Screen", DemoShowcase.HOME_HEADING)
        assertEquals("Settings Screen", DemoShowcase.SETTINGS_HEADING)
        assertEquals("Music Screen", DemoShowcase.MUSIC_HEADING)
    }

    @Test
    fun screenCopyStaysShortEnoughForTheNarrowStage() {
        val copy = listOf(
            DemoShowcase.HOME_TAGLINE,
            DemoShowcase.FAVORITES_TAGLINE,
            DemoShowcase.SETTINGS_TAGLINE,
            DemoShowcase.MUSIC_TAGLINE,
            DemoShowcase.HINT_TEXT,
            DemoShowcase.music.note,
        )

        copy.forEach { text ->
            assertTrue("copy is blank", text.isNotBlank())
            assertTrue("copy too long for the stage: $text", text.length <= 120)
        }
    }

    @Test
    fun settingsFactsAreDemoOnlyMetadata() {
        val labels = DemoShowcase.settingsFacts.map { it.label }

        assertEquals(4, labels.size)
        assertEquals(labels.size, labels.distinct().size)
        DemoShowcase.settingsFacts.forEach { fact ->
            assertTrue(fact.label.isNotBlank())
            assertTrue(fact.value.isNotBlank())
        }
    }

    @Test
    fun musicShowcaseIsStaticDemoArt() {
        val music = DemoShowcase.music

        assertTrue(music.title.isNotBlank())
        assertTrue(music.artist.isNotBlank())
        assertNotEquals(music.title, music.artist)
        assertEquals(DemoShowcase.musicEqualizer.size, 18)
        assertTrue(DemoShowcase.musicEqualizer.all { it > 0f && it <= 1f })
    }
}
