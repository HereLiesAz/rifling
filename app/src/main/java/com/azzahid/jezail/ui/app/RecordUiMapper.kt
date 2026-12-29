package com.azzahid.jezail.ui.app

import com.azzahid.jezail.core.data.ArchiveEntry
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticBookmark
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTarget
import com.azzahid.jezail.core.services.ImportFailure
import com.azzahid.jezail.core.services.ImportKind
import com.azzahid.jezail.ui.app.record.ImportContext
import com.azzahid.jezail.ui.app.record.NoticeFacts
import com.azzahid.jezail.ui.app.record.RecordCommands
import com.azzahid.jezail.ui.app.record.RecordEvidence
import com.azzahid.jezail.ui.app.record.RecordFormat
import com.azzahid.jezail.ui.app.record.RecordImports
import com.azzahid.jezail.ui.app.record.RecordNotice
import com.azzahid.jezail.ui.app.record.RecordNotices
import com.azzahid.jezail.ui.model.AppRowUi
import com.azzahid.jezail.ui.model.CheckpointUi
import com.azzahid.jezail.ui.model.EvidenceSectionUi
import com.azzahid.jezail.ui.model.HistoryEntryUi
import com.azzahid.jezail.ui.model.ImportSourceUi
import com.azzahid.jezail.ui.model.CallOptionsUi
import com.azzahid.jezail.ui.model.InjectorUi
import com.azzahid.jezail.ui.model.RecordOptionsUi
import com.azzahid.jezail.ui.model.RecordPhase
import com.azzahid.jezail.ui.model.RecordUiState
import com.azzahid.jezail.ui.model.RecordingUi
import java.util.TimeZone

/**
 * Everything the Record screen is drawn from, as plain values: what the recorder reports, what the user has chosen so far, and what
 * the screen has put away. Defaults describe an app that has only just started and is reading its checkpoint.
 */
data class RecordInputs(
    val apps: List<DiagnosticTarget> = emptyList(),
    val appsLoading: Boolean = false,
    val session: DiagnosticSession? = null,
    val restoring: Boolean = true,
    val restoreFailed: Boolean = false,
    val starting: Boolean = false,
    val serviceActive: Boolean = false,
    val saving: Boolean = false,
    val checkpointFailed: Boolean = false,
    val exporting: Boolean = false,
    val exported: Boolean = false,
    val exportFailed: Boolean = false,
    /** The exception message of the last failed export, when it had one. */
    val exportError: String? = null,
    val importing: Boolean = false,
    val importKind: ImportKind? = null,
    val importFailure: ImportFailure? = null,
    val accessibilityConnected: Boolean = false,
    val rootGranted: Boolean = false,
    /** The app the user chose. It is kept when the app list is empty (still loading) and applies again once the app is listed. */
    val selectedPackage: String? = null,
    val captureLogcat: Boolean = false,
    val captureUi: Boolean = false,
    val captureCalls: Boolean = false,
    val captureSimpleperf: Boolean = false,
    val callTargets: String = "",
    val callNetwork: Boolean = true,
    val injector: InjectorUi = InjectorUi.Unknown,
    val injectorStage: String? = null,
    val injectorProgress: Float? = null,
    val archived: List<ArchiveEntry> = emptyList(),
    /** `recorder.message`: blank when there is none. */
    val message: String = "",
    /** [RecordUiMapper.sessionKey] of an exported recording the user has cleared from the screen. */
    val dismissedKey: String? = null,
    /** The name the exported file was saved under, when known. */
    val exportedName: String? = null,
    /** The operator's chosen comparison baseline session id for [selectedPackage], or null for the default (newest archived). */
    val comparisonBaseline: String? = null,
)

/**
 * Turns the recorder's state into what the Record screen shows. Pure: no Android types, so every phase, option and import status is
 * tested on the JVM. The recorder's admission rules still decide what is allowed; this only shows their answers.
 */
object RecordUiMapper {

