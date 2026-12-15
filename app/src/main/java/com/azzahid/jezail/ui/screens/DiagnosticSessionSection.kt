package com.azzahid.jezail.ui.screens

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.viewmodels.DiagnosticSessionViewModel
import com.azzahid.jezail.core.data.models.DiagnosticSymbolAnalysis
import com.azzahid.jezail.core.data.models.DiagnosticClockAlignment
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticProfileSource
import com.azzahid.jezail.core.data.models.ProfileBuildClaim
import com.azzahid.jezail.core.data.models.DiagnosticFlameGraph
import com.azzahid.jezail.core.data.models.FlameGraphText
import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.BuildEntryChangeKind
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyField
import compose.conveyance.foundation.ConveyGate
import compose.conveyance.foundation.ConveyListItem
import compose.conveyance.foundation.ConveyOffer
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveyOutcome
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
    val importing by model.importing.collectAsState()
    val importFailed by model.importFailed.collectAsState()
    val restoring by model.restoring.collectAsState()
    val restoreFailed by model.restoreFailed.collectAsState()
    val saving by model.saving.collectAsState()
    val checkpointFailed by model.checkpointFailed.collectAsState()
    val starting by model.starting.collectAsState()
    val serviceActive by model.serviceActive.collectAsState()
    val accessibilityConnected by model.accessibilityConnected.collectAsState()
    val archived by model.archived.collectAsState()
    val context = LocalContext.current
    var captureUi by rememberSaveable { mutableStateOf(false) }
    var captureLogcat by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("") }
    val snapshot = session
    val active = snapshot?.stopped == false
    val awaitingExport = snapshot?.stopped == true && !exported
    val selectedTarget = apps.firstOrNull { it.app.packageName == selected }
    val selectedApp = selectedTarget?.app
    val buildKind = selectedTarget?.buildKind
    val gate = ConveyGate("diagnostics.installedApp") { selectedApp != null && buildKind != null && !saving && !checkpointFailed && !starting && !serviceActive }
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) model.export(uri) }
    val traceImporter = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) model.importTrace(uri) }
    val foldedProfileImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        uri -> if (uri != null) model.importFoldedProfile(uri)
    }
    val apkImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        uri -> if (uri != null) model.importArtifact(uri)
    }
    val scenarioImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        uri -> if (uri != null) model.importScenario(uri)
    }
    val comparisonImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        uri -> if (uri != null) model.importComparison(uri)
    }
    val mappingImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        uri -> if (uri != null) model.importMapping(uri)
    }
    LaunchedEffect(Unit) { model.refresh() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Process diagnostics")
        Text("Installed apps · Process accounting and imported trace metadata")

        if (restoring) {
            Text("Recovering local session")
            return@Column
        }
        if (restoreFailed) {
            ConveyOffer(
                purpose = "Retry recovery without replacing the existing checkpoint",
                phase = ConveyOfferPhase.Failure,
                weight = ConveyWeight.Secondary,
                outcome = ConveyOutcome.StateChange("Read the existing checkpoint again"),
                onInvoke = model::restoreCheckpoint
            ) { Text("Local recovery failed · Retry") }
            return@Column
        }
        if (checkpointFailed) {
            ConveyOffer(
                purpose = "Retry saving the current local checkpoint",
                phase = if (saving) ConveyOfferPhase.Progress else ConveyOfferPhase.Failure,
                weight = ConveyWeight.Secondary,
                outcome = ConveyOutcome.StateChange("Save the latest local session"),
                onInvoke = model::retryCheckpoint
            ) { Text(if (saving) "Retrying checkpoint" else "Local save failed · Retry") }
        } else if (saving) {
            Text("Saving local checkpoint")
        } else if (snapshot != null) {
            Text("Local checkpoint saved")
        }

        if (!active && !awaitingExport && !starting && !serviceActive) {
            ConveyOffer(
                purpose = "Open Android accessibility settings for optional debug UI events",
                phase = ConveyOfferPhase.Invite,
                weight = ConveyWeight.Supporting,
                outcome = ConveyOutcome.ExternalAction("Open system accessibility settings"),
                onInvoke = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            ) { Text(if (accessibilityConnected) "Accessibility connected · Settings" else "Enable optional accessibility in Settings") }
            if (buildKind == DiagnosticBuildKind.DEBUGGABLE) ConveyOffer(
                purpose = "Choose UI event metadata for the next authorized debug session",
                phase = ConveyOfferPhase.Invite,
                weight = ConveyWeight.Secondary,
                outcome = ConveyOutcome.StateChange("Change next session's UI metadata selection"),
                onInvoke = { captureUi = !captureUi }
            ) {
                Text(if (captureUi) "UI events on · Debug builds only · Turn off" else
                    "UI events off · Opt in for an authorized debug build")
            }
            Text("Click, scroll and window timing only; no screen contents or text.")
            ConveyOffer(
                purpose = "Choose target log capture for the next session",
                phase = ConveyOfferPhase.Invite,
                weight = ConveyWeight.Secondary,
                outcome = ConveyOutcome.StateChange("Change next session's log capture selection"),
                onInvoke = { captureLogcat = !captureLogcat }
            ) {
                Text(if (captureLogcat) "Logcat on · Root · This app's own log text, redacted when saved · Turn off" else
                    "Logcat off · Opt in to record this app's log lines (root)")
            }
            if (archived.isNotEmpty()) {
                Text("Archived sessions · ${archived.size} kept (newest first); older ones are deleted automatically beyond the retention limit")
                archived.take(5).forEach { entry ->
                    val saved = remember(entry.savedAtEpochMillis) {
                        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(entry.savedAtEpochMillis))
                    }
                    ConveyOffer(
                        purpose = "Delete the archived session of ${entry.packageName} saved $saved",
                        phase = ConveyOfferPhase.Invite,
                        weight = ConveyWeight.Supporting,
                        outcome = ConveyOutcome.StateChange("Delete this archived session file and its index entry"),
                        onInvoke = { model.deleteArchived(entry.sessionId) }
                    ) { Text("${entry.packageName} · $saved · ${entry.sizeBytes / 1024} KiB · SHA-256 ${entry.sha256.take(12)} · Delete") }
                }
                if (archived.size > 5) Text("Showing the newest 5 of ${archived.size}")
                var retention by rememberSaveable { mutableStateOf(model.archiveRetention.toString()) }
                var retentionRejected by rememberSaveable { mutableStateOf(false) }
                ConveyField(
                    value = retention, onValueChange = { retention = it.take(3); retentionRejected = false },
                    label = "Archived sessions to keep (0 to 200)", modifier = Modifier.fillMaxWidth()
                )
                ConveyOffer(
                    purpose = "Set how many archived sessions are kept",
                    phase = ConveyOfferPhase.Invite,
                    weight = ConveyWeight.Supporting,
                    outcome = ConveyOutcome.StateChange("Keep only the newest sessions up to this number; older archived sessions are deleted now"),
                    onInvoke = { retentionRejected = !model.setArchiveRetention(retention) }
                ) { Text("Apply retention limit") }
                if (retentionRejected) Text("Enter a whole number from 0 to 200")
                var ageDays by rememberSaveable { mutableStateOf(model.archiveMaxAgeDays.toString()) }
                var ageRejected by rememberSaveable { mutableStateOf(false) }
                ConveyField(
                    value = ageDays, onValueChange = { ageDays = it.take(4); ageRejected = false },
                    label = "Delete archived sessions older than this many days (0 = never)", modifier = Modifier.fillMaxWidth()
                )
                ConveyOffer(
                    purpose = "Set the age limit for archived sessions",
                    phase = ConveyOfferPhase.Invite,
                    weight = ConveyWeight.Supporting,
                    outcome = ConveyOutcome.StateChange("Delete archived sessions older than this number of days now and whenever a session is archived"),
                    onInvoke = { ageRejected = !model.setArchiveMaxAgeDays(ageDays) }
                ) { Text("Apply age limit") }
                if (ageRejected) Text("Enter a whole number from 0 to 3650")
            }
            ConveyField(
                value = query,
                onValueChange = { query = it },
                label = "Installed app",
                modifier = Modifier.fillMaxWidth().conveyGateLocation(gate)
            )
            val matches = apps.filter {
                it.app.name.contains(query, ignoreCase = true) ||
                    it.app.packageName.contains(query, ignoreCase = true)
            }
            if (matches.isEmpty() && !loading) Text("No matching installed apps")
            matches.take(8).forEach { target ->
                val app = target.app
                ConveyListItem(
                    title = { Text(app.name) },
                    subtitle = { Text(app.packageName + " · " + buildLabel(target.buildKind)) },
                    trailing = { Text(if (app.isRunning) "Observed" else "Not observed") },
                    state = if (selected == app.packageName) ConveyState.Selected else ConveyState.Rest,
                    onClick = { selected = app.packageName; captureUi = false; captureLogcat = false }
                )
            }
            if (matches.size > 8) Text("${matches.size} matches · 8 shown")
            if (selectedTarget != null) {
                Text("Selected: " + buildLabel(buildKind))
                Text("Recording backend: process accounting")
                Text(when (buildKind) {
                    DiagnosticBuildKind.DEBUGGABLE -> "Optional UI events; cooperating debug trace import available."
                    DiagnosticBuildKind.PROFILEABLE_RELEASE -> "Shell profiling declared; external Simpleperf/Perfetto profile import available. Live capture not integrated."
                    DiagnosticBuildKind.ORDINARY_RELEASE -> "No shell profiling declared. Process observations and supplied artifacts available."
                    DiagnosticBuildKind.PROFILEABILITY_UNKNOWN -> "Shell profileability unknown on this Android version. Process observations available."
                    null -> "Target capabilities unavailable · Refresh apps"
                })
                Text("No automatic method injection or active invocation.")
            }
            ConveyOffer(
                purpose = "Refresh installed apps",
                phase = if (loading) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                state = if (loading) ConveyState.Yielding else ConveyState.Rest,
                weight = ConveyWeight.Supporting,
                onInvoke = model::refresh
            ) { phase ->
                Text(if (phase == ConveyOfferPhase.Progress) "Refreshing" else "Refresh apps")
            }
        }

        val recordPhase = when {
            active || starting -> ConveyOfferPhase.Progress
            awaitingExport -> ConveyOfferPhase.Success
            else -> ConveyOfferPhase.Invite
        }
        ConveyOffer(
            purpose = "Record process observations for the selected installed app",
            phase = recordPhase,
            weight = ConveyWeight.Heroic,
            outcome = ConveyOutcome.StateChange("Record a bounded local process session"),
            state = if (active || starting) ConveyState.Yielding else ConveyState.Rest,
            gate = if (!active && !awaitingExport && !starting) gate else null,
            modifier = Modifier.fillMaxWidth(),
            onInvoke = {
                selectedApp?.let {
                    model.start(it.packageName, captureUi && buildKind == DiagnosticBuildKind.DEBUGGABLE, captureLogcat)
                    captureUi = false
                    captureLogcat = false
                }
            },
            onInterrupt = model::stop
        ) { phase ->
            when (phase) {
                ConveyOfferPhase.Progress -> Text(if (starting) "Cancel recording startup" else "Stop ${snapshot?.packageName.orEmpty()} · ${snapshot?.samples?.size ?: 0} samples")
                ConveyOfferPhase.Success -> Text("${snapshot?.packageName.orEmpty()} · ${snapshot?.samples?.size ?: 0} samples recorded")
                else -> Text("Record ${selectedApp?.name ?: "installed app"}")
            }
        }

        snapshot?.let { recorded ->
            Text("Recorded target: " + buildLabel(recorded.targetBuildKind))
            Text("Observed backend: process accounting" + if (recorded.uiEvents != null) " and optional UI metadata" else "")
            if (recorded.interrupted) Text("Recovered interrupted session · recording stopped")
            recorded.uiEvents?.let { events ->
                Text("${events.size} UI events" + if (recorded.uiEventsTruncated) " · event limit reached" else "")
                events.takeLast(8).asReversed().forEach { event ->
                    Text("${event.elapsedMillis}ms · ${event.kind.name}")
                }
            }
            recorded.samples.takeLast(10).asReversed().forEach { sample ->
                Text("${sample.elapsedMillis / 1000}s · ${sample.observation.name} · query ${sample.queryDurationMillis}ms")
                sample.processChanges?.let { changes ->
                    if (changes.appeared.isNotEmpty()) Text("Observed new PIDs: ${changes.appeared.joinToString()}")
                    if (changes.disappeared.isNotEmpty()) Text("PIDs no longer observed: ${changes.disappeared.joinToString()}")
                }
            }
            recorded.samples.lastOrNull()?.processSnapshot?.let { latest ->
                Text("${latest.totalCount} processes observed")
                latest.processes.take(8).forEach { process ->
                    Text("PID ${process.pid} · ${process.name}")
                    Text("Virtual memory ${process.virtualMemoryKiB?.let { "$it KiB" } ?: "unavailable"} · " +
                        "Threads ${process.threadCount ?: "unavailable"} · CPU time ${process.cpuTime ?: "unavailable"}")
                }
                if (latest.totalCount > 8) Text("Showing up to 8 processes · export retains up to 64 per sample")
            }
            if (active) {
                var bookmarkLabel by rememberSaveable { mutableStateOf("") }
                ConveyField(
                    value = bookmarkLabel, onValueChange = { bookmarkLabel = it.take(80) },
                    label = "Bookmark label", modifier = Modifier.fillMaxWidth()
                )
                ConveyOffer(
                    purpose = "Bookmark this moment of the recording",
                    phase = ConveyOfferPhase.Invite,
                    weight = ConveyWeight.Supporting,
                    outcome = ConveyOutcome.StateChange("Add a labelled bookmark at the current time; the label is redacted when saved"),
                    onInvoke = { model.addBookmark(bookmarkLabel); bookmarkLabel = "" }
                ) { Text("Add bookmark (${recorded.bookmarks?.size ?: 0} of 32)") }
            }
            recorded.bookmarks?.takeLast(5)?.forEach { Text("Bookmark ${it.elapsedMillis / 1000}s · ${it.label}") }
            if (recorded.stopped) {
                if (!exported) {
                    ConveyOffer(
                        purpose = "Inspect a developer-supplied APK for the recorded package",
                        phase = if (importing) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                        weight = ConveyWeight.Secondary,
                        outcome = ConveyOutcome.StateChange("Attach baseline inventory; replacement clears its mapping and comparison"),
                        onInvoke = { apkImporter.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "application/zip")) }
                    ) { Text(if (importing) "Reading document" else if (recorded.staticArtifact == null) "Import authorized build APK" else "Replace baseline and clear mapping and comparison") }
                    ConveyOffer(
                        purpose = "Check this session against a developer-defined scenario",
                        phase = if (importing) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                        weight = ConveyWeight.Supporting,
                        outcome = ConveyOutcome.StateChange("Attach the scenario; the export reports which expectations passed"),
                        onInvoke = { scenarioImporter.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                    ) { Text(recorded.scenario?.let { "Scenario ${it.id} attached · Replace" } ?: "Attach scenario (JSON)") }
                    ConveyOffer(
                        purpose = "Analyze the installed base and split APKs of the recorded package",
                        phase = if (importing) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                        weight = ConveyWeight.Secondary,
                        outcome = ConveyOutcome.StateChange("Copy the installed APKs read-only through root and attach a per-artifact inventory"),
                        onInvoke = model::importInstalledApkSet
                    ) { Text(if (importing) "Reading APKs" else if (recorded.staticArtifactSet == null) "Analyze installed APK set (root)" else "Re-analyze installed APK set") }
                    if (recorded.staticArtifact?.buildFingerprint != null && !importing && !exporting) {
                        ConveyOffer(
                            purpose = "Compare a separately built authorized candidate with the baseline",
                            phase = ConveyOfferPhase.Invite,
                            weight = ConveyWeight.Secondary,
                            outcome = ConveyOutcome.StateChange("Attach read-only candidate fingerprints"),
                            onInvoke = { comparisonImporter.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "application/zip")) }
                        ) { Text(if (recorded.comparisonCandidate == null) "Compare candidate APK" else "Replace comparison candidate") }
                        if (recorded.comparisonCandidate != null) ConveyOffer(
                            purpose = "Remove candidate evidence only",
                            phase = ConveyOfferPhase.Invite,
                            weight = ConveyWeight.Supporting,
                            outcome = ConveyOutcome.StateChange("Keep baseline; remove candidate comparison"),
                            onInvoke = model::clearComparison
                        ) { Text("Clear comparison") }
                    }
                    if (recorded.staticArtifact != null) {
                        ConveyOffer(
                            purpose = "Import R8 or ProGuard mapping from this build",
                            phase = if (importing) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite,
                            weight = ConveyWeight.Secondary,
                            outcome = ConveyOutcome.StateChange("Attach supplied name candidates"),
                            onInvoke = { mappingImporter.launch(arrayOf("text/plain", "application/octet-stream")) }
                        ) { Text(if (importing) "Reading document" else "Import build mapping") }
                    }
                    if (!importing && !exporting) ConveyOffer(
                        purpose = "Attach an authorized, sanitized Simpleperf folded or Perfetto SQL profile",
                        phase = ConveyOfferPhase.Invite,
                        weight = ConveyWeight.Secondary,
                        outcome = ConveyOutcome.StateChange("Import external aggregate profile; package and build association unverified"),
                        onInvoke = { foldedProfileImporter.launch(arrayOf("text/plain", "text/csv", "application/octet-stream")) }
                    ) { Text(if (recorded.foldedProfile == null) "Import CPU profile" else "Replace CPU profile") }
                    if (importFailed) Text("Document rejected · Existing evidence retained")
                    ConveyOffer(
                        purpose = "Import a trace from the cooperating application",
                        phase = when {
                            importing -> ConveyOfferPhase.Progress
                            recorded.traceReport != null -> ConveyOfferPhase.Success
                            importFailed -> ConveyOfferPhase.Failure
                            else -> ConveyOfferPhase.Invite
                        },
                        state = if (importing) ConveyState.Yielding else ConveyState.Rest,
                        weight = ConveyWeight.Secondary,
                        outcome = ConveyOutcome.StateChange("Attach a metadata-only trace to this session"),
                        onInvoke = { traceImporter.launch(arrayOf("application/json", "text/plain")) },
                        modifier = Modifier.fillMaxWidth()
                    ) { phase ->
                        Text(when (phase) {
                            ConveyOfferPhase.Progress -> "Reading trace"
                            ConveyOfferPhase.Success -> "${recorded.traceReport?.events?.size ?: 0} supplied trace events"
                            ConveyOfferPhase.Failure -> "Document rejected · Retry trace import"
                            else -> "Import cooperating app trace"
                        })
                    }
                }
                recorded.staticArtifactSet?.let { set ->
                    Text("Installed APK set · ${set.entries.size} APKs · identity unverified")
                    Text("Set SHA-256: " + set.combinedSha256)
                    set.entries.take(8).forEach {
                        Text("${it.role.name.lowercase()} ${it.name}: ${it.inventory.dexFiles.size} DEX · ${it.inventory.nativeLibraries.size} native libraries · ${it.inventory.symbols.size} symbols")
                    }
                    if (set.entries.size > 8) Text("Showing 8 of ${set.entries.size} APKs · export retains all")
                }
                recorded.staticArtifact?.let { artifact ->
                    var staticQuery by rememberSaveable(artifact.sha256) { mutableStateOf("") }
                    Text("Static build inventory · Package matches; build identity unverified")
                    Text("SHA-256: " + artifact.sha256)
                    val baseline = artifact.buildFingerprint
                    val candidate = recorded.comparisonCandidate
                    if (baseline == null) Text("Reimport the baseline APK to enable build comparison")
                    baseline?.security?.let { security ->
                        Text("Manifest security declarations")
                        Text("Target SDK: ${security.targetSdk} · Debuggable: ${security.debuggable}")
                        Text("Shell profileable: ${security.profileableByShell ?: "Unknown"}")
                        Text("Backup flag: ${security.allowBackup} · Cleartext flag: ${security.usesCleartextTraffic}")
                        Text("Exported declarations: ${security.exportedActivities} activities · ${security.exportedServices} services · ${security.exportedReceivers} receivers · ${security.exportedProviders} providers")
                        Text("Requested permissions: ${security.requestedPermissions?.size ?: "Unknown"}")
                        security.requestedPermissions?.take(8)?.forEach { Text(it) }
                        security.currentSignerSha256?.forEach { Text("Current signer SHA-256: $it") }
                        if (security.currentSignerSha256 == null) Text("Signer fingerprints unavailable")
                        SignatureVerificationSummary("Baseline", security.signatureVerification)
                    }
                    if (baseline != null && candidate != null) {
                        val comparison = remember(baseline, candidate) { BuildComparison.compare(baseline, candidate) }
                        Text("Build comparison · Read only")
                        Text("Candidate SHA-256: " + comparison.candidateSha256)
                        Text(if (comparison.identicalArchives) "Archive fingerprints match" else "Archive fingerprints differ")
                        Text("Manifest, DEX and native-library contents; certificate fingerprints and signature verification are separate.")
                        val security = comparison.securityChanges
                        if (security == null) Text("Security comparison unavailable · Reimport both builds")
                        else {
                            Text("Manifest declaration differences")
                            SignatureVerificationSummary("Candidate", security.candidateSignatureVerification)
                            security.properties.forEach { Text("${it.property}: ${it.baseline} → ${it.candidate}") }
                            Text(when (security.signerFingerprintsMatch) {
                                true -> "Current signer fingerprints match"
                                false -> "Current signer fingerprints differ"
                                null -> "Signer comparison unavailable"
                            })
                            if (security.permissionsAdded == null || security.permissionsRemoved == null) {
                                Text("Permission comparison unavailable")
                            } else {
                                Text("${security.permissionsAdded.size} requested permissions added · ${security.permissionsRemoved.size} removed")
                                security.permissionsAdded.take(8).forEach { Text("Added: $it") }
                                security.permissionsRemoved.take(8).forEach { Text("Removed: $it") }
                            }
                        }
                        if (!comparison.entryListsComplete) Text("Entry lists incomplete")
                        val counts = comparison.entries.groupingBy { it.kind }.eachCount()
                        BuildEntryChangeKind.entries.forEach { kind ->
                            Text("${kind.name}: ${counts[kind] ?: 0}")
                        }
                        val changed = comparison.entries.filter { it.kind != BuildEntryChangeKind.UNCHANGED }
                        changed.take(12).forEach { entry ->
                            Text("${entry.kind.name} · ${entry.path}")
                        }
                        if (changed.size > 12) Text("Additional differences in JSON export")
                    }
                    Text("${artifact.dexFiles.size} DEX files · ${artifact.nativeLibraries.size} native libraries · ${artifact.symbols.size} names")
                    if (artifact.truncated) Text("Inventory incomplete · ${artifact.skippedEntries.size} skipped entries")
                    recorded.staticMapping?.let { mapping ->
                        Text("Supplied mapping · ${mapping.candidates.size} candidates · Build association unverified")
                        if (mapping.truncated) Text("Mapping truncated")
                    }
                    ConveyField(
                        value = staticQuery, onValueChange = { staticQuery = it },
                        label = "Filter static symbols", modifier = Modifier.fillMaxWidth()
                    )
                    val names = artifact.symbols.filter {
                        it.name.contains(staticQuery, ignoreCase = true) || it.container.contains(staticQuery, ignoreCase = true)
                    }
                    names.take(12).forEach { symbol ->
                        Text("${symbol.kind} · ${symbol.name}")
                        Text(symbol.container)
                        if (symbol.kind == "DEX_METHOD_REFERENCE") {
                            val originals = recorded.staticMapping?.originals(symbol.name).orEmpty()
                            originals.take(4).forEach { Text("Supplied candidate: $it") }
                            if (originals.size > 1) Text("Ambiguous name · ${originals.size} candidates")
                        }
                    }
                    if (names.size > 12) Text("${names.size} matches · 12 shown")
                    if (artifact.nativeLibraries.isNotEmpty()) {
                        var library by rememberSaveable(artifact.sha256) { mutableStateOf("") }
                        var address by rememberSaveable(artifact.sha256) { mutableStateOf("") }
                        Text("Offline native address lookup · ELF virtual address, not runtime PC")
                        ConveyField(
                            value = library, onValueChange = { library = it },
                            label = "Exact library entry", modifier = Modifier.fillMaxWidth()
                        )
                        artifact.nativeLibraries.filter { it.contains(library, ignoreCase = true) }
                            .take(6).forEach { entry ->
                                ConveyListItem(
                                    title = { Text(entry) },
                                    state = if (entry == library) ConveyState.Selected else ConveyState.Rest,
                                    onClick = { library = entry }
                                )
                            }
                        ConveyField(
                            value = address, onValueChange = { address = it },
                            label = "ELF address (hex)", modifier = Modifier.fillMaxWidth()
                        )
                        val parsed = address.trim().removePrefix("0x").removePrefix("0X")
                            .takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }
                            ?.toLongOrNull(16)
                        when {
                            library !in artifact.nativeLibraries -> Text("Choose the exact ABI/library entry")
                            address.isBlank() -> Text("Enter an address from the supplied build")
                            parsed == null -> Text("Invalid hexadecimal address")
                            else -> {
                                val candidates = remember(artifact, library, parsed) { artifact.resolveNative(library, parsed) }
                                if (candidates.isEmpty()) Text("No retained symbol covers this address")
                                else Text("${candidates.size} retained candidate ranges" +
                                    if (candidates.size > 1) " · Ambiguous" else "")
                                candidates.take(8).forEach { symbol ->
                                    Text(symbol.name + " + 0x" + (parsed - symbol.virtualAddress!!).toString(16))
                                }
                                if (candidates.size > 8) Text("More candidates in static inventory export")
                                if (artifact.truncated) Text("Inventory incomplete; additional candidates may exist")
                            }
                        }
                    }
                }
                recorded.foldedProfile?.let { profile ->
                    var profileQuery by rememberSaveable(profile.sha256) { mutableStateOf("") }
                    val hotspots = remember(profile) { profile.hotspots() }
                    var showFlame by rememberSaveable(profile.sha256) { mutableStateOf(false) }
                    val perfetto = profile.source == DiagnosticProfileSource.PERFETTO_SAMPLE_COUNTS
                    Text((if (perfetto) "Perfetto SQL sample profile" else "Simpleperf folded profile") +
                        " · Package/build association unverified")
                    Text("SHA-256: " + profile.sha256)
                    var claimedBuild by rememberSaveable(profile.sha256) { mutableStateOf(profile.claimedBuildSha256.orEmpty()) }
                    ProfileBuildClaim.check(recorded)?.let { check ->
                        Text("Claimed build: " + (check.claimedSha256 ?: "none") + " · " + check.status.name.lowercase().replace('_', ' '))
                        Text(check.note)
                    }
                    if (!exported) {
                        ConveyField(
                            value = claimedBuild, onValueChange = { claimedBuild = it.take(64) },
                            label = "Build SHA-256 this profile came from (optional)", modifier = Modifier.fillMaxWidth()
                        )
                        ConveyOffer(
                            purpose = "Record which build this profile was captured from",
                            phase = ConveyOfferPhase.Invite,
                            weight = ConveyWeight.Supporting,
                            outcome = ConveyOutcome.StateChange("Store your claim and compare it with the baseline artifact digest; nothing verifies it"),
                            onInvoke = { model.claimProfileBuild(claimedBuild) }
                        ) { Text("Save build claim") }
                    }
                    Text("${profile.stacks.size} distinct stacks · " +
                        (if (perfetto) "Supplied sample count " else "Total event weight ") + profile.totalWeight)
                    Text(if (perfetto) "Sample counts, not call counts, elapsed time or CPU percentage."
                        else "Weights have unspecified units; not call counts, elapsed time or CPU percentage.")
                    ConveyField(
                        value = profileQuery, onValueChange = { profileQuery = it },
                        label = "Filter profile labels", modifier = Modifier.fillMaxWidth()
                    )
                    val matches = hotspots.filter { it.label.contains(profileQuery, ignoreCase = true) }
                    matches.take(12).forEach { row ->
                        Text(row.label)
                        Text("Inclusive ${row.inclusiveWeight} · Self ${row.selfWeight}")
                    }
                    if (matches.size > 12) Text("${matches.size} labels · Refine filter or export JSON")
                    val stacks = profile.stacks.filter { stack ->
                        stack.frames.any { it.contains(profileQuery, ignoreCase = true) }
                    }.sortedByDescending { it.weight }
                    ConveyOffer(
                        purpose = if (showFlame) "Hide the flame-graph outline" else "Show the flame-graph outline of the imported profile",
                        phase = ConveyOfferPhase.Invite,
                        weight = ConveyWeight.Supporting,
                        outcome = ConveyOutcome.StateChange("Show or hide a text outline of the heaviest frames; weights are the import's units, not time"),
                        onInvoke = { showFlame = !showFlame }
                    ) { Text(if (showFlame) "Hide flame-graph outline" else "Show flame-graph outline") }
                    if (showFlame) {
                        val outline = remember(profile) { FlameGraphText.lines(DiagnosticFlameGraph.build(profile)) }
                        outline.forEach { Text(it) }
                    }
                    Text("Heaviest matching stacks · Root to leaf")
                    stacks.take(4).forEach { stack ->
                        Text("Weight ${stack.weight}")
                        Text(stack.frames.joinToString(" → "))
                    }
                    if (stacks.size > 4) Text("Additional stacks in JSON export")
                }
                recorded.traceReport?.let { report ->
                    Text("Supplied trace · Not independently verified")
                    val analysis = remember(recorded) { DiagnosticSymbolAnalysis.analyze(recorded) }
                    analysis?.let { evidence ->
                        var symbolQuery by rememberSaveable(recorded.startedAtEpochMillis) { mutableStateOf("") }
                        Text("Symbol analysis · ${evidence.sites.size} sites · ${evidence.suppliedEdges.size} reported edges")
                        Text("${evidence.behaviorGroups.size} behavior groups · Candidate roles, not recovered names")
                        Text(if (evidence.clockAlignment == DiagnosticClockAlignment.CONSISTENT_CLAIM)
                            "${evidence.uiAssociations.size} temporal UI associations · Clock claim consistent"
                        else "UI correlation unavailable · No compatible clock claim")
                        ConveyField(
                            value = symbolQuery,
                            onValueChange = { symbolQuery = it },
                            label = "Filter sites, symbols or candidate roles",
                            modifier = Modifier.fillMaxWidth()
                        )
                        val matches = evidence.sites.filter { profile ->
                            "${profile.site.category} ${profile.site.siteId} ${profile.suppliedSymbol.orEmpty()} ${profile.suggestedRole}"
                                .contains(symbolQuery, ignoreCase = true)
                        }
                        matches.take(12).forEach { profile ->
                            Text("${profile.site.category} · site ${profile.site.siteId}" +
                                (profile.suppliedSymbol?.let { " · supplied: $it" } ?: ""))
                            Text("${profile.suggestedRole} · ${profile.occurrences} events · ${profile.failures} reported failures")
                            profile.suppliedSymbol?.let { name ->
                                val exact = recorded.staticArtifact?.symbols.orEmpty().filter {
                                    it.name == name && when (profile.site.category.name) {
                                        "JAVA_KOTLIN" -> it.kind == "DEX_METHOD_REFERENCE"
                                        "NATIVE", "FLUTTER" -> it.kind == "ELF_DEFINED_FUNCTION"
                                        else -> false
                                    }
                                }
                                if (exact.isNotEmpty()) Text("Static name matches: ${exact.size} · Not verified identity")
                                if (profile.site.category.name == "JAVA_KOTLIN") {
                                    val originals = recorded.staticMapping?.originals(name).orEmpty()
                                    originals.take(4).forEach { Text("Supplied original candidate: $it") }
                                    if (originals.size > 1) Text("Ambiguous mapping · ${originals.size} candidates")
                                }
                            }
                            profile.lowerMedianNanos?.let {
                                Text("Lower median ${it}ns · ${profile.measuredDurations} timed events")
                            }
                            if (profile.precedingUiEvents > 0) Text("${profile.precedingUiEvents} events near a preceding UI event")
                            if (profile.entryStackCount + profile.exceptionStackCount + profile.sampleStackCount > 0) {
                                Text("${profile.entryStackCount} entry stacks · ${profile.exceptionStackCount} exception stacks · ${profile.sampleStackCount} sampled stacks")
                            }
                            val outgoing = evidence.suppliedEdges.filter { it.parent == profile.site }
                            outgoing.take(4).forEach { edge ->
                                Text("Reported child: ${edge.child.category} #${edge.child.siteId} × ${edge.occurrences}")
                            }
                            if (outgoing.size > 4) Text("More reported edges in JSON export")
                        }
                        if (matches.size > 12) Text("${matches.size} matches · 12 shown")
                    }
                    val stacked = remember(report) {
                        report.events.withIndex().filter { it.value.entryStack != null || it.value.exceptionStack != null || it.value.sampleStack != null }
                    }
                    if (stacked.isNotEmpty()) {
                        var stackQuery by rememberSaveable(recorded.startedAtEpochMillis) { mutableStateOf("") }
                        var selectedStackIndex by rememberSaveable(recorded.startedAtEpochMillis) { mutableStateOf(-1) }
                        Text("Supplied stack traces · ${stacked.size} events")
                        val nativeMatches = remember(analysis) {
                            analysis?.nativeStackMatches.orEmpty().associateBy { it.location }
                        }
                        if (nativeMatches.isNotEmpty()) {
                            Text("Native and Flutter AOT locations · Supplied ELF addresses, not live PCs")
                            Text("APK fingerprint claim: " + report.artifactSha256.orEmpty())
                        }
                        ConveyField(
                            value = stackQuery,
                            onValueChange = { stackQuery = it },
                            label = "Find stack by event, site or frame",
                            modifier = Modifier.fillMaxWidth()
                        )
                        val stackMatches = remember(stacked, stackQuery, nativeMatches, recorded.staticArtifact) {
                            stacked.filter { (index, event) ->
                                "#$index site ${event.siteId} ${event.category} ${event.outcome}"
                                    .contains(stackQuery, ignoreCase = true) ||
                                    listOfNotNull(event.entryStack, event.exceptionStack, event.sampleStack).any { stack ->
                                        stack.frames.any { frame ->
                                            frame.symbol?.contains(stackQuery, ignoreCase = true) == true ||
                                                frame.nativeLocation?.let { location ->
                                                    location.library.contains(stackQuery, ignoreCase = true) ||
                                                        ("0x" + location.elfVirtualAddress.toString(16)).contains(stackQuery, ignoreCase = true) ||
                                                        nativeMatches[location]?.candidates.orEmpty().any { candidate ->
                                                            recorded.staticArtifact?.symbols?.getOrNull(candidate.symbolIndex)
                                                                ?.name?.contains(stackQuery, ignoreCase = true) == true
                                                        }
                                                } == true
                                        }
                                    }
                            }
                        }
                        val displayed = stackMatches.firstOrNull { it.index == selectedStackIndex }
                            ?: stackMatches.firstOrNull()
                        stackMatches.take(12).forEach { (index, event) ->
                            ConveyListItem(
                                title = { Text("Event #$index · ${event.category} · site ${event.siteId}") },
                                subtitle = { Text("${event.elapsedNanos / 1_000_000}ms · ${event.outcome ?: "Unknown"}") },
                                state = if (displayed?.index == index) ConveyState.Selected else ConveyState.Rest,
                                onClick = { selectedStackIndex = index }
                            )
                        }
                        if (stackMatches.size > 12) Text("${stackMatches.size} matches · Refine filter to see more")
                        if (displayed == null) Text("No matching stack traces")
                        displayed?.value?.let { event ->
                            listOf("Method entry" to event.entryStack, "Exception" to event.exceptionStack, "Profiler sample" to event.sampleStack).forEach { (label, stack) ->
                                if (stack != null) {
                                    Text("$label · ${stack.frames.size} retained frames · Innermost first")
                                    stack.frames.forEachIndexed { index, frame ->
                                        val location = frame.nativeLocation
                                        if (location == null) {
                                            Text("#$index " + frame.symbol.orEmpty() + (frame.lineNumber?.let { ":$it" } ?: ""))
                                        } else {
                                            Text("#$index ${frame.kind} · ${location.library} + ELF VA 0x" + location.elfVirtualAddress.toString(16))
                                            nativeMatches[location]?.let { match ->
                                                Text(match.status.name.replace('_', ' ') + " · ${match.candidateCount} retained candidates")
                                                match.candidates.take(4).forEach { candidate ->
                                                    recorded.staticArtifact?.symbols?.getOrNull(candidate.symbolIndex)?.let { symbol ->
                                                        Text(symbol.name + " + 0x" + candidate.offset.toString(16))
                                                    }
                                                }
                                                if (match.candidateCount > 4) Text("Additional candidates in export (up to 8 retained)")
                                                if (match.inventoryIncomplete == true) Text("Static inventory incomplete")
                                            }
                                        }
                                    }
                                    if (stack.truncated) Text("Stack truncated · Remaining frames unknown")
                                }
                            }
                        }
                    }
                    report.events.groupingBy { it.category }.eachCount().forEach { (category, count) ->
                        Text("${category.name} · $count events")
                    }
                    report.events.takeLast(10).asReversed().forEach { event ->
                        Text("${event.elapsedNanos / 1_000_000}ms · ${event.category.name} · site ${event.siteId}" +
                            (event.durationNanos?.let { " · ${it / 1_000_000}ms duration" } ?: ""))
                    }
                }
                ConveyOffer(
                    purpose = "Export recorded session as JSON",
                    phase = when {
                        exporting || importing -> ConveyOfferPhase.Progress
                        exported -> ConveyOfferPhase.Success
                        exportFailed -> ConveyOfferPhase.Failure
                        else -> ConveyOfferPhase.Invite
                    },
                    state = if (exporting || importing) ConveyState.Yielding else ConveyState.Rest,
                    weight = ConveyWeight.Primary,
                    outcome = ConveyOutcome.ExternalAction("Write the recorded session to a user-selected document"),
                    onInvoke = { exporter.launch("diagnostic-${recorded.startedAtEpochMillis}.json") },
                    modifier = Modifier.fillMaxWidth()
                ) { phase ->
                    Text(when (phase) {
                        ConveyOfferPhase.Progress -> if (importing) "Waiting for document" else "Exporting JSON"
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

/** Display a declared build capability independently of the recorder's implemented backend. */
private fun buildLabel(kind: DiagnosticBuildKind?): String = when (kind) {
    DiagnosticBuildKind.DEBUGGABLE -> "Debuggable"
    DiagnosticBuildKind.PROFILEABLE_RELEASE -> "Profileable release"
    DiagnosticBuildKind.ORDINARY_RELEASE -> "Ordinary release"
    DiagnosticBuildKind.PROFILEABILITY_UNKNOWN -> "Profileability unknown"
    null -> "Build capability unavailable"
}

/** Display the exact platform scope and verified schemes without implying trust or installability. */
@Composable
private fun SignatureVerificationSummary(label: String, verification: com.azzahid.jezail.core.data.models.ApkSignatureVerification?) {
    if (verification == null) {
        Text(label + " signature check not recorded · Reimport APK")
        return
    }
    Text(label + " signature check (API " + verification.checkedApi + "): " + verification.status.name)
    if (verification.verifiedSchemes.isNotEmpty()) Text("Verified schemes: " + verification.verifiedSchemes.joinToString())
    verification.errorCount?.let { Text("Verifier errors: $it") }
    verification.verifiedSignerSha256?.forEach { Text("Verified signer SHA-256: $it") }
    Text("Not a trust or installation compatibility decision.")
}
