package com.azzahid.jezail.ui.screens.record

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.azzahid.jezail.ui.components.Hint
import com.azzahid.jezail.ui.components.HoldAction
import com.azzahid.jezail.ui.components.KeyValueRow
import com.azzahid.jezail.ui.components.MonoText
import com.azzahid.jezail.ui.components.OfferLabels
import com.azzahid.jezail.ui.components.RiflingCard
import com.azzahid.jezail.ui.components.RiflingOffer
import com.azzahid.jezail.ui.components.percentLabel
import com.azzahid.jezail.ui.components.SectionHeader
import com.azzahid.jezail.ui.components.SwitchRow
import com.azzahid.jezail.ui.components.TitleText
import com.azzahid.jezail.ui.design.RiflingPalette
import com.azzahid.jezail.ui.design.RiflingType
import com.azzahid.jezail.ui.model.AppFilter
import com.azzahid.jezail.ui.model.AppRowUi
import com.azzahid.jezail.ui.model.BuildKindUi
import com.azzahid.jezail.ui.model.CheckpointUi
import com.azzahid.jezail.ui.model.EvidenceSectionUi
import com.azzahid.jezail.ui.model.HistoryEntryUi
import com.azzahid.jezail.ui.model.ImportSourceUi
import com.azzahid.jezail.ui.model.ImportStatus
import com.azzahid.jezail.ui.model.InjectorUi
import com.azzahid.jezail.ui.model.RecordOptionsUi
import com.azzahid.jezail.ui.model.RecordPhase
import com.azzahid.jezail.ui.model.RecordUiState
import com.azzahid.jezail.ui.model.RecordingUi
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyAvatar
import compose.conveyance.foundation.ConveyChip
import compose.conveyance.foundation.ConveyDisclosure
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyListItem
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveySegmentedControl
import compose.conveyance.foundation.ConveyState
import compose.conveyance.foundation.ConveyYield
import compose.conveyance.foundation.conveyYield

data class RecordActions(
    val onRefreshApps: () -> Unit,
    val onSelectApp: (packageName: String) -> Unit,
    val onToggleLogcat: (Boolean) -> Unit,
    val onToggleUiEvents: (Boolean) -> Unit,
    val onOpenAccessibilitySettings: () -> Unit,
    val onRecord: () -> Unit,
    val onStop: () -> Unit,
    val onAddBookmark: (label: String) -> Unit,
    val onImport: (sourceId: String) -> Unit,
    val onExport: () -> Unit,
    val onDiscard: () -> Unit,
    val onRetryRestore: () -> Unit,
    val onDeleteArchived: (id: String) -> Unit,
    val onOpenArchived: (id: String) -> Unit = {},
    /** Set the exported session as the comparison baseline, or null to go back to the default (always the newest). */
    val onSetComparisonBaseline: (id: String?) -> Unit = {},
    /** Save the claim of which build a CPU profile came from (blank clears it). */
    val onClaimProfileBuild: (sha256: String) -> Unit = {},
    /** Remove the comparison APK, keeping the baseline. */
    val onClearComparison: () -> Unit = {},
    val onToggleCalls: (Boolean) -> Unit = {},
    val onToggleSimpleperf: (Boolean) -> Unit = {},
    val onSetCallTargets: (String) -> Unit = {},
    val onToggleCallNetwork: (Boolean) -> Unit = {},
    val onInstallInjector: () -> Unit = {},
    val onRunLaunchSmokeScenario: () -> Unit = {},
    val onRunLiveScenario: (String) -> Unit = {},
)

enum class RecordTab(val label: String) { Record("Record"), Review("Review"), History("History") }

/**
 * Record: pick an installed app, record it, review what was captured, export it. One flow, three tabs. The Heroic action is whichever
 * step is next (Record, Stop, Export). Refusals from the recorder go to the shell's notice slot with a reason; nothing is hidden when a
 * prerequisite is missing, it is shown blocked with the reason.
 */