    /** A stable identity for a session: its id, or its start time for one recorded before ids existed. */
    fun sessionKey(session: DiagnosticSession): String = session.sessionId ?: "started-${session.startedAtEpochMillis}"

    /** The session on screen: none once an exported one has been cleared. */
    fun shownSession(i: RecordInputs): DiagnosticSession? =
        i.session?.takeUnless { it.stopped && i.exported && sessionKey(it) == i.dismissedKey }

    fun phase(i: RecordInputs): RecordPhase {
        val session = shownSession(i)
        return when {
            i.restoring -> RecordPhase.Restoring
            i.restoreFailed -> RecordPhase.RestoreFailed
            i.starting -> RecordPhase.Starting
            session == null -> RecordPhase.Idle
            !session.stopped -> RecordPhase.Recording
            i.exporting -> RecordPhase.Exporting
            i.exported -> RecordPhase.Exported
            else -> RecordPhase.Stopped
        }
    }

    /** What the import rows need, or null when there is no stopped recording to add to. */
    fun importContext(i: RecordInputs): ImportContext? {
        val session = shownSession(i) ?: return null
        if (!session.stopped) return null
        return ImportContext(session, i.exporting, i.importing, i.importKind, i.importFailure, i.rootGranted)
    }

    fun map(i: RecordInputs, evidence: List<EvidenceSectionUi>, zone: TimeZone = TimeZone.getDefault()): RecordUiState {
        val phase = phase(i)
        val session = shownSession(i)
        val reviewing = phase == RecordPhase.Stopped || phase == RecordPhase.Exporting || phase == RecordPhase.Exported
        val selected = i.apps.firstOrNull { it.app.packageName == i.selectedPackage }
        return RecordUiState(
            phase = phase,
            apps = i.apps.map { AppRowUi(it.app.packageName, it.app.name, RecordFormat.buildKind(it.buildKind), it.app.isRunning) },
            appsLoading = i.appsLoading,
            selectedPackage = selected?.app?.packageName,
            options = RecordOptionsUi(
                // What the next recording will capture. The choices are kept: choosing another app, or losing root or the accessibility
                // service, only switches them off on screen, and they come back when the cause does.
                logcat = i.captureLogcat && i.rootGranted,
                uiEvents = i.captureUi && selected?.buildKind == DiagnosticBuildKind.DEBUGGABLE && i.accessibilityConnected,
                accessibilityConnected = i.accessibilityConnected,
                rootGranted = i.rootGranted,
                selectedIsDebuggable = selected?.buildKind == DiagnosticBuildKind.DEBUGGABLE,
                calls = CallOptionsUi(
                    on = i.captureCalls && i.rootGranted,
                    injector = i.injector,
                    targets = i.callTargets,
                    network = i.callNetwork,
                    problem = RecordCommands.callConfig(i.callTargets, i.callNetwork).problem().takeIf { i.captureCalls && i.rootGranted },
                    installStage = i.injectorStage,
                    installProgress = i.injectorProgress,
                ),
                simpleperf = i.captureSimpleperf && i.rootGranted,
            ),
            recording = if (phase == RecordPhase.Recording && session != null) recording(session, i.apps) else null,
            sources = if (reviewing) importContext(i)?.let { RecordImports.rows(it) }.orEmpty() else emptyList(),
            evidence = if (reviewing) evidence else emptyList(),
            exportedName = if (phase == RecordPhase.Exported && session != null) {
                i.exportedName ?: RecordFormat.exportName(session.startedAtEpochMillis)
            } else null,
            history = history(i.archived, i.apps, i.comparisonBaseline, zone),
            checkpoint = when {
                session == null -> CheckpointUi.None
                i.checkpointFailed -> CheckpointUi.Failed
                i.saving -> CheckpointUi.Saving
                else -> CheckpointUi.Saved
            },
        )
    }

