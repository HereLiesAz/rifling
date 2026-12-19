package com.azzahid.jezail.ui.screens.bridge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.HoldAction
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.components.SwitchRow
import com.azzahid.jezail.ui.components.TitleText
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.AdbUi
import com.azzahid.jezail.ui.model.BridgeUiState
import com.azzahid.jezail.ui.model.DebugPhase
import com.azzahid.jezail.ui.model.RootState
import com.azzahid.jezail.ui.model.ServerPhase
import compose.conveyance.ConveyWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import compose.conveyance.foundation.ConveyDisclosure
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyOfferPhase

/** Every action the Bridge screen can ask for. The adapter implements them; the screen never touches Android. */
data class BridgeActions(
    val onStart: () -> Unit,
    val onStop: () -> Unit,
    val onRestart: () -> Unit,
    val onCopy: (label: String, text: String) -> Unit,
    val onToggleExposure: (Boolean) -> Unit,
    val onToggleStartOnBoot: (Boolean) -> Unit,
    val onRegeneratePin: () -> Unit,
    val onStartAdb: () -> Unit,
    val onStopAdb: () -> Unit,
    val onSavePort: (Int) -> Unit,
    val onSaveAdbPort: (Int) -> Unit,
    val onEnableDebug: () -> Unit = {},
    val onDisableDebug: () -> Unit = {},
    val onRebootDebug: () -> Unit = {},
)

/**
 * Bridge: the device as a server. Answers whether it is up, where, who can reach it and how to connect a computer. One Heroic action
 * (start or stop). Messages (root missing, start failures) are shown by the shell's notice slot, not here.
 */
@Composable
fun BridgeScreen(state: BridgeUiState, actions: BridgeActions, modifier: Modifier = Modifier) {
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item { StatusSection(state, actions) }
        item { ConnectSection(state, actions) }
        item { NetworkSection(state, actions) }
        item { AdbSection(state, actions) }
        item { DebugModeSection(state, actions) }
        item { StartupSection(state, actions) }
    }
}

private fun ServerPhase.label(): String = when (this) {
    ServerPhase.Stopped -> "Stopped"
    ServerPhase.Starting -> "Starting"
    ServerPhase.Running -> "Running"
    ServerPhase.Stopping -> "Stopping"
    is ServerPhase.Failed -> "Could not start"
}

@Composable
private fun StatusSection(state: BridgeUiState, actions: BridgeActions) {
    val running = state.server == ServerPhase.Running
    val busy = state.server == ServerPhase.Starting || state.server == ServerPhase.Stopping
    val rootMissing = state.root != RootState.Granted && !running
    RiflingCard {
        SectionHeader("Bridge")
        Text(state.server.label(), style = RiflingType.Title, color = if (state.server is ServerPhase.Failed) RiflingPalette.Danger else RiflingPalette.OnSurface)
        if (running && state.address != null) {
            MonoText(state.address, style = RiflingType.MonoMedium)
            RiflingOffer("Copy the bridge address", OfferLabels("Copy address"), { actions.onCopy("Bridge address", state.address) })
        } else {
            Hint(
                when {
                    state.server is ServerPhase.Failed -> state.server.reason
                    state.root == RootState.Checking -> "Checking for root."
                    rootMissing -> "Root is needed to start the bridge."
                    else -> "The bridge serves the web interface, the REST API and the MCP endpoint from this device."
                }
            )
        }
        RiflingOffer(
            purpose = if (running) "Stop the bridge" else "Start the bridge",
            labels = if (running) OfferLabels("Stop bridge", progress = "Stopping") else OfferLabels("Start bridge", progress = "Starting"),
            onInvoke = if (running) actions.onStop else actions.onStart,
            weight = ConveyWeight.Heroic,
            phase = if (busy) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
            blocked = rootMissing,
            fullWidth = true,
        )
    }
}