@Composable
fun RecordScreen(state: RecordUiState, actions: RecordActions, modifier: Modifier = Modifier, initialTab: RecordTab? = null, expandEvidence: Boolean = false) {
    val recorded = state.phase in setOf(RecordPhase.Stopped, RecordPhase.Exporting, RecordPhase.Exported)
    var tab by rememberSaveable(recorded) { mutableStateOf(initialTab ?: if (recorded) RecordTab.Review else RecordTab.Record) }
    var query by rememberSaveable { mutableStateOf("") }
    var appFilter by rememberSaveable { mutableStateOf(AppFilter.All) }
    val pick = PickControls(query, { query = it }, appFilter, { appFilter = it })
    Column(modifier.fillMaxSize()) {
        ConveySegmentedControl(
            options = RecordTab.entries,
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.padding16().height(52.dp),
            isLocked = { it == RecordTab.Review && !recorded },
            onRefuse = { },
        ) { option, isSelected ->
            Text(option.label, style = RiflingType.Label, color = if (isSelected) RiflingPalette.Surface else RiflingPalette.OnSurface)
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (tab) {
                RecordTab.Record -> recordTab(state, actions, pick)
                RecordTab.Review -> reviewTab(state, actions, expandEvidence)
                RecordTab.History -> historyTab(state, actions)
            }
        }
    }
}

