package com.azzahid.jezail.ui.screens.device

import androidx.compose.foundation.lazy.LazyListScope
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.model.FridaUiState

data class FridaActions(val onStart: () -> Unit, val onStop: () -> Unit, val onInstall: () -> Unit, val onUpdate: () -> Unit)

/** Frida: the server's state and lifecycle. It always listens on the loopback address; capture itself is on the Record screen. */
fun LazyListScope.fridaPanel(state: FridaUiState, actions: FridaActions) {
    item {
        RiflingCard {
            KeyValueRow("Server", if (state.running) "running" else "stopped")
            KeyValueRow("Port", state.port, mono = true)
            KeyValueRow("Installed", state.version, mono = true)
            KeyValueRow("Path", state.installPath, mono = true)
            state.busy?.let { Hint(it) }
        }
    }
    item { RiflingOffer(if (state.running) "Stop Frida" else "Start Frida", OfferLabels(if (state.running) "Stop" else "Start"), if (state.running) actions.onStop else actions.onStart, blocked = state.busy != null) }
    item { RiflingOffer("Install the pinned build", OfferLabels("Install"), actions.onInstall, blocked = state.busy != null) }
    item { RiflingOffer("Update to the latest pinned build", OfferLabels("Update"), actions.onUpdate, blocked = state.busy != null) }
}
