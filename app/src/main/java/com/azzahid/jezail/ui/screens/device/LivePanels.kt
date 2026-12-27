package com.azzahid.jezail.ui.screens.device

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.MirrorUiState
import com.azzahid.jezail.ui.model.TerminalUiState
import compose.conveyance.foundation.ConveyField

data class MirrorActions(val onStart: () -> Unit, val onStop: () -> Unit, val onQuality: (Int) -> Unit, val onScale: (Float) -> Unit)

/** Mirror: the phone's own screen, refreshed about twice a second while this section is open. View only, as the bridge's socket is. */
fun LazyListScope.mirrorPanel(state: MirrorUiState, actions: MirrorActions) {
    item {
        RiflingOffer(if (state.running) "Stop mirroring" else "Start mirroring", OfferLabels(if (state.running) "Stop" else "Start"), if (state.running) actions.onStop else actions.onStart)
    }
    item {
        RiflingCard {
            Hint("Quality ${state.quality}, scale ${"%.1f".format(state.scale)}. Higher is sharper and slower.")
            RiflingOffer("Sharper", OfferLabels("Up"), { actions.onQuality(state.quality + 10); actions.onScale(state.scale + 0.1f) }, blocked = state.quality >= 100)
            RiflingOffer("Faster", OfferLabels("Down"), { actions.onQuality(state.quality - 10); actions.onScale(state.scale - 0.1f) }, blocked = state.quality <= 10)
        }
    }
    state.problem?.let { item { Hint(it) } }
    state.frame?.let { bytes ->
        item(key = "frame-${state.frames}") {
            val bmp = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
            if (bmp != null) Image(bmp, contentDescription = "The device screen, frame ${state.frames}", contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth())
        }
    }
}

data class TerminalActions(val onOpen: () -> Unit, val onClose: () -> Unit, val onCommand: (String) -> Unit, val onRun: () -> Unit)

/** Terminal: a root shell on the phone. Closing it ends the shell; nothing keeps running after the screen or the app goes. */
fun LazyListScope.terminalPanel(state: TerminalUiState, actions: TerminalActions) {
    item {
        Hint("This is a root shell. Commands run as root with nothing to undo them.")
    }
    item {
        RiflingOffer(if (state.open) "Close the shell" else "Open a root shell", OfferLabels(if (state.open) "Close" else "Open"), if (state.open) actions.onClose else actions.onOpen)
    }
    state.problem?.let { item { Hint(it) } }
    if (state.open) {
        if (state.cwd.isNotBlank()) item { Hint("In ${state.cwd}") }
        item { ConveyField(value = state.command, onValueChange = actions.onCommand, label = "Command") }
        item { RiflingOffer("Run", OfferLabels("Run"), actions.onRun, blocked = state.command.isBlank()) }
    }
    if (state.output.isNotEmpty()) item { RiflingCard { MonoText(state.output, style = RiflingType.Caption) } }
}
