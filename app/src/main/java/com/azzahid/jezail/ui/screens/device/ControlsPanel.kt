package com.azzahid.jezail.ui.screens.device

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.ControlsUiState
import com.azzahid.jezail.ui.model.IntentKind
import compose.conveyance.foundation.ConveyChip
import compose.conveyance.foundation.ConveyField

data class ControlsActions(
    val onEdit: ((ControlsUiState) -> ControlsUiState) -> Unit,
    val onKey: (String) -> Unit,
    val onType: () -> Unit,
    val onKeycode: () -> Unit = {},
    val onReadClipboard: () -> Unit,
    val onWriteClipboard: () -> Unit,
    val onClearClipboard: () -> Unit,
    val onScreenshot: () -> Unit,
    val onSendIntent: () -> Unit,
)

private val keys = listOf("Home", "Back", "Menu", "Recent", "Power", "Volume up", "Volume down", "Mute")

/** Controls: press keys, type, use the clipboard, take a screenshot, send an intent: what the web interface's remote panel does. */
fun LazyListScope.controlsPanel(state: ControlsUiState, actions: ControlsActions) {
    item { SectionHeader("Keys") }
    item {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            keys.forEach { k -> ConveyChip(label = { Text(k, style = RiflingType.Caption) }, onClick = { actions.onKey(k) }) }
        }
    }
    item { ConveyField(value = state.keycode, onValueChange = { v -> actions.onEdit { it.copy(keycode = v.filter(Char::isDigit).take(3)) } }, label = "Key code (Android KEYCODE number)") }
    item { RiflingOffer("Send key code", OfferLabels("Send"), actions.onKeycode, blocked = state.keycode.isBlank()) }
    item { SectionHeader("Text") }
    item { ConveyField(value = state.text, onValueChange = { v -> actions.onEdit { it.copy(text = v.take(500)) } }, label = "Type into the focused field") }
    item { RiflingOffer("Type", OfferLabels("Type"), actions.onType, blocked = state.text.isEmpty()) }
    item { SectionHeader("Clipboard") }
    item { ConveyField(value = state.clipboard, onValueChange = { v -> actions.onEdit { it.copy(clipboard = v.take(5000)) } }, label = "Clipboard text") }
    item {
        RiflingCard {
            RiflingOffer("Read clipboard", OfferLabels("Read"), actions.onReadClipboard)
            RiflingOffer("Set clipboard", OfferLabels("Set"), actions.onWriteClipboard)
            RiflingOffer("Clear clipboard", OfferLabels("Clear"), actions.onClearClipboard)
        }
    }
    item { SectionHeader("Screenshot") }
    item { RiflingOffer("Take screenshot", OfferLabels("Capture"), actions.onScreenshot) }
    state.shot?.let { bytes ->
        item(key = "shot") {
            val bmp = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
            if (bmp != null) Image(bmp, contentDescription = "Screenshot of the device", contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth())
            else Hint("The screenshot could not be decoded.")
        }
    }
    item { SectionHeader("Intent") }
    item {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IntentKind.entries.forEach { k ->
                ConveyChip(label = { Text(k.label, style = RiflingType.Caption) }, selected = k == state.kind, onClick = { actions.onEdit { it.copy(kind = k) } })
            }
        }
    }
    item { ConveyField(value = state.action, onValueChange = { v -> actions.onEdit { it.copy(action = v.take(200)) } }, label = "Action (android.intent.action.VIEW)") }
    item { ConveyField(value = state.pkg, onValueChange = { v -> actions.onEdit { it.copy(pkg = v.take(200)) } }, label = "Package") }
    item { ConveyField(value = state.cls, onValueChange = { v -> actions.onEdit { it.copy(cls = v.take(200)) } }, label = "Class (needs a package)") }
    item { ConveyField(value = state.data, onValueChange = { v -> actions.onEdit { it.copy(data = v.take(500)) } }, label = "Data URI") }
    item { RiflingOffer("Send intent", OfferLabels("Send"), actions.onSendIntent) }
    if (state.output.isNotBlank()) item { RiflingCard { MonoText(state.output, style = RiflingType.Caption) } }
}
