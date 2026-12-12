package com.example.voiceapitest

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.voiceapitest.ui.theme.StudioBlue
import com.example.voiceapitest.ui.theme.StudioBlueEdge
import com.example.voiceapitest.ui.theme.StudioBlueInk
import com.example.voiceapitest.ui.theme.StudioGreen
import com.example.voiceapitest.ui.theme.StudioGreenEdge
import com.example.voiceapitest.ui.theme.StudioGreenInk
import com.example.voiceapitest.ui.theme.StudioRed
import com.example.voiceapitest.ui.theme.StudioRedEdge
import com.example.voiceapitest.ui.theme.StudioRedInk

val ShowcaseCardShape = RoundedCornerShape(20.dp)
val ShowcasePanelShape = RoundedCornerShape(16.dp)

private val ShowcaseTileShape = RoundedCornerShape(18.dp)
private val ShowcaseTileCorner = 18.dp
private val ShowcaseTileOuterTrimInset = 6.dp
private val ShowcaseTileInnerInset = 10.dp
private val ShowcaseTileTextHorizontalInset = 18.dp
private val ShowcaseTileTextVerticalInset = 20.dp

/**
 * Shared scaffolding for the four demo screens inside the Studio stage.
 *
 * Each screen scrolls instead of clipping so the content stays legible in both the
 * portrait stage and the narrower wide-split stage.
 */
@Composable
fun ShowcaseScreenColumn(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
fun ShowcaseHeader(title: String, tagline: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = tagline,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun ShowcaseHint(label: String, text: String) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.30f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label.uppercase(),
                maxLines = 1,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
            )
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
fun ShowcasePanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = ShowcasePanelShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

@Composable
fun ShowcaseSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        maxLines = 1,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun ShowcaseHairline(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    )
}

/**
 * A saturated showcase tile. Grok's screen analysis relies on the colour being
 * unmistakable, so the fill stays fully saturated and only the trim is studio-toned.
 *
 * The inner trim is drawn at [ShowcaseTileInnerInset]; the text is padded past it so
 * the title and caption never touch the decorative line at any tile height.
 */
@Composable
fun ShowcaseTile(
    tile: ShowcaseTileInfo,
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val fill = accentFill(tile.accent)
    val ink = accentInk(tile.accent)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(ShowcaseTileShape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        lerp(fill, Color.White, 0.12f),
                        fill,
                        lerp(fill, Color.Black, 0.20f),
                    ),
                ),
            )
            .border(1.dp, accentEdge(tile.accent).copy(alpha = 0.5f), ShowcaseTileShape)
            .semantics { contentDescription = tile.contentDescription },
    ) {
        ShowcaseTileGrain(edge = accentEdge(tile.accent), ink = ink)
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(ShowcaseTileTextHorizontalInset)
                .size(8.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(ink.copy(alpha = 0.5f)),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(
                    horizontal = ShowcaseTileTextHorizontalInset,
                    vertical = ShowcaseTileTextVerticalInset,
                ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = tile.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
                color = ink,
            )
            Text(
                text = tile.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = ink.copy(alpha = 0.82f),
            )
        }
    }
}

@Composable
private fun ShowcaseTileGrain(edge: Color, ink: Color) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 1.dp.toPx()
        val outerInset = ShowcaseTileOuterTrimInset.toPx()
        val innerInset = ShowcaseTileInnerInset.toPx()
        drawRoundRect(
            color = ink.copy(alpha = 0.20f),
            topLeft = Offset(outerInset, outerInset),
            size = Size(size.width - outerInset * 2f, size.height - outerInset * 2f),
            cornerRadius = CornerRadius(
                (ShowcaseTileCorner - ShowcaseTileOuterTrimInset).toPx(),
                (ShowcaseTileCorner - ShowcaseTileOuterTrimInset).toPx(),
            ),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
        )
        drawRoundRect(
            color = edge.copy(alpha = 0.35f),
            topLeft = Offset(innerInset, innerInset),
            size = Size(size.width - innerInset * 2f, size.height - innerInset * 2f),
            cornerRadius = CornerRadius(
                (ShowcaseTileCorner - ShowcaseTileInnerInset).toPx(),
                (ShowcaseTileCorner - ShowcaseTileInnerInset).toPx(),
            ),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
        )
    }
}

@Composable
fun ShowcaseFactRow(fact: ShowcaseFact) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = fact.label,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.size(8.dp))
        Text(
            text = fact.value,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
fun ShowcaseBadge(label: String) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
        )
    }
}

@Composable
fun ShowcaseAlbumArt(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.linearGradient(
                    listOf(scheme.primaryContainer, scheme.surfaceContainerHighest),
                ),
            ),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
        ) {
            val slot = size.width / (ALBUM_ART_BARS.size * 2 - 1).toFloat()
            ALBUM_ART_BARS.forEachIndexed { index, fraction ->
                val barHeight = size.height * fraction
                drawRoundRect(
                    color = scheme.primary.copy(alpha = 0.45f + fraction * 0.45f),
                    topLeft = Offset(x = slot * (index * 2), y = (size.height - barHeight) / 2f),
                    size = Size(slot, barHeight),
                    cornerRadius = CornerRadius(slot / 2f, slot / 2f),
                )
            }
        }
    }
}

private val ALBUM_ART_BARS = listOf(0.45f, 0.85f, 0.62f, 0.95f, 0.52f)

@Composable
fun ShowcaseEqualizer(
    levels: List<Float>,
    modifier: Modifier = Modifier,
    height: Dp = 32.dp,
) {
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        levels.forEach { level ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(track),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(level.coerceIn(0.12f, 1f))
                        .background(accent.copy(alpha = 0.85f)),
                )
            }
        }
    }
}

@Composable
fun ShowcaseProgressStrip(progress: Float, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.20f)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "0:00",
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(track),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent),
            )
        }
        Text(
            text = "3:42",
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun accentFill(accent: ShowcaseAccent): Color = when (accent) {
    ShowcaseAccent.Red -> StudioRed
    ShowcaseAccent.Blue -> StudioBlue
    ShowcaseAccent.Green -> StudioGreen
}

private fun accentEdge(accent: ShowcaseAccent): Color = when (accent) {
    ShowcaseAccent.Red -> StudioRedEdge
    ShowcaseAccent.Blue -> StudioBlueEdge
    ShowcaseAccent.Green -> StudioGreenEdge
}

private fun accentInk(accent: ShowcaseAccent): Color = when (accent) {
    ShowcaseAccent.Red -> StudioRedInk
    ShowcaseAccent.Blue -> StudioBlueInk
    ShowcaseAccent.Green -> StudioGreenInk
}
