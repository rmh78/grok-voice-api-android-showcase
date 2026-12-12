package com.example.voiceapitest

/**
 * Static content for the four demo screens inside the Studio stage.
 *
 * Kept free of Compose types so the copy, the showcase tile descriptions, and the
 * favorites item contract can be unit tested on the JVM.
 */
enum class ShowcaseAccent {
    Red,
    Blue,
    Green,
}

data class ShowcaseTileInfo(
    val label: String,
    val caption: String,
    val contentDescription: String,
    val accent: ShowcaseAccent,
)

data class ShowcaseFact(
    val label: String,
    val value: String,
)

data class MusicShowcaseInfo(
    val title: String,
    val artist: String,
    val album: String,
    val badge: String,
    val note: String,
)

object DemoShowcase {
    const val FAVORITES_COUNT = 20

    const val HOME_HEADING = "Home Screen"
    const val HOME_TAGLINE =
        "Ask Grok to analyze the screen and it describes both showcase tiles in one frame."

    const val FAVORITES_HEADING = "Favorites list"
    const val FAVORITES_TAGLINE =
        "Tap an item to expand it, or say \u201CGo to item 7\u201D to jump straight there."

    const val SETTINGS_HEADING = "Settings Screen"
    const val SETTINGS_TAGLINE =
        "Demo-only metadata. Nothing here changes the voice session or the protocol."

    const val MUSIC_HEADING = "Music Screen"
    const val MUSIC_TAGLINE =
        "Static showcase card. No audio playback is wired to this screen."

    const val HINT_LABEL = "Voice demo"
    const val HINT_TEXT =
        "Try: \u201CAnalyze the screen.\u201D Grok names the red and the blue tile."

    val homeTiles = listOf(
        ShowcaseTileInfo(
            label = "Red tile",
            caption = "Warm red",
            contentDescription = "red box",
            accent = ShowcaseAccent.Red,
        ),
        ShowcaseTileInfo(
            label = "Blue tile",
            caption = "Cool blue",
            contentDescription = "blue box",
            accent = ShowcaseAccent.Blue,
        ),
    )

    val settingsTile = ShowcaseTileInfo(
        label = "Green tile",
        caption = "Studio green",
        contentDescription = "green box",
        accent = ShowcaseAccent.Green,
    )

    val settingsFacts = listOf(
        ShowcaseFact(label = "Voice model", value = "grok-voice-3.0"),
        ShowcaseFact(label = "Voice", value = "liora"),
        ShowcaseFact(label = "Theme", value = "Dark Studio"),
        ShowcaseFact(label = "Layout", value = "Studio Split"),
    )

    val music = MusicShowcaseInfo(
        title = "Deep Focus",
        artist = "Grok Voice Showcase",
        album = "Dark Studio Sessions \u00B7 Demo",
        badge = "Preview",
        note = "Equalizer and timeline are static demo art.",
    )

    val musicEqualizer = listOf(
        0.32f, 0.46f, 0.68f, 0.86f, 0.58f, 0.74f,
        0.94f, 0.62f, 0.44f, 0.70f, 0.88f, 0.52f,
        0.36f, 0.58f, 0.80f, 0.66f, 0.42f, 0.30f,
    )

    fun favoritesItems(count: Int = FAVORITES_COUNT): List<Item> = List(count) { index ->
        val number = index + 1
        Item(
            number = number,
            name = "Item $number",
            description = "Description for item $number...",
        )
    }
}