private fun Modifier.padding16(): Modifier = this.then(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

// ---- Record tab ---------------------------------------------------------------------------------------------------------------

private fun LazyListScope.recordTab(state: RecordUiState, actions: RecordActions, pick: PickControls) {
    when (state.phase) {
        RecordPhase.Restoring -> item { Hint("Recovering the last recording.") }
        RecordPhase.RestoreFailed -> item {
            RiflingCard {
                TitleText("The last recording could not be recovered")
                Hint("Its local checkpoint could not be read. You can try again.")
                RiflingOffer("Retry recovering the recording", OfferLabels("Retry"), actions.onRetryRestore, weight = ConveyWeight.Primary)
            }
        }
        RecordPhase.Idle, RecordPhase.Starting -> idleContent(state, actions, pick)
        RecordPhase.Recording -> state.recording?.let { rec -> item { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { RecordingCard(rec, state.checkpoint, actions) } } }
        RecordPhase.Stopped, RecordPhase.Exporting, RecordPhase.Exported -> item {
            RiflingCard {
                TitleText("Recording finished")
                Hint("Open the Review tab to add evidence, look at what was captured, and export it.")
            }
        }
    }
}

private fun LazyListScope.idleContent(state: RecordUiState, actions: RecordActions, pick: PickControls) {
    val selected = state.apps.firstOrNull { it.packageName == state.selectedPackage }
    item { RecordCard(state, selected, actions) }
    item { OptionsCard(state, selected, actions) }
    val shown = appsShown(state, pick)
    item(key = "apps-header") { PickHeader(state, pick, shown.size) }
    // One row per app, composed only when scrolled to: a phone can list hundreds of packages.
    items(shown, key = { "app:" + it.packageName }) { app -> AppRow(app, state.selectedPackage, actions) }
    item(key = "apps-refresh") {
        RiflingOffer("Refresh the app list", OfferLabels("Refresh apps", progress = "Refreshing"), actions.onRefreshApps,
            phase = if (state.appsLoading) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite)
    }
}

@Composable
private fun RecordCard(state: RecordUiState, selected: AppRowUi?, actions: RecordActions) {
    val starting = state.phase == RecordPhase.Starting
    RiflingCard {
        SectionHeader("Record")
        TitleText(selected?.label ?: "No app chosen", style = RiflingType.Title)
        if (selected != null) {
            MonoText(selected.packageName, style = RiflingType.Mono)
            Hint(selected.buildKind.explains)
        } else {
            Hint("Choose an installed app below.")
        }
        Hint("One sample per second, stopping by itself after ${MaxMinutes} minutes. Nothing is injected into the app unless you turn on call capture below.")
        RiflingOffer(
            purpose = "Record the chosen app",
            labels = OfferLabels(if (selected == null) "Record" else "Record ${selected.label}", progress = "Cancel startup"),
            onInvoke = actions.onRecord,
            weight = ConveyWeight.Heroic,
            phase = if (starting) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
            blocked = selected == null,
            fullWidth = true,
            onInterrupt = if (starting) actions.onStop else null,
        )
    }
}

private const val MaxMinutes = 10

@Composable
private fun OptionsCard(state: RecordUiState, selected: AppRowUi?, actions: RecordActions) {
    val o = state.options
    RiflingCard {
        SectionHeader("What to capture")
        Hint("Process accounting is always on. These add more and are off until you turn them on.")
        SwitchRow(
            title = "Logcat text",
            hint = if (o.rootGranted) "This app's own log lines. Redacted when saved." else "Needs root. Root is not available.",
            checked = o.logcat,
            onCheckedChange = actions.onToggleLogcat,
        )
        SwitchRow(
            title = "UI events",
            hint = when {
                selected == null -> "Only for a debuggable build. Choose an app first."
                !o.selectedIsDebuggable -> "Only for a debuggable build; ${selected.label} is not."
                !o.accessibilityConnected -> "Needs the accessibility service. Turn it on in Settings."
                else -> "Click, scroll and window timing only. No screen contents or text."
            },
            checked = o.uiEvents,
            onCheckedChange = actions.onToggleUiEvents,
        )
        RiflingOffer(
            "Open accessibility settings",
            OfferLabels(if (o.accessibilityConnected) "Accessibility settings (connected)" else "Open accessibility settings"),
            actions.onOpenAccessibilitySettings,
        )
        CallCaptureOptions(o, actions)
        SwitchRow(
            title = "Live CPU profile (Simpleperf)",
            hint = if (o.rootGranted) "Captures a 10-second CPU profile of the app's main process. Temporary files are deleted."
                else "Needs root. Root is not available.",
            checked = o.simpleperf,
            onCheckedChange = actions.onToggleSimpleperf,
        )
    }
}

/**
 * Call capture: Frida, run on this device by Rifling itself, attaches to the app while it records and logs the Java methods named here and
 * its network activity (addresses, lookups and request lines; never bodies or headers). Off until switched on, root only.
 */
@Composable
private fun CallCaptureOptions(o: RecordOptionsUi, actions: RecordActions) {
    val calls = o.calls
    SwitchRow(
        title = "Call capture (Frida)",
        hint = if (o.rootGranted) {
            "Attaches Frida to the app while it records, on this device. It can change how the app behaves. Redacted when saved."
        } else {
            "Needs root. Root is not available."
        },
        checked = calls.on,
        onCheckedChange = actions.onToggleCalls,
    )
    if (!calls.on) return
    SwitchRow(
        title = "Network activity",
        hint = "Connections, name lookups and request lines. No bodies, no headers.",
        checked = calls.network,
        onCheckedChange = actions.onToggleCallNetwork,
    )
    ConveyField(
        value = calls.targets,
        onValueChange = actions.onSetCallTargets,
        label = "Java classes to trace (optional)",
    )
    Hint(calls.problem ?: "Comma separated: com.example.Api or com.example.Api!login. Every method of a class is traced unless you name one.")
    when (calls.injector) {
        InjectorUi.Ready -> Hint("The Frida injector is installed and verified.")
        InjectorUi.Installing, InjectorUi.Missing, InjectorUi.Unknown -> {
            val installing = calls.injector == InjectorUi.Installing
            Hint(
                if (installing) "Installing the Frida injector: download, then a check against its pinned digest. Keep the app open."
                else "Call capture needs the Frida injector, a one-time download of about 85 MB, checked against a pinned digest before it is installed."
            )
            RiflingOffer(
                "Install the Frida injector",
                OfferLabels("Install injector", progress = percentLabel(calls.installStage ?: "Installing", calls.installProgress)),
                actions.onInstallInjector,
                phase = if (installing) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                blocked = calls.injector == InjectorUi.Unknown,
                progress = if (installing) calls.installProgress else null,
            )
        }
    }
}

/** What the app picker has been asked: kept by the screen, since the list itself is lazy and cannot hold it. */
private class PickControls(val query: String, val onQuery: (String) -> Unit, val filter: AppFilter, val onFilter: (AppFilter) -> Unit)

private fun appsShown(state: RecordUiState, pick: PickControls): List<AppRowUi> = state.apps.filter { app ->
    (pick.query.isBlank() || app.label.contains(pick.query, ignoreCase = true) || app.packageName.contains(pick.query, ignoreCase = true)) &&
        when (pick.filter) {
            AppFilter.All -> true
            AppFilter.Debuggable -> app.buildKind == BuildKindUi.Debuggable
            AppFilter.Running -> app.running
        }
}

@Composable
private fun PickHeader(state: RecordUiState, pick: PickControls, shownCount: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("Installed apps")
        ConveyField(value = pick.query, onValueChange = pick.onQuery, label = "Search by name or package")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppFilter.entries.forEach { f ->
                ConveyChip(label = { Text(f.label, style = RiflingType.Caption) }, selected = f == pick.filter, onClick = { pick.onFilter(f) })
            }
        }
        Hint(if (state.appsLoading) "Loading apps." else "$shownCount of ${state.apps.size} apps")
    }
}