    /** What is on screen while a recording runs: counts, the processes seen last, and the bookmarks so far. */
    fun recording(session: DiagnosticSession, apps: List<DiagnosticTarget>): RecordingUi {
        val label = apps.firstOrNull { it.app.packageName == session.packageName }?.app?.name ?: session.packageName
        val snapshot = session.samples.lastOrNull { it.processSnapshot != null }?.processSnapshot
        val lines = mutableListOf<String>()
        if (snapshot != null) {
            val shown = if (snapshot.processes.size > MAX_PROCESS_LINES) MAX_PROCESS_LINES - 1 else snapshot.processes.size
            snapshot.processes.take(shown).forEach { lines += RecordEvidence.processLine(it) }
            if (snapshot.totalCount > shown) lines += "and ${snapshot.totalCount - shown} more seen. The export keeps up to 64 per sample."
        }
        return RecordingUi(
            label = label,
            packageName = session.packageName,
            samples = session.samples.size,
            maxSamples = DiagnosticSession.MAX_SAMPLES,
            processes = lines,
            bookmarks = session.bookmarks.orEmpty().map { "${RecordFormat.elapsed(it.elapsedMillis)} · ${it.label}" },
            bookmarkLimit = DiagnosticBookmark.MAX_BOOKMARKS,
            uiEvents = session.uiEvents?.let { events ->
                listOf(RecordFormat.count(events.size, "UI event") + if (session.uiEventsTruncated) " · stopped at the limit of 2048" else "") +
                    events.takeLast(MAX_LIVE_UI_EVENTS).asReversed().map { "${RecordFormat.elapsed(it.elapsedMillis)} · ${it.kind.name.lowercase().replace('_', ' ')}" }
            }.orEmpty(),
            recent = session.samples.takeLast(MAX_LIVE_SAMPLES).asReversed().map { sample ->
                val changes = sample.processChanges
                "${RecordFormat.elapsed(sample.elapsedMillis)} · ${RecordEvidence.observationWord(sample.observation)} · query ${sample.queryDurationMillis} ms" +
                    (if (changes != null && changes.appeared.isNotEmpty()) " · new PIDs ${changes.appeared.joinToString()}" else "") +
                    (if (changes != null && changes.disappeared.isNotEmpty()) " · PIDs gone ${changes.disappeared.joinToString()}" else "")
            },
        )
    }

    private const val MAX_PROCESS_LINES = 8
    private const val MAX_LIVE_UI_EVENTS = 8
    private const val MAX_LIVE_SAMPLES = 10

    /** Archived sessions, newest first as the archive keeps them, each named by its app when it is still installed. */
    fun history(archived: List<ArchiveEntry>, apps: List<DiagnosticTarget>, comparisonBaseline: String? = null, zone: TimeZone = TimeZone.getDefault()): List<HistoryEntryUi> {
        val names = apps.associate { it.app.packageName to it.app.name }
        return archived.map {
            HistoryEntryUi(
                id = it.sessionId,
                label = names[it.packageName] ?: it.packageName,
                whenText = RecordFormat.dateTime(it.savedAtEpochMillis, zone),
                sizeText = RecordFormat.size(it.sizeBytes),
                shortHash = RecordFormat.shortHash(it.sha256),
                packageName = it.packageName,
                isBaseline = it.sessionId == comparisonBaseline,
                exported = it.exported != false,
            )
        }
    }

    /** The notice slot's message: the tap's own refusal when there is one, else whatever the recorder state calls for. */
    fun notice(i: RecordInputs, local: RecordNotice?): RecordNotice? = RecordNotices.pick(
        local,
        NoticeFacts(
            message = i.message,
            importing = i.importing,
            importFailure = i.importFailure,
            exportFailed = i.exportFailed,
            exportError = i.exportError,
            checkpointFailed = i.checkpointFailed,
            saving = i.saving,
        ),
    )

    /** Rows for the sources a stopped recording can take, exposed for tests and for the Route's own checks. */
    fun sources(i: RecordInputs): List<ImportSourceUi> = importContext(i)?.let { RecordImports.rows(it) }.orEmpty()
}
