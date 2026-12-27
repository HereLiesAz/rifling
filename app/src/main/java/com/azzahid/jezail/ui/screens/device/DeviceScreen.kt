package com.azzahid.jezail.ui.screens.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.DeviceSection
import com.azzahid.jezail.ui.model.DeviceUiState
import com.azzahid.jezail.ui.model.LogBuffer
import compose.conveyance.foundation.ConveyChip
import compose.conveyance.foundation.ConveyField

data class DeviceActions(
    val onSection: (DeviceSection) -> Unit,
    val onRefresh: () -> Unit,
    val onBuffer: (LogBuffer) -> Unit,
    val onFilter: (String) -> Unit,
    val onClearLogs: () -> Unit,
    val onKill: (Int) -> Unit,
    val onSelinux: (Boolean) -> Unit,
    val onCopy: (label: String, text: String) -> Unit,
    val onSetProxy: (String, String) -> Unit = { _, _ -> },
    val onClearProxy: () -> Unit = {},
    val onSetDns: (String, String) -> Unit = { _, _ -> },
    val onClearDns: () -> Unit = {},
    val onSetProperty: (String, String) -> Unit = { _, _ -> },
    val onLive: (Boolean) -> Unit = {},
)

/**
 * Device: what the bridge's web interface shows about the phone, in the app. One section at a time; the Heroic action is Refresh, the
 * only one on this screen. Destructive actions (clear logs, stop a process, SELinux) live inside their own section, not here.
 */
