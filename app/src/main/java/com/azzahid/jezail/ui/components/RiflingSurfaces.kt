package com.azzahid.jezail.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import compose.conveyance.foundation.ConveyCard

/**
 * A surface. With an Accent tone, Convey's card is filled with the accent (off-white under off-white text) whenever its colour equals
 * the palette's `surfaceContainer`, so a card must be given a colour that differs from it: [RiflingPalette.CardFill], one step off.
 */
@Composable
fun RiflingCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    ConveyCard(modifier = modifier.fillMaxWidth(), color = RiflingPalette.CardFill, onClick = onClick) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/** A section heading: small, spaced capitals, announced as a heading to TalkBack. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = RiflingType.Section,
        color = RiflingPalette.OnSurfaceVariant,
        modifier = modifier.semantics { heading() },
    )
}

/** A screen title, announced as a heading. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = RiflingType.Title, modifier = modifier.semantics { heading() })
}

/** A caption line under a control: what it does or what will happen. */
@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = RiflingType.Caption, color = RiflingPalette.OnSurfaceVariant, modifier = modifier)
}

/** A label and its value on one row; [mono] sets the value in the monospace face for addresses, ports and hashes. */
@Composable
fun KeyValueRow(label: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
        Text(label, style = RiflingType.Body, color = RiflingPalette.OnSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = if (mono) RiflingType.Mono else RiflingType.Body, modifier = Modifier.weight(1.4f))
    }
}

/** Text in the monospace face at the given style, for anything the user may copy or compare. */
@Composable
fun MonoText(text: String, modifier: Modifier = Modifier, style: TextStyle = RiflingType.Mono) {
    Text(text, style = style, modifier = modifier)
}

/** A title inside a card or disclosure: always the primary content colour, whatever the container sets. */
@Composable
fun TitleText(text: String, modifier: Modifier = Modifier, style: TextStyle = RiflingType.Label) {
    Text(text, style = style, color = RiflingPalette.OnSurface, modifier = modifier)
}
