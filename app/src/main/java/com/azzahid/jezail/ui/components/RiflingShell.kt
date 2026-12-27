package com.azzahid.jezail.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.FiberManualRecord
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.Destination
import com.azzahid.jezail.ui.model.StatusChip
import com.azzahid.jezail.ui.model.UiMessage
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyChip
import compose.conveyance.foundation.ConveyNavigationBar
import compose.conveyance.foundation.ConveyTopBar

private fun Destination.icon(): ImageVector = when (this) {
    Destination.Bridge -> Icons.Outlined.Router
    Destination.Record -> Icons.Outlined.FiberManualRecord
    Destination.Patch -> Icons.Outlined.Build
    Destination.Device -> Icons.Outlined.PhoneAndroid
    Destination.Assistant -> Icons.Outlined.AutoAwesome
    Destination.Settings -> Icons.Outlined.Settings
}

/**
 * The frame every screen lives in: a top bar with the destination's title and two status chips, the notice slot for that screen's
 * messages, the screen, and the navigation bar. Insets are handled here once: the status bar above, the navigation bar below, and the
 * keyboard (the content shrinks above it so a focused field stays visible).
 *
 * Only the selected destination's content is composed, which also keeps Convey's one-hero-per-surface rule honest.
 */
@Composable
fun RiflingShell(
    destination: Destination,
    onDestination: (Destination) -> Unit,
    chips: List<StatusChip>,
    message: UiMessage?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxSize().background(RiflingPalette.Surface)) {
        Box(Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
            ConveyTopBar(
                title = { Text(destination.label, style = RiflingType.Title) },
                actions = {
                    chips.forEach { chip ->
                        ConveyChip(label = { Text(chip.text, style = RiflingType.Caption) }, selected = chip.on)
                    }
                },
                titleWeight = ConveyWeight.Primary,
            )
        }
        RiflingNotice(message, Modifier.padding(horizontal = 16.dp))
        Box(Modifier.weight(1f).fillMaxSize().imePadding()) { content() }
        Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars).background(RiflingPalette.Surface)) {
            ConveyNavigationBar(
                destinations = Destination.entries,
                selected = destination,
                onSelect = onDestination,
                icon = { d, selected ->
                    Icon(
                        d.icon(),
                        contentDescription = null,
                        tint = if (selected) RiflingPalette.OnSurface else RiflingPalette.OnSurfaceVariant,
                    )
                },
                label = { d, selected ->
                    Text(
                        d.label,
                        style = RiflingType.Caption,
                        color = if (selected) RiflingPalette.OnSurface else RiflingPalette.OnSurfaceVariant,
                    )
                },
            )
        }
    }
}
