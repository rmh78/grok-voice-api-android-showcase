package com.example.voiceapitest

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.voiceapitest.ui.theme.AppTheme

data class MainScreenData(
    val audioLevel: Float,
    val buttonsEnabled: Boolean,
    val isConnected: Boolean,
    val isSpeakActive: Boolean,
    val status: String,
    val lastTool: String,
    val transcript: String,
    val userTranscript: String,
    val micHealth: MicHealthState = MicHealthState.Idle,
    val halfDuplex: Boolean = false,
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
private val TranscriptCardShape = RoundedCornerShape(16.dp)

@Composable
fun MainScreen(
    data: MainScreenData,
    navController: NavHostController,
    onConnectChange: (Boolean) -> Unit,
    onSpeakChange: (Boolean) -> Unit,
    onDumpClick: () -> Unit,
    onNavGraphReady: () -> Unit = {},
    onHalfDuplexChange: (Boolean) -> Unit = {},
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
        StudioTopBar()
        Spacer(modifier = Modifier.height(12.dp))
        when (mode) {
            StudioSplitLayoutMode.Vertical -> VerticalStudioSplit(
                data = data,
                navController = navController,
                onConnectChange = onConnectChange,
                onSpeakChange = onSpeakChange,
                onDumpClick = onDumpClick,
                onNavGraphReady = onNavGraphReady,
                onHalfDuplexChange = onHalfDuplexChange,
            )
            StudioSplitLayoutMode.SideBySide -> SideBySideStudioSplit(
                data = data,
                navController = navController,
                onConnectChange = onConnectChange,
                onSpeakChange = onSpeakChange,
                onDumpClick = onDumpClick,
                onNavGraphReady = onNavGraphReady,
                onHalfDuplexChange = onHalfDuplexChange,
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
    onHalfDuplexChange: (Boolean) -> Unit,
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
                onHalfDuplexChange = onHalfDuplexChange,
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
    onHalfDuplexChange: (Boolean) -> Unit,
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
                onHalfDuplexChange = onHalfDuplexChange,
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
private fun StudioTopBar() {
    Text(
        text = "Grok Voice",
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun StudioStatusPill(label: String, accent: Color) {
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
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                maxLines = 1,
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
    onHalfDuplexChange: (Boolean) -> Unit,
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
            onHalfDuplexChange = onHalfDuplexChange,
        )
    }
}

@Composable
private fun VoiceInspector(
    data: MainScreenData,
    onConnectChange: (Boolean) -> Unit,
    onSpeakChange: (Boolean) -> Unit,
    onHalfDuplexChange: (Boolean) -> Unit,
) {
    val live = inspectorLiveState(
        isConnected = data.isConnected,
        isSpeakActive = data.isSpeakActive,
    )
    val statusLine = inspectorStatusLine(data.status)
    val scrollState = rememberScrollState()
    LaunchedEffect(data.userTranscript, data.transcript) {
        if (data.userTranscript.isBlank() && data.transcript.isBlank()) return@LaunchedEffect
        snapshotFlow { scrollState.maxValue }.collect { max ->
            scrollState.scrollTo(max)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        InspectorHeader(live = live, micHealth = data.micHealth)
        MicHealthHint(state = data.micHealth)
        InspectorControls(
            data = data,
            onConnectChange = onConnectChange,
            onSpeakChange = onSpeakChange,
        )
        DuplexModeToggle(
            halfDuplex = data.halfDuplex,
            onChange = onHalfDuplexChange,
        )
        SegmentedAudioMeter(level = data.audioLevel, live = live)
        inspectorStatusDisplay(live, statusLine)?.let { display ->
            InspectorStatusRow(display = display)
        }
        LastToolLine(lastTool = data.lastTool)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TranscriptCard(
                role = "You",
                text = data.userTranscript,
                hint = transcriptHint(TranscriptRole.You, live),
                container = MaterialTheme.colorScheme.secondaryContainer,
                labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            TranscriptCard(
                role = "Grok",
                text = data.transcript,
                hint = transcriptHint(TranscriptRole.Grok, live),
                container = MaterialTheme.colorScheme.primaryContainer,
                labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun InspectorHeader(live: InspectorLiveState, micHealth: MicHealthState) {
    val accent = when (live) {
        InspectorLiveState.Listening -> MaterialTheme.colorScheme.primary
        InspectorLiveState.Muted -> MaterialTheme.colorScheme.tertiary
        InspectorLiveState.Disconnected -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Voice Inspector",
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        MicStatusChip(state = micHealth)
        StudioStatusPill(label = live.label, accent = accent)
    }
}

@Composable
private fun MicStatusChip(state: MicHealthState) {
    val scheme = MaterialTheme.colorScheme
    val accent = when (state) {
        MicHealthState.Active -> scheme.primary
        MicHealthState.Muted -> scheme.onSurfaceVariant
        MicHealthState.Silent -> scheme.tertiary
        MicHealthState.Silenced -> scheme.secondary
        MicHealthState.Suspended -> scheme.secondary
        MicHealthState.Paused -> scheme.secondary
        MicHealthState.FocusLost -> scheme.error
        MicHealthState.Error -> scheme.error
        MicHealthState.Idle -> scheme.onSurfaceVariant
    }
    val labelColor = if (state == MicHealthState.Idle) {
        accent.copy(alpha = 0.7f)
    } else {
        accent
    }
    Surface(
        shape = CircleShape,
        color = accent.copy(alpha = if (state == MicHealthState.Idle) 0.08f else 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = if (state == MicHealthState.Idle) 0.28f else 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(labelColor),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = micStatusLabel(state),
                style = MaterialTheme.typography.labelSmall,
                color = labelColor,
                maxLines = 1,
            )
        }
    }
}

/**
 * The one line that turns a confusing chip into something actionable: digital zeros name the
 * host/emulator mic, a suspension says it resumes by itself, and a dead capture says how to retry.
 */
@Composable
private fun MicHealthHint(state: MicHealthState) {
    val hint = micStatusHint(state) ?: return
    val accent = when (state) {
        MicHealthState.FocusLost, MicHealthState.Error -> MaterialTheme.colorScheme.error
        MicHealthState.Silent -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = hint,
        modifier = Modifier.fillMaxWidth(),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelSmall,
        color = accent,
    )
}

@Composable
private fun InspectorControls(
    data: MainScreenData,
    onConnectChange: (Boolean) -> Unit,
    onSpeakChange: (Boolean) -> Unit,
) {
    val session = inspectorSessionPill(data.isConnected)
    val mic = inspectorMicPill(data.isConnected, data.isSpeakActive)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InspectorPillButton(
            pill = session,
            modifier = Modifier.weight(1f),
            onClick = { onConnectChange(!data.isConnected) },
        )
        InspectorPillButton(
            pill = mic,
            modifier = Modifier.weight(1f),
            onClick = { onSpeakChange(!data.isSpeakActive) },
        )
    }
}

@Composable
private fun DuplexModeToggle(halfDuplex: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Duplex",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Surface(
            modifier = Modifier.weight(1f),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                DuplexModeOption(
                    label = "Half",
                    selected = halfDuplex,
                    modifier = Modifier.weight(1f),
                    onClick = { if (!halfDuplex) onChange(true) },
                )
                DuplexModeOption(
                    label = "Full",
                    selected = !halfDuplex,
                    modifier = Modifier.weight(1f),
                    onClick = { if (halfDuplex) onChange(false) },
                )
            }
        }
    }
}

@Composable
private fun DuplexModeOption(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val background = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        Color.Transparent
    }
    val content = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        color = background,
        contentColor = content,
    ) {
        Text(
            text = label,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall,
            color = content,
        )
    }
}

@Composable
private fun InspectorPillButton(
    pill: InspectorPill,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val container: Color
    val content: Color
    val border: BorderStroke?
    when (pill.emphasis) {
        InspectorPillEmphasis.Primary -> {
            container = scheme.primary
            content = scheme.onPrimary
            border = null
        }
        InspectorPillEmphasis.Accent -> {
            container = scheme.primaryContainer
            content = scheme.onPrimaryContainer
            border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.45f))
        }
        InspectorPillEmphasis.Tonal -> {
            container = scheme.surfaceContainerLowest
            content = scheme.onSurface
            border = BorderStroke(1.dp, scheme.outlineVariant)
        }
    }
    val shownContainer = if (pill.enabled) {
        container
    } else {
        scheme.surfaceContainerLowest.copy(alpha = 0.5f)
    }
    val shownContent = if (pill.enabled) {
        content
    } else {
        scheme.onSurfaceVariant.copy(alpha = 0.45f)
    }
    val shownBorder = if (pill.enabled) {
        border
    } else {
        BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f))
    }
    Surface(
        onClick = onClick,
        enabled = pill.enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = CircleShape,
        color = shownContainer,
        contentColor = shownContent,
        border = shownBorder,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = pill.label,
                modifier = Modifier.fillMaxWidth(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun InspectorStatusRow(display: InspectorStatusDisplay) {
    val badgeOnly = display.message == null
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (badgeOnly) Arrangement.End else Arrangement.spacedBy(8.dp),
    ) {
        if (display.message != null) {
            Text(
                text = display.message,
                modifier = Modifier.weight(1f),
                minLines = 1,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (display.sessionBadge != null) {
            SessionBadge(badge = display.sessionBadge)
        }
    }
}

@Composable
private fun SessionBadge(badge: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = badge,
            modifier = Modifier
                .widthIn(max = 160.dp)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SegmentedAudioMeter(level: Float, live: InspectorLiveState) {
    val listening = live == InspectorLiveState.Listening
    val meterLevel = if (listening) clampedMeterLevel(level) else 0f
    val animated by animateFloatAsState(
        targetValue = meterLevel,
        animationSpec = tween(durationMillis = 80),
        label = "inspectorMeter",
    )
    val litBars = activeMeterBars(animated, InspectorMeterBarCount)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = "Audio level, $litBars of $InspectorMeterBarCount bars"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Level",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .height(22.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            repeat(InspectorMeterBarCount) { index ->
                MeterBar(
                    fill = meterBarFill(animated, index, InspectorMeterBarCount),
                    lit = listening,
                )
            }
        }
    }
}

@Composable
private fun RowScope.MeterBar(fill: Float, lit: Boolean) {
    val track = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (lit) 0.2f else 0.12f)
    val ink = if (lit) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    }
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(RoundedCornerShape(2.dp))
            .background(track),
        contentAlignment = Alignment.BottomCenter,
    ) {
        if (fill > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(fill)
                    .background(ink),
            )
        }
    }
}

@Composable
private fun LastToolLine(lastTool: String) {
    val pill = lastToolPill(lastTool)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Last tool",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = pill.text,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = if (pill.present) FontFamily.Monospace else FontFamily.Default,
                color = if (pill.present) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@Composable
private fun TranscriptCard(
    role: String,
    text: String,
    hint: String,
    container: Color,
    labelColor: Color,
) {
    val showingHint = text.isBlank()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = TranscriptCardShape,
        color = container,
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = role,
                style = MaterialTheme.typography.labelMedium,
                color = labelColor,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (showingHint) hint else text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (showingHint) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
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
                audioLevel = 0.62f,
                buttonsEnabled = true,
                isConnected = true,
                isSpeakActive = true,
                status = "Ready to speak \u00B7 session a3f9c2d1",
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
