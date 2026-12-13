package com.azzahid.jezail.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.viewmodels.DiagnosticSessionViewModel
import compose.conveyance.ConveySystem
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyGate
import compose.conveyance.foundation.ConveyListItem
import compose.conveyance.foundation.ConveyOffer
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveyState
import compose.conveyance.foundation.conveyGateLocation

/** Native, local diagnostics using Convey controls and a single continuous recording offer. */
@Composable
fun DiagnosticSessionSection(model: DiagnosticSessionViewModel = viewModel()) {
    val apps by model.apps.collectAsState()
    val session by model.session.collectAsState()
    val message by model.message.collectAsState()
    val loading by model.loading.collectAsState()
    val exporting by model.exporting.collectAsState()
    val exported by model.exported.collectAsState()
    val exportFailed by model.exportFailed.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("") }
    val snapshot = session
    val active = snapshot?.stopped == false
    val awaitingExport = snapshot?.stopped == true && !exported
    val selectedApp = apps.firstOrNull { it.packageName == selected }
    val gate = ConveyGate("diagnostics.debugApp") { selectedApp != null }
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) model.export(uri) }
    LaunchedEffect(Unit) { model.refresh() }

    ConveySystem {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Process diagnostics")
            Text("Authorized debug builds · Process presence")

            if (!active && !awaitingExport) {
                ConveyField(
                    value = query,
                    onValueChange = { query = it },
                    label = "Debug app",
                    modifier = Modifier.fillMaxWidth().conveyGateLocation(gate)
                )
                val matches = apps.filter {
                    it.name.contains(query, ignoreCase = true) ||
                        it.packageName.contains(query, ignoreCase = true)
                }
                if (matches.isEmpty() && !loading) Text("No matching debug apps")
                matches.take(8).forEach { app ->
                    ConveyListItem(
                        title = { Text(app.name) },
                        subtitle = { Text(app.packageName) },
                        trailing = { Text(if (app.isRunning) "Observed" else "Not observed") },
                        state = if (selected == app.packageName) ConveyState.Selected else ConveyState.Rest,
                        onClick = { selected = app.packageName }
                    )
                }
                if (matches.size > 8) Text("${matches.size} matches · 8 shown")
                ConveyOffer(
                    purpose = "Refresh installed debug apps",
                    phase = if (loading) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                    state = if (loading) ConveyState.Yielding else ConveyState.Rest,
                    weight = ConveyWeight.Supporting,
                    onInvoke = model::refresh
                ) { phase ->
                    Text(if (phase == ConveyOfferPhase.Progress) "Refreshing" else "Refresh apps")
                }
            }

            val recordPhase = when {
                active -> ConveyOfferPhase.Progress
                awaitingExport -> ConveyOfferPhase.Success
                else -> ConveyOfferPhase.Invite
            }
            ConveyOffer(
                purpose = "Record process observations for the selected debug app",
                phase = recordPhase,
                weight = ConveyWeight.Heroic,
                state = if (active) ConveyState.Yielding else ConveyState.Rest,
                gate = if (!active && !awaitingExport) gate else null,
                modifier = Modifier.fillMaxWidth(),
                onInvoke = { selectedApp?.let { model.start(it.packageName) } },
                onInterrupt = model::stop
            ) { phase ->
                when (phase) {
                    ConveyOfferPhase.Progress -> Text("Stop ${snapshot?.packageName.orEmpty()} · ${snapshot?.samples?.size ?: 0} samples")
                    ConveyOfferPhase.Success -> Text("${snapshot?.packageName.orEmpty()} · ${snapshot?.samples?.size ?: 0} samples recorded")
                    else -> Text("Record ${selectedApp?.name ?: "debug app"}")
                }
            }

            snapshot?.let { recorded ->
                recorded.samples.takeLast(10).asReversed().forEach { sample ->
                    Text("${sample.elapsedMillis / 1000}s · ${sample.observation.name}")
                }
                if (recorded.stopped) {
                    ConveyOffer(
                        purpose = "Export recorded session as JSON",
                        phase = when {
                            exporting -> ConveyOfferPhase.Progress
                            exported -> ConveyOfferPhase.Success
                            exportFailed -> ConveyOfferPhase.Failure
                            else -> ConveyOfferPhase.Invite
                        },
                        state = if (exporting) ConveyState.Yielding else ConveyState.Rest,
                        weight = ConveyWeight.Primary,
                        onInvoke = { exporter.launch("diagnostic-${recorded.startedAtEpochMillis}.json") },
                        modifier = Modifier.fillMaxWidth()
                    ) { phase ->
                        Text(when (phase) {
                            ConveyOfferPhase.Progress -> "Exporting JSON"
                            ConveyOfferPhase.Success -> "JSON exported"
                            ConveyOfferPhase.Failure -> "Export failed · Retry"
                            else -> "Export JSON"
                        })
                    }
                }
            }
            if (message.isNotBlank()) Text(message)
        }
    }
}