@Composable
fun DeviceScreen(
    state: DeviceUiState,
    actions: DeviceActions,
    files: com.azzahid.jezail.ui.model.FilesUiState,
    fileActions: FilesActions,
    packages: com.azzahid.jezail.ui.model.PackagesUiState,
    packageActions: PackagesActions,
    appData: com.azzahid.jezail.ui.model.AppDataUiState,
    appDataActions: AppDataActions,
    certs: com.azzahid.jezail.ui.model.CertsUiState,
    certsActions: CertsActions,
    controls: com.azzahid.jezail.ui.model.ControlsUiState,
    controlsActions: ControlsActions,
    frida: com.azzahid.jezail.ui.model.FridaUiState,
    fridaActions: FridaActions,
    mirror: com.azzahid.jezail.ui.model.MirrorUiState,
    mirrorActions: MirrorActions,
    terminal: com.azzahid.jezail.ui.model.TerminalUiState,
    terminalActions: TerminalActions,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DeviceSection.entries.forEach { s ->
                    ConveyChip(label = { Text(s.label, style = RiflingType.Caption) }, selected = s == state.section, onClick = { actions.onSection(s) })
                }
            }
        }
        item {
            RiflingOffer(
                if (state.loading) "Reading…" else "Refresh",
                OfferLabels("Refresh"),
                actions.onRefresh,
                blocked = state.loading,
            )
        }
        when (state.section) {
            DeviceSection.Info, DeviceSection.System -> {
                if (state.section == DeviceSection.Info) item { SelinuxRow(state, actions) }
                if (state.section == DeviceSection.System) item { SystemEdits(actions) }
                state.groups.forEach { g ->
                    item(key = "h-${state.section}-${g.title}") { SectionHeader(g.title) }
                    item(key = "c-${state.section}-${g.title}") {
                        RiflingCard {
                            if (g.rows.isEmpty()) Hint("Nothing reported.")
                            g.rows.forEach { (k, v) ->
                                KeyValueRow(k, v, mono = true, modifier = Modifier)
                            }
                        }
                    }
                }
            }
            DeviceSection.Logs -> {
                item { LogControls(state, actions) }
                item { LogBlock(state.lines) }
            }
            DeviceSection.Files -> filesPanel(files, fileActions)
            DeviceSection.Packages -> packagesPanel(packages, packageActions)
            DeviceSection.AppData -> appDataPanel(appData, appDataActions)
            DeviceSection.Certs -> certsPanel(certs, certsActions)
            DeviceSection.Controls -> controlsPanel(controls, controlsActions)
            DeviceSection.Frida -> fridaPanel(frida, fridaActions)
            DeviceSection.Mirror -> mirrorPanel(mirror, mirrorActions)
            DeviceSection.Terminal -> terminalPanel(terminal, terminalActions)
            DeviceSection.Processes -> {
                item { Hint("${state.processes.size} processes, largest memory first. Stopping one sends it the default kill signal.") }
                items(state.processes, key = { it.pid }) { p ->
                    RiflingCard(onClick = null) {
                        KeyValueRow("${p.pid} · ${p.user}", p.name, mono = true)
                        p.rssKb?.let { Hint("${it / 1024} MiB resident") }
                        RiflingOffer("Stop ${p.pid}", OfferLabels("Stop"), { actions.onKill(p.pid) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SelinuxRow(state: DeviceUiState, actions: DeviceActions) {
    val mode = state.groups.firstOrNull { it.title == "SELinux" }?.rows?.firstOrNull()?.second.orEmpty()
    val enforcing = mode.equals("Enforcing", ignoreCase = true)
    if (mode.isNotEmpty()) {
        RiflingOffer(
            if (enforcing) "Make SELinux permissive" else "Make SELinux enforcing",
            OfferLabels("Change"),
            { actions.onSelinux(!enforcing) },
        )
    }
}

@Composable
private fun LogControls(state: DeviceUiState, actions: DeviceActions) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        LogBuffer.entries.forEach { b ->
            ConveyChip(label = { Text(b.label, style = RiflingType.Caption) }, selected = b == state.buffer, onClick = { actions.onBuffer(b) })
        }
    }
    ConveyField(value = state.filter, onValueChange = actions.onFilter, label = "Filter (applied on Refresh)")
    RiflingOffer(if (state.live) "Stop live stream" else "Stream live", OfferLabels(if (state.live) "Stop" else "Stream"), { actions.onLive(!state.live) })
    RiflingOffer("Clear all logs", OfferLabels("Clear"), actions.onClearLogs)
}

@Composable
private fun LogBlock(lines: List<String>) {
    if (lines.isEmpty()) { Hint("No lines. Press Refresh."); return }
    RiflingCard {
        lines.takeLast(200).forEach { MonoText(it, style = RiflingType.Caption) }
    }
}

@Composable
private fun SystemEdits(actions: DeviceActions) {
    var host by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    var port by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    var dns1 by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    var dns2 by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    var key by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    var value by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    SectionHeader("Change")
    RiflingCard {
        ConveyField(value = host, onValueChange = { host = it.take(200) }, label = "Proxy host")
        ConveyField(value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) }, label = "Proxy port")
        RiflingOffer("Set proxy", OfferLabels("Set"), { actions.onSetProxy(host, port) }, blocked = host.isBlank() || port.isBlank())
        RiflingOffer("Clear proxy", OfferLabels("Clear"), actions.onClearProxy)
        ConveyField(value = dns1, onValueChange = { dns1 = it.take(60) }, label = "Primary DNS")
        ConveyField(value = dns2, onValueChange = { dns2 = it.take(60) }, label = "Secondary DNS (optional)")
        RiflingOffer("Set DNS", OfferLabels("Set"), { actions.onSetDns(dns1, dns2) }, blocked = dns1.isBlank())
        RiflingOffer("Clear DNS", OfferLabels("Clear"), actions.onClearDns)
        ConveyField(value = key, onValueChange = { key = it.take(92) }, label = "System property name")
        ConveyField(value = value, onValueChange = { value = it.take(92) }, label = "Value")
        Hint("A property change lasts until the phone restarts, and a wrong value can break the system.")
        com.azzahid.jezail.ui.components.HoldAction("Hold to set property", "Set $key", { actions.onSetProperty(key, value) })
    }
}
