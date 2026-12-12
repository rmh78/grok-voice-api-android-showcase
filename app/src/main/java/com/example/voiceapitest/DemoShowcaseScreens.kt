package com.example.voiceapitest

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

@Composable
fun HomeScreen() {
    ShowcaseScreenColumn {
        ShowcaseHeader(
            title = DemoShowcase.HOME_HEADING,
            tagline = DemoShowcase.HOME_TAGLINE,
        )
        ShowcaseHint(label = DemoShowcase.HINT_LABEL, text = DemoShowcase.HINT_TEXT)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val red = DemoShowcase.homeTiles[0]
            val blue = DemoShowcase.homeTiles[1]
            ShowcaseTile(
                tile = red,
                height = 116.dp,
                modifier = Modifier.weight(0.85f),
            )
            ShowcaseTile(
                tile = blue,
                height = 148.dp,
                modifier = Modifier.weight(1.15f),
            )
        }
        ShowcasePanel {
            ShowcaseFactRow(
                ShowcaseFact(
                    label = "Showcase",
                    value = "Red + Blue",
                ),
            )
        }
    }
}

@Composable
fun FavoritesScreen() {
    val viewModel: ExpandableListViewModel =
        (LocalActivity.current as? ComponentActivity)?.let {
            viewModel(viewModelStoreOwner = it)
        } ?: viewModel()

    val expandedIndex by viewModel.expandedIndex.collectAsState()
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    val items = remember { DemoShowcase.favoritesItems() }

    LaunchedEffect(Unit) {
        viewModel.scrollCommands.collect { targetIndex ->
            coroutineScope.launch {
                listState.animateScrollToItem(
                    index = targetIndex,
                    scrollOffset = -150,
                )
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ShowcaseHeader(
            title = DemoShowcase.FAVORITES_HEADING,
            tagline = DemoShowcase.FAVORITES_TAGLINE,
        )
        Spacer(modifier = Modifier.height(8.dp))
        ExpandableItemList(
            items = items,
            expandedIndex = expandedIndex,
            onExpandedChange = { newIndex ->
                if (newIndex != null) {
                    viewModel.scrollToAndExpand(newIndex)
                } else {
                    viewModel.setExpandedIndex(null)
                }
            },
            listState = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
    }
}

@Composable
fun SettingsScreen() {
    ShowcaseScreenColumn {
        ShowcaseHeader(
            title = DemoShowcase.SETTINGS_HEADING,
            tagline = DemoShowcase.SETTINGS_TAGLINE,
        )
        ShowcaseTile(
            tile = DemoShowcase.settingsTile,
            height = 116.dp,
        )
        ShowcasePanel {
            ShowcaseSectionLabel(text = "Session demo metadata")
            Spacer(modifier = Modifier.height(2.dp))
            DemoShowcase.settingsFacts.forEachIndexed { index, fact ->
                if (index > 0) {
                    ShowcaseHairline()
                }
                ShowcaseFactRow(fact)
            }
        }
    }
}

@Composable
fun MusicScreen() {
    val music = DemoShowcase.music
    ShowcaseScreenColumn {
        ShowcaseHeader(
            title = DemoShowcase.MUSIC_HEADING,
            tagline = DemoShowcase.MUSIC_TAGLINE,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = ShowcaseCardShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ShowcaseAlbumArt(modifier = Modifier.size(58.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = music.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = music.artist,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = music.album,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ShowcaseBadge(label = music.badge)
                }
                ShowcaseEqualizer(levels = DemoShowcase.musicEqualizer)
                ShowcaseProgressStrip(progress = 0.34f)
                ShowcaseHairline()
                Text(
                    text = music.note,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
