package com.azzahid.jezail.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.model.StatusChip
import com.azzahid.jezail.ui.model.UiMessage
import com.azzahid.jezail.ui.screens.bridge.BridgeActions
import com.azzahid.jezail.ui.screens.bridge.BridgeScreen
import com.azzahid.jezail.ui.viewmodels.BridgeViewModel

/**
 * Bridge, wired to the device: the stateless screen, its state from [BridgeViewModel], and every action implemented here. Messages
 * (root missing with "Check again", a start failure, an ADB failure, a pending restart, "Copied") go to the shell's notice slot through
 * [onMessage]; none is drawn inside the screen. Copying uses Android's clipboard, and the PIN is marked sensitive so Android does not
 * preview it.
 */
@Composable
fun BridgeRoute(onMessage: (UiMessage?) -> Unit, modifier: Modifier = Modifier) {
    val vm: BridgeViewModel = viewModel()
    val model by vm.model.collectAsState()
    val state = remember(model) { model.ui() }
    val context = LocalContext.current
    val notice = rememberTransientNotice()

    val actions = BridgeActions(
        onStart = vm::start,
        onStop = vm::stop,
        onRestart = vm::restart,
        onCopy = { label, text -> copyAndNotify(context, notice, label, text, sensitive = text.isNotEmpty() && text == state.pin) },
        onToggleExposure = vm::setExposed,
        onToggleStartOnBoot = vm::setStartOnBoot,
        onRegeneratePin = vm::regeneratePin,
        onStartAdb = vm::startAdb,
        onStopAdb = vm::stopAdb,
        onSavePort = { port ->
            val problem = vm.savePort(port)
            if (problem == null) notice.done("Port saved: the bridge will start on $port.") else notice.problem(problem)
        },
        onSaveAdbPort = { port ->
            val problem = vm.saveAdbPort(port)
            if (problem == null) notice.done("ADB port saved: ADB will start on $port.") else notice.problem(problem)
        },
    )

    PublishMessage(
        bridgeMessage(state, model.restartPending, BridgeMessageActions(vm::recheckRoot, vm::restart), notice.message),
        onMessage,
    )
    BridgeScreen(state, actions, modifier)
}

/**
 * The two chips the shell shows beside every screen's title: whether root is granted, and whether the bridge is up. They follow the same
 * state the Bridge screen does, so they are right on every destination.
 */
@Composable
fun rememberShellChips(): List<StatusChip> {
    val vm: BridgeViewModel = viewModel()
    val model by vm.model.collectAsState()
    return remember(model.root, model.server) { shellChips(model.root, model.server) }
}