@Composable
private fun AppRow(app: AppRowUi, selectedPackage: String?, actions: RecordActions) {
    // A selected row is filled with the inversion tone, so its text must invert too.
    val chosen = app.packageName == selectedPackage
    val main = if (chosen) RiflingPalette.Surface else RiflingPalette.OnSurface
    val quiet = if (chosen) RiflingPalette.Surface else RiflingPalette.OnSurfaceVariant
    ConveyListItem(
        title = { Text(app.label, style = RiflingType.Label, color = main) },
        subtitle = {
            Column {
                Text(app.packageName, style = RiflingType.Caption, color = quiet)
                Text(app.buildKind.short, style = RiflingType.Caption, color = quiet)
            }
        },
        leading = {
            ConveyAvatar(
                name = app.label,
                size = 40.dp,
                backgroundColor = if (chosen) RiflingPalette.Surface else RiflingPalette.ContainerHighest,
                contentColor = RiflingPalette.OnSurface,
            )
        },
        trailing = { if (app.running) Text("Running", style = RiflingType.Caption, color = if (chosen) RiflingPalette.Surface else RiflingPalette.Success) },
        state = if (chosen) ConveyState.Selected else ConveyState.Rest,
        onClick = { actions.onSelectApp(app.packageName) },
    )
}

@Composable
private fun RecordingCard(rec: RecordingUi, checkpoint: CheckpointUi, actions: RecordActions) {
    var bookmark by rememberSaveable { mutableStateOf("") }
    val progress = if (rec.maxSamples > 0) rec.samples.toFloat() / rec.maxSamples else 0f
    RiflingCard {
        SectionHeader("Recording")
        TitleText(rec.label, style = RiflingType.Title)
        MonoText(rec.packageName)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("${rec.samples} samples", style = RiflingType.MonoMedium)
            Text("${rec.samples / 60}:${(rec.samples % 60).toString().padStart(2, '0')}", style = RiflingType.MonoMedium)
        }
        Box(
            Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(RiflingPalette.ContainerHighest)
                .conveyYield(ConveyYield.Determinate(progress), fillColor = RiflingPalette.OnSurface, shape = RoundedCornerShape(4.dp)),
        )
        Hint("Stops by itself at ${rec.maxSamples} samples.")
        SectionHeader("Live scenarios")
        Hint("Runs only while recording. These pre-reviewed checks launch the selected app, wait and inspect process visibility; they do not send arbitrary intents or change device settings.")
        RiflingOffer("Launch visibility", OfferLabels("Run"), { actions.onRunLiveScenario("launch_visibility") })
        RiflingOffer("Repeated launch", OfferLabels("Run"), { actions.onRunLiveScenario("relaunch_visibility") })
        RiflingOffer("Settled launch", OfferLabels("Run"), { actions.onRunLiveScenario("settled_launch") })
        if (checkpoint == CheckpointUi.Failed) Hint(checkpointText(checkpoint))
        RiflingOffer(
            purpose = "Stop recording",
            labels = OfferLabels("Stop recording"),
            onInvoke = actions.onStop,
            weight = ConveyWeight.Heroic,
            fullWidth = true,
        )
    }
    RiflingCard {
        SectionHeader("Bookmarks")
        ConveyField(value = bookmark, onValueChange = { bookmark = it.take(80) }, label = "Label for this moment")
        RiflingOffer(
            "Add a bookmark",
            OfferLabels("Add bookmark (${rec.bookmarks.size} of ${rec.bookmarkLimit})"),
            { actions.onAddBookmark(bookmark); bookmark = "" },
            blocked = bookmark.isBlank() || rec.bookmarks.size >= rec.bookmarkLimit,
        )
        rec.bookmarks.takeLast(5).forEach { Text(it, style = RiflingType.Body) }
    }
    RiflingCard {
        SectionHeader("Processes seen")
        if (rec.processes.isEmpty()) Hint("None yet.") else rec.processes.take(8).forEach { MonoText(it) }
    }
    if (rec.uiEvents.isNotEmpty()) {
        RiflingCard {
            SectionHeader("UI events")
            rec.uiEvents.forEachIndexed { i, line -> if (i == 0) Hint(line) else MonoText(line) }
        }
    }
    if (rec.recent.isNotEmpty()) {
        RiflingCard {
            SectionHeader("Latest samples")
            rec.recent.forEach { MonoText(it) }
        }
    }
}

