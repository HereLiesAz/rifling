package com.azzahid.jezail.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.core.data.models.FlameGraphBounds
import com.azzahid.jezail.core.data.models.FlameNode
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType

/**
 * A drawn flame graph: one bar per frame, its width the share of its parent's weight, children stacked below in rows,
 * heaviest first. [FlameGraphBounds.prune] bounds the tree first (depth, children per row, a minimum share), so this
 * never lays out more than a fixed number of bars; the rest are folded into one grey "…" bar of their summed width.
 * Bars shade by depth only (this app draws one hue), not by name, so there is nothing to key a colour legend to.
 *
 * Weights are the imported profile's own units (samples, not time or call counts); the width is a share, not a duration.
 */
@Composable
fun FlameGraphView(
    root: FlameNode,
    modifier: Modifier = Modifier,
    maxDepth: Int = 5,
    maxChildren: Int = 8,
    minPercent: Double = 1.0,
) {
    val bounded = remember(root, maxDepth, maxChildren, minPercent) { FlameGraphBounds.prune(root, maxDepth, maxChildren, minPercent) }
    Column(modifier.fillMaxWidth()) {
        FlameGraphRow(bounded, depth = 0, maxDepth = maxDepth)
    }
}

@Composable
private fun FlameGraphRow(node: FlameNode, depth: Int, maxDepth: Int) {
    val remainder = node.label == FlameGraphBounds.REMAINDER_LABEL
    Row(
        Modifier.fillMaxWidth().height(26.dp)
            .background(shade(depth, maxDepth, remainder))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (remainder) "${node.label} (${node.totalWeight})" else node.label,
            style = RiflingType.Caption,
            color = if (remainder) RiflingPalette.OnSurfaceVariant else RiflingPalette.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (node.children.isNotEmpty()) {
        Row(Modifier.fillMaxWidth()) {
            node.children.forEach { child ->
                Column(Modifier.weight(child.totalWeight.coerceAtLeast(1).toFloat())) {
                    FlameGraphRow(child, depth + 1, maxDepth)
                }
            }
        }
    }
}

/** Darker at the root, lighter with depth, so nested frames read as a single family of shades, not distinct colours. */
private fun shade(depth: Int, maxDepth: Int, remainder: Boolean): Color {
    if (remainder) return RiflingPalette.ContainerLow
    val t = (depth.toFloat() / maxDepth.coerceAtLeast(1)).coerceIn(0f, 1f)
    return lerp(RiflingPalette.ContainerLowest, RiflingPalette.ContainerHighest, t)
}
