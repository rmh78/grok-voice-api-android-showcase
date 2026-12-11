package com.example.voiceapitest

import android.annotation.SuppressLint
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.voiceapitest.ui.theme.AppTheme
import kotlinx.coroutines.launch

data class MainScreenData(
    val audioLevel: Float,
    val buttonsEnabled: Boolean,
    val isConnected: Boolean,
    val isSpeakActive: Boolean,
    val status: String,
    val lastTool: String,
    val transcript: String,
    val userTranscript: String,
)

private data class StudioTab(
    val label: String,
    val screen: Screen,
    val dumpsUiTree: Boolean,
)

private val StudioTabs = listOf(
    StudioTab(label = "Home", screen = Screen.Home, dumpsUiTree = true),
    StudioTab(label = "Favorites", screen = Screen.Favorites, dumpsUiTree = false),
    StudioTab(label = "Settings", screen = Screen.Settings, dumpsUiTree = false),
    StudioTab(label = "Music", screen = Screen.Music, dumpsUiTree = false),
)

private val StudioCardShape = RoundedCornerShape(24.dp)
private val StudioMeterTrackWidth = 200.dp

@Composable
fun MainScreen(
    data: MainScreenData,
    navController: NavHostController,
    onConnectChange: (Boolean) -> Unit,
    onSpeakChange: (Boolean) -> Unit,
    onDumpClick: () -> Unit,
    onNavGraphReady: () -> Unit = {},
) {
    val container = LocalWindowInfo.current.containerSize
    val mode = with(LocalDensity.current) {
        studioSplitLayoutMode(
            width = container.width.toDp(),
            height = container.height.toDp(),
        )
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .studioSafePadding()
            .padding(12.dp),
    ) {
        StudioTopBar(isConnected = data.isConnected)
        Spacer(modifier = Modifier.height(12.dp))
        when (mode) {
            StudioSplitLayoutMode.Vertical -> VerticalStudioSplit(
                data = data,
                navController = navController,
                onConnectChange = onConnectChange,
                onSpeakChange = onSpeakChange,
                onDumpClick = onDumpClick,
                onNavGraphReady = onNavGraphReady,
            )
            StudioSplitLayoutMode.SideBySide -> SideBySideStudioSplit(
                data = data,
                navController = navController,
                onConnectChange = onConnectChange,
                onSpeakChange = onSpeakChange,
                onDumpClick = onDumpClick,
                onNavGraphReady = onNavGraphReady,
            )
        }
    }
}

@Composable
private fun Modifier.studioSafePadding(): Modifier {
    val insets = WindowInsets.safeDrawing
        .union(WindowInsets.displayCutout)
        .union(WindowInsets.systemBars)
    return windowInsetsPadding(insets)
}

@Composable
private fun ColumnScope.VerticalStudioSplit(
    data: MainScreenData,
    navController: NavHostController,
    onConnectChange: (Boolean) -> Unit,
    onSpeakChange: (Boolean) -> Unit,
    onDumpClick: () -> Unit,
    onNavGraphReady: () -> Unit,
) {
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.weight(0.55f).fillMaxWidth()) {
            StagePane(
                navController = navController,
                onDumpClick = onDumpClick,
                onNavGraphReady = onNavGraphReady,
            )
        }
        Box(modifier = Modifier.weight(0.45f).fillMaxWidth()) {
            VoiceInspectorPane(
                data = data,
                onConnectChange = onConnectChange,
                onSpeakChange = onSpeakChange,
            )
        }
    }
}

@Composable
private fun ColumnScope.SideBySideStudioSplit(
    data: MainScreenData,
    navController: NavHostController,
    onConnectChange: (Boolean) -> Unit,
    onSpeakChange: (Boolean) -> Unit,
    onDumpClick: () -> Unit,
    onNavGraphReady: () -> Unit,
) {
    Row(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.weight(0.58f).fillMaxHeight()) {
            StagePane(
                navController = navController,
                onDumpClick = onDumpClick,
                onNavGraphReady = onNavGraphReady,
            )
        }
        Box(modifier = Modifier.weight(0.42f).fillMaxHeight()) {
            VoiceInspectorPane(
                data = data,
                onConnectChange = onConnectChange,
                onSpeakChange = onSpeakChange,
            )
        }
    }
}

@Composable
private fun StagePane(
    navController: NavHostController,
    onDumpClick: () -> Unit,
    onNavGraphReady: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            shape = StudioCardShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            AppNavHost(
                navController = navController,
                modifier = Modifier
                    .semantics(mergeDescendants = false) { contentDescription = "nav_host" }
                    .fillMaxSize()
                    .padding(12.dp),
            )
        }
        onNavGraphReady()
        Spacer(modifier = Modifier.height(8.dp))
        StudioTabStrip(
            navController = navController,
            onDumpClick = onDumpClick,
        )
    }
}

@Composable
private fun StudioTopBar(isConnected: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "Grok Voice",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        ConnectionPill(isConnected = isConnected)
    }
}

@Composable
private fun ConnectionPill(isConnected: Boolean) {
    val accent = if (isConnected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = CircleShape,
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (isConnected) "Connected" else "Disconnected",
                style = MaterialTheme.typography.labelMedium,
                color = accent,
            )
        }
    }
}

