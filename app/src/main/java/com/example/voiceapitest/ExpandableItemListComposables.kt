package com.example.voiceapitest

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

data class Item(
    val number: Int,
    val name: String,
    val description: String
)

private val ItemCardShape = RoundedCornerShape(16.dp)
private val ItemDescriptionShape = RoundedCornerShape(12.dp)

@Composable
fun ExpandableItemList(
    items: List<Item>,
    expandedIndex: Int?,
    onExpandedChange: (Int?) -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(items, key = { it.number }) { item ->
            val itemIndex = items.indexOf(item)
            val isExpanded = expandedIndex == itemIndex

            ExpandableItemCard(
                item = item,
                expanded = isExpanded,
                onClick = {
                    onExpandedChange(if (isExpanded) null else itemIndex)
                },
            )
        }
    }
}

@Composable
private fun ExpandableItemCard(
    item: Item,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val border = if (expanded) {
        BorderStroke(1.dp, scheme.primary.copy(alpha = 0.55f))
    } else {
        BorderStroke(1.dp, scheme.outlineVariant)
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = ItemCardShape,
        color = if (expanded) scheme.surfaceContainerHigh else scheme.surfaceContainer,
        border = border,
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ItemIndexChip(number = item.number, highlight = expanded)
                Spacer(modifier = Modifier.size(10.dp))
                Text(
                    text = "${item.number}. ${item.name}",
                    style = MaterialTheme.typography.titleSmall,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.size(8.dp))
                ExpandChevron(expanded = expanded)
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ItemDescriptionShape)
                        .background(scheme.surfaceContainerLowest)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = item.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ItemIndexChip(number: Int, highlight: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val accent = scheme.primary
    Box(
        modifier = Modifier
            .size(width = 30.dp, height = 22.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(
                if (highlight) accent.copy(alpha = 0.16f) else scheme.surfaceContainerLowest,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = number.toString().padStart(2, '0'),
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlight) accent else scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ExpandChevron(expanded: Boolean) {
    val accent = MaterialTheme.colorScheme.primary
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "expandChevron",
    )
    val ink = if (expanded) accent else idle
    Box(
        modifier = Modifier
            .size(20.dp)
            .rotate(rotation),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(12.dp)) {
            val stroke = 1.8.dp.toPx()
            val half = size.width / 2f
            drawLine(
                color = ink,
                start = Offset(0f, half * 0.55f),
                end = Offset(half, half * 1.45f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = ink,
                start = Offset(half, half * 1.45f),
                end = Offset(size.width, half * 0.55f),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}
