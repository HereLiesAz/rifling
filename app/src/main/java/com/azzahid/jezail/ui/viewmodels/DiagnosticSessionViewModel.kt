package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.services.DiagnosticRecorder
import com.azzahid.jezail.core.services.ImportKind
import com.azzahid.jezail.ui.app.RecordInputs
import com.azzahid.jezail.ui.app.RecordUiMapper
import com.azzahid.jezail.ui.app.record.EditPlan
import com.azzahid.jezail.ui.app.record.ExportPlan
import com.azzahid.jezail.ui.app.record.ImportPlan
import com.azzahid.jezail.ui.app.record.RecordCommands
import com.azzahid.jezail.ui.app.record.RecordEdits
import com.azzahid.jezail.ui.app.record.RecordEvidence
import com.azzahid.jezail.ui.app.record.RecordNotice
import com.azzahid.jezail.ui.app.record.StartPlan
import com.azzahid.jezail.ui.app.record.TogglePlan
import com.azzahid.jezail.ui.model.RecordUiState
import com.azzahid.jezail.ui.model.UiMessage
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import com.azzahid.jezail.ui.model.InjectorUi
import com.azzahid.jezail.features.managers.FridaInjectManager
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Activity facade over the recorder. Recording and recovery state live in the recorder and survive Activity recreation; what the user
 * has chosen for the next recording (the app and the two opt-ins) is kept here, and in the saved state so it also survives the
 * process being recreated. [uiState] and [notice] are what the Record screen draws; the rest of the members are the original
 * pass-throughs, kept so the screen they served still compiles.
 */
class DiagnosticSessionViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val recorder = DiagnosticRecorder.get(application)
    val apps = recorder.apps
    val session = recorder.session
    val message = recorder.message
    val loading = recorder.loading
    val exporting = recorder.exporting
    val exported = recorder.exported
    val exportFailed = recorder.exportFailed
    val importing = recorder.importing
    val importFailed = recorder.importFailed
    val restoring = recorder.restoring
    val restoreFailed = recorder.restoreFailed
    val saving = recorder.saving
    val checkpointFailed = recorder.checkpointFailed
    val starting = recorder.starting
    val serviceActive = recorder.serviceActive
    val accessibilityConnected = recorder.accessibilityConnected

    val archived = recorder.archived

    // ---- What the user has chosen ---------------------------------------------------------------------------------------------

    /** The chosen app. Kept while the list is empty and applied once the app appears in it. */
    val selectedPackage: StateFlow<String?> = saved.getStateFlow<String?>(KEY_SELECTED, null)
    /** Logcat for the next recording. Independent of which app is chosen. */
    val captureLogcat: StateFlow<Boolean> = saved.getStateFlow(KEY_LOGCAT, false)
    /** UI events for the next recording. Independent of which app is chosen; it only applies to a debuggable one. */
    val captureUi: StateFlow<Boolean> = saved.getStateFlow(KEY_UI, false)
    /** Call capture (Frida, on the device) for the next recording. Like the other opt-ins it applies to one recording. */
    val captureCalls: StateFlow<Boolean> = saved.getStateFlow(KEY_CALLS, false)
    /** Live Simpleperf CPU profiling for the next recording; explicit opt-in, off by default. */
    val captureSimpleperf: StateFlow<Boolean> = saved.getStateFlow(KEY_SIMPLEPERF, false)
    /** What to trace: Java classes or class!method, comma separated. Kept between recordings. */
    val callTargets: StateFlow<String> = saved.getStateFlow(KEY_CALL_TARGETS, "")
    val callNetwork: StateFlow<Boolean> = saved.getStateFlow(KEY_CALL_NETWORK, true)
    private val injector = MutableStateFlow(InjectorUi.Unknown)
    /** The injector install's step and fraction while it runs. */
    private val injectorTask = MutableStateFlow<Pair<String, Float>?>(null)
    private val dismissedKey: StateFlow<String?> = saved.getStateFlow<String?>(KEY_DISMISSED, null)
    private val exportedName = MutableStateFlow<String?>(null)
    /** Bumped to make the screen read root again (it is not a flow: the shell is cached by libsu). */
    private val rootCheck = MutableStateFlow(0)

    /** The refusal of the last tap, until the next action or the next recorder message replaces it. */
    private val local = MutableStateFlow<RecordNotice?>(null)

    init {
        // A message from the recorder is newer than a refusal the screen made itself, so it takes its place.
        viewModelScope.launch { recorder.message.collect { if (it.isNotBlank()) local.value = null } }
    }

    // ---- What the screen draws ------------------------------------------------------------------------------------------------

    private data class Busy(val restoring: Boolean, val restoreFailed: Boolean, val starting: Boolean, val serviceActive: Boolean, val saving: Boolean)
    private data class ExportState(val checkpointFailed: Boolean, val exporting: Boolean, val exported: Boolean, val failed: Boolean, val error: String?)
    private data class ImportState(
        val importing: Boolean,
        val kind: ImportKind?,
        val failure: com.azzahid.jezail.core.services.ImportFailure?,
        val accessibility: Boolean,
    )
    private data class Content(
        val apps: List<com.azzahid.jezail.core.data.models.DiagnosticTarget>,
        val loading: Boolean,
        val session: com.azzahid.jezail.core.data.models.DiagnosticSession?,
        val archived: List<com.azzahid.jezail.core.data.ArchiveEntry>,
        val message: String,
        val comparisonBaseline: String? = null,
    )
    private data class Choices(
        val selected: String?, val logcat: Boolean, val ui: Boolean, val dismissed: String?, val exportedName: String?,
        val calls: Boolean = false, val simpleperf: Boolean = false, val callTargets: String = "", val callNetwork: Boolean = true, val injector: InjectorUi = InjectorUi.Unknown,
        val injectorTask: Pair<String, Float>? = null,
    )
    private data class CallChoices(
        val on: Boolean, val simpleperf: Boolean, val targets: String, val network: Boolean, val injector: InjectorUi, val task: Pair<String, Float>?,
    )

    private val inputs: Flow<RecordInputs> = combine(
        combine(recorder.restoring, recorder.restoreFailed, recorder.starting, recorder.serviceActive, recorder.saving) { a, b, c, d, e -> Busy(a, b, c, d, e) },
        combine(recorder.checkpointFailed, recorder.exporting, recorder.exported, recorder.exportFailed, recorder.exportError) { a, b, c, d, e -> ExportState(a, b, c, d, e) },
        combine(recorder.importing, recorder.importKind, recorder.importFailure, recorder.accessibilityConnected, rootCheck) { a, b, c, d, _ -> ImportState(a, b, c, d) },
        combine(
            combine(recorder.apps, recorder.loading, recorder.session, recorder.archived, recorder.message) { a, b, c, d, e -> Content(a, b, c, d, e) },
            recorder.comparisonBaseline,
        ) { content, baseline -> content.copy(comparisonBaseline = baseline) },
        combine(
            combine(selectedPackage, captureLogcat, captureUi, dismissedKey, exportedName) { a, b, c, d, e -> Choices(a, b, c, d, e) },
            combine(
                combine(captureCalls, captureSimpleperf, callTargets) { calls, simpleperf, targets -> Triple(calls, simpleperf, targets) },
                combine(callNetwork, injector, injectorTask) { network, injectorState, task -> Triple(network, injectorState, task) },
            ) { capture, options ->
                CallChoices(capture.first, capture.second, capture.third, options.first, options.second, options.third)
            },
        ) { base, calls ->
            base.copy(calls = calls.on, simpleperf = calls.simpleperf, callTargets = calls.targets, callNetwork = calls.network, injector = calls.injector, injectorTask = calls.task)
        },
    ) { busy, ex, im, content, choices ->
        RecordInputs(
            apps = content.apps,
            appsLoading = content.loading,
            session = content.session,
            restoring = busy.restoring,
            restoreFailed = busy.restoreFailed,
            starting = busy.starting,
            serviceActive = busy.serviceActive,
            saving = busy.saving,
            checkpointFailed = ex.checkpointFailed,
            exporting = ex.exporting,
            exported = ex.exported,
            exportFailed = ex.failed,
            exportError = ex.error,
            importing = im.importing,
            importKind = im.kind,
            importFailure = im.failure,
            accessibilityConnected = im.accessibility,
            rootGranted = rootNow(),
            selectedPackage = choices.selected,
            captureLogcat = choices.logcat,
            captureUi = choices.ui,
            captureCalls = choices.calls,
            captureSimpleperf = choices.simpleperf,
            callTargets = choices.callTargets,
            callNetwork = choices.callNetwork,
            injector = choices.injector,
            injectorStage = choices.injectorTask?.first,
            injectorProgress = choices.injectorTask?.second,
            archived = content.archived,
            message = content.message,
            comparisonBaseline = content.comparisonBaseline,
            dismissedKey = choices.dismissed,
            exportedName = choices.exportedName,
        )
    }

    /** Evidence blocks for a stopped recording, rebuilt only when the recording changes, off the main thread. */
    private val evidence = recorder.session
        .map { s -> if (s != null && s.stopped) RecordEvidence.sections(s) else emptyList() }
        .flowOn(Dispatchers.Default)

    /** What the Record screen shows. */
    val uiState: StateFlow<RecordUiState> = combine(inputs, evidence) { i, e -> RecordUiMapper.map(i, e) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecordUiMapper.map(RecordInputs(), emptyList()))

    /** The message for the notice slot, or null. */
    val notice: StateFlow<RecordNotice?> = combine(inputs, local) { i, l -> RecordUiMapper.notice(i, l) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The state as it is this instant, for deciding what a tap does. */
    private fun snapshot() = RecordInputs(
        apps = recorder.apps.value,
        appsLoading = recorder.loading.value,
        session = recorder.session.value,
        restoring = recorder.restoring.value,
        restoreFailed = recorder.restoreFailed.value,
        starting = recorder.starting.value,
        serviceActive = recorder.serviceActive.value,
        saving = recorder.saving.value,
        checkpointFailed = recorder.checkpointFailed.value,
        exporting = recorder.exporting.value,
        exported = recorder.exported.value,
        importing = recorder.importing.value,
        importKind = recorder.importKind.value,
        importFailure = recorder.importFailure.value,
        accessibilityConnected = recorder.accessibilityConnected.value,
        rootGranted = rootNow(),
        selectedPackage = selectedPackage.value,
        captureLogcat = captureLogcat.value,
        captureUi = captureUi.value,
        captureCalls = captureCalls.value,
        captureSimpleperf = captureSimpleperf.value,
        callTargets = callTargets.value,
        callNetwork = callNetwork.value,
        injector = injector.value,
        injectorStage = injectorTask.value?.first,
        injectorProgress = injectorTask.value?.second,
        dismissedKey = dismissedKey.value,
    )

    // ---- Actions the screen asks for ------------------------------------------------------------------------------------------

    private fun rootNow(): Boolean = runCatching { Shell.getCachedShell()?.isRoot == true }.getOrDefault(false)

    private fun refreshRoot() {
        rootCheck.value += 1
    }

    /** Load the app list the first time, and refresh the archive and root state each time the screen is entered. */
    fun ensureApps() {
        refreshRoot()
        refreshInjector()
        if (recorder.apps.value.isEmpty() && !recorder.loading.value) recorder.refresh() else recorder.refreshArchive()
    }

    fun refresh() {
        refreshRoot()
        local.value = null
        recorder.refresh()
    }

    fun select(packageName: String) {
        local.value = null
        saved[KEY_SELECTED] = packageName
    }

    fun setLogcat(on: Boolean) {
        refreshRoot()
        when (val plan = RecordCommands.planLogcat(on, rootNow())) {
            is TogglePlan.Apply -> { local.value = null; saved[KEY_LOGCAT] = plan.value }
            is TogglePlan.Refuse -> local.value = plan.notice
        }
    }

    fun setSimpleperf(on: Boolean) {
        refreshRoot()
        when (val plan = RecordCommands.planSimpleperf(on, rootNow())) {
            is TogglePlan.Apply -> { local.value = null; saved[KEY_SIMPLEPERF] = plan.value }
            is TogglePlan.Refuse -> local.value = plan.notice
        }
    }

    fun setCalls(on: Boolean) {
        refreshRoot()
        when (val plan = RecordCommands.planCalls(on, rootNow())) {
            is TogglePlan.Apply -> { local.value = null; saved[KEY_CALLS] = plan.value; if (plan.value) refreshInjector() }
            is TogglePlan.Refuse -> local.value = plan.notice
        }
    }

    fun setCallTargets(text: String) { saved[KEY_CALL_TARGETS] = text.take(2000) }

    fun setCallNetwork(on: Boolean) { saved[KEY_CALL_NETWORK] = on }

    /** Check, off the main thread, whether the pinned Frida injector is installed. Needs root; without it the answer stays unknown. */
    fun refreshInjector() {
        if (injector.value == InjectorUi.Installing) return
        viewModelScope.launch(Dispatchers.IO) {
            if (!rootNow()) return@launch
            val found = if (FridaInjectManager.isInstalledAndVerified()) InjectorUi.Ready else InjectorUi.Missing
            // Never replace an install that started while this check ran.
            injector.update { if (it == InjectorUi.Installing) it else found }
        }
    }

    /** Download and verify the pinned Frida injector (about 85 MB) and install it for call capture. */
    fun installInjector() {
        if (injector.value == InjectorUi.Installing) return
        injector.value = InjectorUi.Installing
        injectorTask.value = "Downloading" to 0f
        viewModelScope.launch(Dispatchers.IO) {
            try {
                FridaInjectManager.install(getApplication()) { stage, fraction -> injectorTask.value = stage to fraction }
                injector.value = if (FridaInjectManager.isInstalledAndVerified()) InjectorUi.Ready else InjectorUi.Missing
                injectorTask.value = null
            } catch (e: Exception) {
                injectorTask.value = null
                injector.value = InjectorUi.Missing
                local.value = RecordNotice(UiMessage.Kind.Problem, "The Frida injector was not installed: ${e.message?.take(160) ?: e.javaClass.simpleName}")
            }
        }
    }

    fun setUiEvents(on: Boolean) {
        val selected = recorder.apps.value.firstOrNull { it.app.packageName == selectedPackage.value }
        when (val plan = RecordCommands.planUiEvents(on, selected, recorder.accessibilityConnected.value)) {
            is TogglePlan.Apply -> { local.value = null; saved[KEY_UI] = plan.value }
            is TogglePlan.Refuse -> local.value = plan.notice
        }
    }

    /**
     * Record the chosen app. The checks run in the old order: the app, what its build allows, then the recorder's own (a quiet
     * recorder, the app still installed, notifications, root and accessibility for the opt-ins), whose reasons arrive as [notice].
     * Once a recording is on its way the two opt-ins are cleared: each recording is an explicit choice.
     */
    fun record() {
        if (recorder.starting.value) return
        refreshRoot()
        local.value = null
        when (val plan = RecordCommands.planStart(
            recorder.apps.value, selectedPackage.value, captureUi.value, captureLogcat.value,
            accessibilityConnected = recorder.accessibilityConnected.value, rootGranted = rootNow(),
            captureCalls = captureCalls.value, callTargets = callTargets.value, callNetwork = callNetwork.value,
            injectorReady = injector.value == InjectorUi.Ready,
            captureSimpleperf = captureSimpleperf.value,
        )) {
            is StartPlan.Refuse -> local.value = plan.notice
            is StartPlan.Start -> {
                recorder.start(plan.packageName, plan.captureUi, plan.captureLogcat, plan.captureCalls, plan.captureSimpleperf)
                if (recorder.starting.value) {
                    saved[KEY_UI] = false
                    saved[KEY_LOGCAT] = false
                    saved[KEY_CALLS] = false
                    saved[KEY_SIMPLEPERF] = false
                }
            }
        }
    }

    /** What pressing an import row does. A refusal is also shown in the notice slot. */
    fun planImport(kind: ImportKind): ImportPlan {
        local.value = null
        refreshRoot()
        val current = snapshot()
        val plan = RecordCommands.planImport(kind, RecordUiMapper.importContext(current), current.exported)
        if (plan is ImportPlan.Refuse) local.value = plan.notice
        return plan
    }

    /** Hand a picked document to the import of [kind]. */
    fun importDocument(kind: ImportKind, uri: Uri) {
        when (kind) {
            ImportKind.BUILD_APK -> importArtifact(uri)
            ImportKind.MAPPING -> importMapping(uri)
            ImportKind.COMPARISON_APK -> importComparison(uri)
            ImportKind.CPU_PROFILE -> importFoldedProfile(uri)
            ImportKind.TRACE -> importTrace(uri)
            ImportKind.SCENARIO -> importScenario(uri)
            ImportKind.ALLOCATION_EVIDENCE, ImportKind.CONTENTION_EVIDENCE, ImportKind.ANR_EVIDENCE ->
                recorder.importExternalEvidence(kind, uri)
            ImportKind.INSTALLED_APK_SET -> importInstalledApkSet()
        }
    }

    /** Where the export goes, or why it cannot. A refusal is also shown in the notice slot. */
    fun planExport(): ExportPlan {
        local.value = null
        val current = snapshot()
        val plan = RecordCommands.planExport(current.session, current.exported, current.exporting, current.importing)
        if (plan is ExportPlan.Refuse) local.value = plan.notice
        return plan
    }

    /**
     * Throw away a stopped recording so a new one can start. An unexported one is discarded by the recorder (audited, its recovery
     * file deleted, refused when anything is still in flight). An exported one is already safe: it is only cleared from the screen,
     * and the recorder lets a new recording replace it as before.
     */
    fun discard() {
        local.value = null
        val current = snapshot()
        val shown = RecordUiMapper.shownSession(current)
        if (shown != null && shown.stopped && current.exported) {
            exportedName.value = null
            saved[KEY_DISMISSED] = RecordUiMapper.sessionKey(shown)
        } else {
            recorder.discard()
        }
    }

    /** Save the claim of which build the CPU profile came from (blank clears it). A bad digest is refused with a reason, not dropped. */
    fun claimBuild(text: String) {
        val c = snapshot()
        when (val plan = RecordEdits.planClaim(text, c.session, c.exported, c.exporting, c.importing)) {
            is EditPlan.Refuse -> local.value = plan.notice
            is EditPlan.Apply -> { recorder.claimProfileBuild(text); local.value = RecordNotice(UiMessage.Kind.Done, plan.done) }
        }
    }

    /** Remove the comparison APK, keeping the baseline. */
    fun clearComparisonChecked() {
        val c = snapshot()
        when (val plan = RecordEdits.planClearComparison(c.session, c.exported, c.exporting, c.importing)) {
            is EditPlan.Refuse -> local.value = plan.notice
            is EditPlan.Apply -> { recorder.clearComparison(); local.value = RecordNotice(UiMessage.Kind.Done, plan.done) }
        }
    }

    /** Show [notice] in the notice slot (a refusal the screen itself had to make). */
    fun show(notice: RecordNotice) {
        local.value = notice
    }

    /** The user has seen the message and acted on it. */
    fun dismissMessage() {
        local.value = null
        recorder.clearMessage()
    }

    // ---- The recorder's own operations ----------------------------------------------------------------------------------------

    fun openArchived(sessionId: String) = recorder.openArchived(sessionId)

    fun deleteArchived(sessionId: String) = recorder.deleteArchived(sessionId)

    /** Set the session-comparison baseline, or clear it (null) to go back to the default: always the newest archived session. */
    fun setComparisonBaseline(sessionId: String?) = recorder.setComparisonBaseline(sessionId)
    fun setArchiveRetention(text: String): Boolean = recorder.setArchiveRetention(text)
    fun setArchiveMaxAgeDays(text: String): Boolean = recorder.setArchiveMaxAgeDays(text)
    val archiveMaxAgeDays: Int get() = com.azzahid.jezail.core.data.Preferences.archiveMaxAgeDays
    val archiveRetention: Int get() = com.azzahid.jezail.core.data.Preferences.archiveRetentionCount
    fun restoreCheckpoint() = recorder.restoreCheckpoint()
    fun retryCheckpoint() = recorder.retryCheckpoint()
    fun start(packageName: String, captureUi: Boolean = false, captureLogcat: Boolean = false) =
        recorder.start(packageName, captureUi, captureLogcat)
    fun stop() = recorder.stop()
    fun runLaunchSmokeScenario() = recorder.runLaunchSmokeScenario()
    fun runLiveScenario(scenarioId: String) = recorder.runLiveScenario(scenarioId)
    fun addBookmark(label: String) = recorder.addBookmark(label)
    fun claimProfileBuild(text: String) = recorder.claimProfileBuild(text)
    fun importTrace(uri: Uri) = recorder.importTrace(uri)
    fun importFoldedProfile(uri: Uri) = recorder.importFoldedProfile(uri)
    fun importArtifact(uri: Uri) = recorder.importArtifact(uri)
    fun importInstalledApkSet() = recorder.importInstalledApkSet()
    fun importScenario(uri: Uri) = recorder.importScenario(uri)
    fun importComparison(uri: Uri) = recorder.importComparison(uri)
    fun clearComparison() = recorder.clearComparison()
    fun importMapping(uri: Uri) = recorder.importMapping(uri)

    /** Export to [uri]. [displayName] is the file name the user chose, when the picker can tell, and is what the screen shows after. */
    fun export(uri: Uri, displayName: String? = null) {
        exportedName.value = displayName
        recorder.export(uri)
    }

    private companion object {
        const val KEY_SELECTED = "record.selectedPackage"
        const val KEY_LOGCAT = "record.captureLogcat"
        const val KEY_UI = "record.captureUi"
        const val KEY_CALLS = "record.captureCalls"
        const val KEY_SIMPLEPERF = "record.captureSimpleperf"
        const val KEY_CALL_TARGETS = "record.callTargets"
        const val KEY_CALL_NETWORK = "record.callNetwork"
        const val KEY_DISMISSED = "record.dismissedKey"
    }
}