@Composable
private fun ConnectSection(state: BridgeUiState, actions: BridgeActions) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    var revealed by rememberSaveable { mutableStateOf(false) }
    val running = state.server == ServerPhase.Running
    ConveyDisclosure(title = "Connect a computer", expanded = expanded, onToggle = { expanded = !expanded }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Hint("1. Start the bridge.   2. On the computer, open the pairing page.   3. Enter the PIN.")
            if (running && state.address != null) {
                MonoText("${state.address}/pair")
                RiflingOffer("Copy the pairing address", OfferLabels("Copy pairing address"), { actions.onCopy("Pairing address", "${state.address}/pair") })
            } else {
                Hint("The pairing address appears here once the bridge is running.")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Hint("Pairing PIN")
                    MonoText(if (state.pin.isEmpty()) "Not ready" else if (revealed) state.pin else "••••••", style = RiflingType.MonoLarge)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RiflingOffer("Show or hide the PIN", OfferLabels(if (revealed) "Hide PIN" else "Show PIN"), { revealed = !revealed }, blocked = state.pin.isEmpty())
                RiflingOffer("Copy the PIN", OfferLabels("Copy PIN"), { actions.onCopy("Pairing PIN", state.pin) }, blocked = state.pin.isEmpty())
            }
            Hint("MCP clients need the bearer token that the pairing page returns.")
            RegeneratePin(actions.onRegeneratePin)
        }
    }
}

@Composable
private fun RegeneratePin(onConfirm: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TitleText("Regenerate PIN")
        Hint("Revokes every paired computer and stops the Frida server. Hold to confirm.")
        HoldAction(label = "Hold to regenerate", confirmLabel = "Regenerate PIN", onConfirm = onConfirm)
    }
}

@Composable
private fun NetworkSection(state: BridgeUiState, actions: BridgeActions) {
    val running = state.server == ServerPhase.Running
    RiflingCard {
        SectionHeader("Network")
        if (state.exposed) {
            SwitchRow(
                title = "Reachable from other devices",
                hint = "Any device on this network can reach the bridge, over HTTPS with a certificate made on this device. The PIN and token still protect it.",
                checked = true,
                onCheckedChange = actions.onToggleExposure,
            )
            state.tlsFingerprint?.let { fingerprint ->
                Hint("A browser warns about this certificate the first time, because no authority signed it. Continue only if its SHA-256 fingerprint matches this one.")
                MonoText(fingerprint)
                RiflingOffer("Copy the certificate fingerprint", OfferLabels("Copy fingerprint"), { actions.onCopy("Certificate fingerprint", fingerprint) })
            }
        } else {
            TitleText("Reachable from other devices")
            Hint("Only this device can reach the bridge. Allowing other devices lets anyone on the network try to pair, over HTTPS with a certificate made on this device. Hold to allow it.")
            HoldAction(label = "Hold to allow other devices", confirmLabel = "Allow other devices to reach the bridge", onConfirm = { actions.onToggleExposure(true) }, destructive = false)
        }
        if (running) {
            KeyValueRow("Port", state.port.toString(), mono = true)
            Hint("A change to this setting applies when the bridge restarts.")
            RiflingOffer("Restart the bridge", OfferLabels("Restart bridge"), actions.onRestart)
        } else {
            PortEditor(state.port, actions.onSavePort)
        }
    }
}