// ---- Review tab ---------------------------------------------------------------------------------------------------------------

private fun LazyListScope.reviewTab(state: RecordUiState, actions: RecordActions, expandEvidence: Boolean) {
    val recorded = state.phase in setOf(RecordPhase.Stopped, RecordPhase.Exporting, RecordPhase.Exported)
    if (!recorded) {
        item { Hint("Nothing recorded yet. Record an app first.") }
        return
    }
    if (state.checkpoint != CheckpointUi.None) item { Hint(checkpointText(state.checkpoint)) }
    item { ExportCard(state, actions) }
    state.sources.groupBy { it.group }.forEach { (group, sources) ->
        item { SectionHeader("Add: $group") }
        items(sources, key = { "source:${it.id}" }) { SourceRow(it, state.phase == RecordPhase.Exported, actions) }
    }
    if (state.evidence.isNotEmpty()) {
        item { SectionHeader("What was captured") }
        items(state.evidence, key = { "evidence:${it.id}" }) { EvidenceBlock(it, editable = state.phase != RecordPhase.Exported, expand = expandEvidence, actions) }
    }
    item {
        RiflingCard {
            SectionHeader("Discard")
            if (state.phase == RecordPhase.Exported) {
                Hint("The export is saved. Clearing this recording lets you record again.")
                RiflingOffer("Clear the recording", OfferLabels("Clear recording"), actions.onDiscard)
            } else {
                Hint("Deletes this recording without exporting it.")
                HoldAction(label = "Hold to discard", confirmLabel = "Discard the recording", onConfirm = actions.onDiscard)
            }
        }
    }
}

@Composable
private fun ExportCard(state: RecordUiState, actions: RecordActions) {
    val exported = state.phase == RecordPhase.Exported
    RiflingCard {
        SectionHeader("Export")
        if (exported) {
            TitleText("Exported", style = RiflingType.Title)
            state.exportedName?.let { MonoText(it) }
            Hint("Redacted JSON, and a redacted copy kept in History.")
        } else {
            Hint("Saves the recording and everything added to it as redacted JSON, and keeps a copy in History.")
            RiflingOffer(
                purpose = "Export the recording",
                labels = OfferLabels("Export JSON", progress = "Exporting"),
                onInvoke = actions.onExport,
                weight = ConveyWeight.Heroic,
                phase = if (state.phase == RecordPhase.Exporting) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                fullWidth = true,
            )
        }
    }
}