@Composable
private fun StudioTabStrip(
    navController: NavHostController,
    onDumpClick: () -> Unit,
) {
    val destination = navController.currentBackStackEntryAsState().value?.destination
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StudioTabs.forEach { tab ->
                StudioTabChip(
                    tab = tab,
                    selected = destination.isStudioTab(tab.screen),
                    onClick = {
                        navController.navigate(tab.screen)
                        if (tab.dumpsUiTree) onDumpClick()
                    },
                )
            }
        }
    }
}

@Composable
private fun RowScope.StudioTabChip(
    tab: StudioTab,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val background = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.weight(1f),
        shape = CircleShape,
        color = background,
    ) {
        Text(
            text = tab.label,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            color = contentColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

private fun NavDestination?.isStudioTab(screen: Screen): Boolean {
    return this?.hasRoute(screen::class) == true
}

@Composable
private fun VoiceInspectorPane(
    data: MainScreenData,
    onConnectChange: (Boolean) -> Unit,
    onSpeakChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = StudioCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        VoiceInspector(
            data = data,
            onConnectChange = onConnectChange,
            onSpeakChange = onSpeakChange,
        )
    }
}

@Composable
private fun VoiceInspector(
    data: MainScreenData,
    onConnectChange: (Boolean) -> Unit,
    onSpeakChange: (Boolean) -> Unit,
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(data.userTranscript, data.transcript) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Connect")
            Switch(
                checked = data.isConnected,
                onCheckedChange = onConnectChange,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Speak",
                color = if (data.isConnected) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Switch(
                enabled = data.isConnected,
                checked = data.isSpeakActive,
                onCheckedChange = onSpeakChange,
            )
        }
        InspectorLine(label = "Status: ", value = data.status)
        AudioLevelMeter(level = data.audioLevel)
        InspectorLine(label = "Last tool: ", value = data.lastTool)
        Spacer(modifier = Modifier.height(8.dp))
        Text("You", fontWeight = FontWeight.SemiBold)
        Text(text = data.userTranscript)
        Spacer(modifier = Modifier.height(8.dp))
        Text("Grok", fontWeight = FontWeight.SemiBold)
        Text(text = data.transcript)
    }
}

@Composable
private fun InspectorLine(label: String, value: String) {
    Row {
        Text(text = label, fontWeight = FontWeight.SemiBold)
        Text(text = value)
    }
}

@Composable
private fun AudioLevelMeter(level: Float) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = "Audio Level: ", fontWeight = FontWeight.SemiBold)
        Box(
            modifier = Modifier
                .padding(vertical = 6.dp)
                .width(StudioMeterTrackWidth)
                .height(10.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(StudioMeterTrackWidth * level.coerceIn(0f, 1f))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
fun HomeScreen() {
    Column {
        Text("Home Screen", fontSize = 30.sp)
        Box(
            modifier = Modifier
                .size(100.dp)
                .background(Color.Red)
                .padding(10.dp)
                .semantics { contentDescription = "red box" },
        )
        Spacer(modifier = Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .size(200.dp)
                .background(Color.Blue)
                .padding(10.dp)
                .semantics { contentDescription = "blue box" },
        )
    }
}

@SuppressLint("ViewModelConstructorInComposable")
@Composable
fun FavoritesScreen() {
    val viewModel: ExpandableListViewModel =
        (LocalActivity.current as? ComponentActivity)?.let {
            viewModel(viewModelStoreOwner = it)
        } ?: viewModel()

    val expandedIndex by viewModel.expandedIndex.collectAsState()
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    val items = remember {
        List(20) { i ->
            Item(i + 1, "Item ${i + 1}", "Description for item ${i + 1}...")
        }
    }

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
        )
    }
}

@Composable
fun SettingsScreen() {
    Column {
        Text("Settings Screen", fontSize = 30.sp)
        Box(
            modifier = Modifier
                .size(150.dp)
                .background(Color.Green)
                .padding(10.dp)
                .semantics { contentDescription = "green box" },
        )
    }
}

@Composable
fun MusicScreen() {
    Text("Music Screen", fontSize = 30.sp)
}

@Preview
@Composable
private fun MainWithHomeScreenPreview(
    @PreviewParameter(SubScreenStateProvider::class) subScreen: Screen,
) {
    MainScreenPreview(subScreen)
}

class SubScreenStateProvider : PreviewParameterProvider<Screen> {
    override val values: Sequence<Screen> = sequenceOf(
        Screen.Home,
        Screen.Favorites,
        Screen.Settings,
        Screen.Music,
    )
}

@Composable
private fun MainScreenPreview(screen: Screen) {
    AppTheme {
        val navController: NavHostController = rememberNavController()
        MainScreen(
            data = MainScreenData(
                audioLevel = 0.5f,
                buttonsEnabled = true,
                isConnected = false,
                isSpeakActive = false,
                status = "Connected",
                lastTool = "navigate_to_screen",
                userTranscript = "Navigate to the home screen.",
                transcript = "Transcript will appear here. Lorem ipsum dolor sit amet, consectetur adipiscing elit. Sed do eiusmod tempor incididunt ut labore et dolore magna aliqua. Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris nisi ut aliquip ex ea commodo consequat. Duis aute irure dolor in reprehenderit in voluptate velit esse cillum dolore eu fugiat nulla pariatur. Excepteur sint occaecat cupidatat non proident, sunt in culpa qui officia deserunt mollit anim id est laborum. Last word.",
            ),
            navController = navController,
            onConnectChange = {},
            onSpeakChange = {},
            onDumpClick = {},
            onNavGraphReady = { navController.navigate(screen) },
        )
    }
}