/** The bridge port, editable only while the bridge is stopped. Save is blocked, with the reason printed, until the value is valid and changed. */
@Composable
private fun PortEditor(port: Int, onSave: (Int) -> Unit, label: String = "Port (1024 to 65535)", range: IntRange = 1024..65535) {
    var draft by rememberSaveable(port, label) { mutableStateOf(port.toString()) }
    val parsed = draft.toIntOrNull()
    val valid = parsed != null && parsed in range
    val changed = parsed != port
    ConveyField(
        value = draft,
        onValueChange = { draft = it.filter(Char::isDigit).take(5) },
        label = label,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    if (!valid) Hint("Enter a whole number from ${range.first} to ${range.last}.")
    if (changed) {
        RiflingOffer("Save: $label", OfferLabels("Save port"), { parsed?.let(onSave) }, blocked = !valid)
    }
}

@Composable
private fun AdbSection(state: BridgeUiState, actions: BridgeActions) {
    val adb: AdbUi = state.adb
    val canStart = state.exposed && state.root == RootState.Granted
    RiflingCard {
        SectionHeader("ADB over TCP")
        Text(if (adb.running) "Running on port ${adb.port}" else "Stopped", style = RiflingType.Title)
        Hint("A separate service from the bridge. While it runs, any device on the network can try to connect on this port; adb key authorisation is the only protection. Stopping it ends your own adb session too.")
        adb.error?.let { Text(it, style = RiflingType.Body, color = RiflingPalette.Danger) }
        if (!adb.running) PortEditor(adb.port, actions.onSaveAdbPort, label = "ADB port (1 to 65535)", range = 1..65535)
        if (adb.running) {
            HoldAction(label = "Hold to stop ADB", confirmLabel = "Stop ADB", onConfirm = actions.onStopAdb, destructive = false)
        } else {
            RiflingOffer(
                purpose = "Start ADB over TCP",
                labels = OfferLabels("Start ADB", progress = "Starting"),
                onInvoke = actions.onStartAdb,
                phase = if (adb.busy) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                blocked = !canStart,
            )
            if (!canStart) {
                Hint(if (state.root != RootState.Granted) "Root is needed." else "Turn on \"Reachable from other devices\" first: ADB over TCP is reachable from the network.")
            }
        }
    }
}

private fun DebugPhase.label(): String = when (this) {
    DebugPhase.Off -> "Off"
    DebugPhase.EnablePending -> "On after a restart"
    DebugPhase.Active -> "On: every app is debuggable"
    DebugPhase.DisablePending -> "Off after a restart"
}

/**
 * Debuggable device mode. Turning it on is a press-and-hold because it weakens the whole phone; so is the restart, which loses anything
 * unsaved. Turning it off is one tap: leaving the safer state should never be hard.
 */
@Composable
private fun DebugModeSection(state: BridgeUiState, actions: BridgeActions) {
    val debug = state.debug
    val rootOk = state.root == RootState.Granted
    RiflingCard {
        SectionHeader("Debuggable device mode")
        Text(
            debug.phase.label(),
            style = RiflingType.Title,
            color = if (debug.phase == DebugPhase.Off) RiflingPalette.OnSurface else RiflingPalette.Danger,
        )
        Hint(
            "Makes every app on this phone debuggable (ro.debuggable=1), so a debugger can attach to any of them. It takes effect after a " +
                "restart, weakens the whole device, and shows a reminder notification for as long as it is on. Needs Magisk, KernelSU or APatch."
        )
        when {
            debug.busy -> RiflingOffer(
                "Applying the change to debuggable mode",
                OfferLabels("Working", progress = "Working"),
                {},
                phase = ConveyOfferPhase.Progress,
            )
            debug.phase == DebugPhase.Off && !rootOk -> Hint("Root is needed.")
            debug.phase == DebugPhase.Off ->
                HoldAction(label = "Hold to turn on", confirmLabel = "Turn on debuggable mode", onConfirm = actions.onEnableDebug)
            debug.phase == DebugPhase.Active ->
                RiflingOffer("Turn off debuggable mode", OfferLabels("Turn off"), actions.onDisableDebug)
            else -> {
                Hint("Restart the phone to apply this. Anything unsaved on the phone is lost. Hold to restart now.")
                HoldAction(label = "Hold to restart", confirmLabel = "Restart the phone", onConfirm = actions.onRebootDebug)
                if (debug.phase == DebugPhase.EnablePending) {
                    RiflingOffer("Cancel: turn off debuggable mode", OfferLabels("Cancel"), actions.onDisableDebug)
                }
            }
        }
    }
}

@Composable
private fun StartupSection(state: BridgeUiState, actions: BridgeActions) {
    RiflingCard {
        SectionHeader("Startup and tools")
        SwitchRow(
            title = "Start at boot",
            hint = "Start the bridge when the phone starts. Off by default.",
            checked = state.startOnBoot,
            onCheckedChange = actions.onToggleStartOnBoot,
        )
        KeyValueRow("Frida server", if (state.frida.running) "Running${state.frida.port?.let { " on port $it" } ?: ""}" else "Stopped")
        KeyValueRow("Pinned version", state.frida.version, mono = true)
        Hint("Frida stops with the bridge and when the PIN is regenerated.")
    }
}