@Composable
private fun SourceRow(source: ImportSourceUi, locked: Boolean, actions: RecordActions) {
    val status = source.status
    ConveyListItem(
        title = { Text(source.title, style = RiflingType.Label, color = RiflingPalette.OnSurface) },
        subtitle = {
            Text(
                when (status) {
                    is ImportStatus.Failed -> status.reason
                    is ImportStatus.Loaded -> status.summary
                    else -> source.blockedReason ?: source.hint
                },
                style = RiflingType.Caption,
                color = if (status is ImportStatus.Failed) RiflingPalette.Danger else RiflingPalette.OnSurfaceVariant,
            )
        },
        trailing = {
            Text(
                when (status) {
                    ImportStatus.Empty -> if (source.blockedReason != null) "Blocked" else "Add"
                    ImportStatus.Working -> "Reading"
                    is ImportStatus.Loaded -> "Replace"
                    is ImportStatus.Failed -> "Retry"
                },
                style = RiflingType.Caption,
                color = RiflingPalette.OnSurface,
            )
        },
        state = if (source.blockedReason != null) ConveyState.Blocked else if (status is ImportStatus.Working) ConveyState.Yielding else ConveyState.Rest,
        onClick = if (locked) null else ({ actions.onImport(source.id) }),
        onRefuse = { },
    )
}

@Composable
private fun EvidenceBlock(section: EvidenceSectionUi, editable: Boolean, expand: Boolean, actions: RecordActions) {
    var open by rememberSaveable(section.id) { mutableStateOf(expand) }
    var revealed by rememberSaveable(section.id) { mutableStateOf(expand) }
    ConveyDisclosure(title = section.title, expanded = open, onToggle = { open = !open }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Hint(section.summary)
            val reveal = section.reveal
            if (reveal == null || revealed) {
                section.flameGraph?.let { com.azzahid.jezail.ui.components.FlameGraphView(it) }
                section.lines.forEach { MonoText(it) }
            }
            if (reveal != null) {
                RiflingOffer(
                    if (revealed) "Hide the outline" else "Show the outline",
                    OfferLabels(if (revealed) reveal.hideLabel else reveal.showLabel),
                    { revealed = !revealed },
                )
            }
            section.list?.let { FilterListView(section.id, it) }
            section.lookup?.let { NativeLookupView(section.id, it) }
            // Claims and clearing change the recording, so they are offered only while it can still be changed.
            if (editable) section.claim?.let { BuildClaimView(section.id, it, actions.onClaimProfileBuild) }
            if (editable) section.clearLabel?.let {
                ClearEvidenceView(it, "Remove the comparison APK and keep the build APK", actions.onClearComparison)
            }
        }
    }
}

private fun checkpointText(checkpoint: CheckpointUi): String = when (checkpoint) {
    CheckpointUi.None -> ""
    CheckpointUi.Saving -> "Saving the recording on this device."
    CheckpointUi.Saved -> "Saved on this device, so it survives Rifling being closed."
    CheckpointUi.Failed -> "Not saved on this device. Use Retry saving in the message at the top."
}

// ---- History tab --------------------------------------------------------------------------------------------------------------

private fun LazyListScope.historyTab(state: RecordUiState, actions: RecordActions) {
    if (state.history.isEmpty()) {
        item { Hint("No saved recordings yet. Exporting a recording keeps a redacted copy here.") }
        return
    }
    item { Hint("${state.history.size} saved, newest first. Older ones are deleted automatically past the limits in Settings.") }
    items(state.history, key = { "history:${it.id}" }) { HistoryRow(it, actions) }
}

@Composable
private fun HistoryRow(entry: HistoryEntryUi, actions: RecordActions) {
    RiflingOffer("Open saved recording: ${entry.label}", OfferLabels("Open"), { actions.onOpenArchived(entry.id) })
    RiflingCard {
        TitleText(entry.label)
        KeyValueRow("Saved", entry.whenText)
        KeyValueRow("Size", entry.sizeText)
        KeyValueRow("SHA-256", entry.shortHash, mono = true)
        if (!entry.exported) Hint("Local archive only. It is not exposed through MCP until explicitly exported.")
        if (entry.isBaseline) {
            Hint("Comparison baseline for ${entry.label}. New recordings of it are compared against this one instead of the newest.")
            RiflingOffer("Go back to comparing against the newest", OfferLabels("Use the newest instead"), { actions.onSetComparisonBaseline(null) })
        } else {
            RiflingOffer("Compare future recordings of ${entry.label} against this one instead of the newest", OfferLabels("Use as comparison baseline"), { actions.onSetComparisonBaseline(entry.id) })
        }
        HoldAction(label = "Hold to delete", confirmLabel = "Delete this saved recording", onConfirm = { actions.onDeleteArchived(entry.id) })
    }
}
