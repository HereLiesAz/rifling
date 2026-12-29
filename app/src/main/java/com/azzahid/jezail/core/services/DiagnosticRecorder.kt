package com.azzahid.jezail.core.services

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.os.Build
import android.util.AtomicFile
import android.content.pm.ApplicationInfo
import com.azzahid.jezail.core.data.models.DiagnosticExternalEvidenceReader
import com.azzahid.jezail.core.data.models.ImportedDiagnosticEvidence
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import com.azzahid.jezail.core.data.DiagnosticCheckpoint
import com.azzahid.jezail.core.data.DiagnosticCheckpointStore
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTraceReader
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticSymbolAnalysis
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.StaticNameMappingReader
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticTarget
import com.azzahid.jezail.features.managers.MyPackageManager
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.ComparisonToleranceInput
import com.azzahid.jezail.core.data.ArchiveEntry
import com.azzahid.jezail.core.data.ArchiveRetentionInput
import com.azzahid.jezail.core.data.DiagnosticArchiveStore
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.data.TextRedactor
import com.azzahid.jezail.core.data.models.CapabilityInputs
import com.azzahid.jezail.core.data.models.ScenarioReader
import com.azzahid.jezail.core.services.Scenario
import com.azzahid.jezail.core.services.ScenarioStep
import com.azzahid.jezail.core.services.ScenarioOperation
import com.azzahid.jezail.core.services.ScenarioRunner
import com.azzahid.jezail.core.services.ScenarioEnd
import com.azzahid.jezail.core.data.models.InstalledApkPaths
import com.azzahid.jezail.core.data.models.StaticArtifactSetReader
import com.azzahid.jezail.core.data.models.CaptureConfig
import com.azzahid.jezail.core.data.models.LogcatCollector
import com.azzahid.jezail.features.managers.CaptureState
import com.azzahid.jezail.features.managers.FridaCapture
import com.azzahid.jezail.features.managers.FridaCaptureHub
import com.azzahid.jezail.features.managers.LibsuShellRunner
import com.azzahid.jezail.features.managers.FridaCommands
import com.azzahid.jezail.core.data.models.DiagnosticCapabilities
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticSessionComparison
import com.azzahid.jezail.core.data.models.Tolerance
import com.azzahid.jezail.core.data.models.DiagnosticRedaction
import com.azzahid.jezail.core.data.models.DiagnosticRedactionPolicy
import com.google.gson.Gson
import com.topjohnwu.superuser.Shell
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.ByteArrayInputStream

/**
 * Process-wide recording state and single checkpoint writer. State transitions run on Main.
 * The foreground service authorizes the recording lifetime; the Activity only requests it.
 */
internal class DiagnosticRecorder private constructor(private val application: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    companion object {
        private const val MAX_LOG_PIDS = 8
        private const val MAX_ATTACH_POLLS = 60
        private const val MAX_LOG_LINES_PER_POLL = 2000
        @Volatile private var instance: DiagnosticRecorder? = null
        fun get(application: Application): DiagnosticRecorder =
            instance ?: synchronized(this) {
                instance ?: DiagnosticRecorder(application).also { instance = it }
            }
    }
    private val pm = application.packageManager
    private val _apps = MutableStateFlow<List<DiagnosticTarget>>(emptyList())
    val apps = _apps.asStateFlow()
    private val _session = MutableStateFlow<DiagnosticSession?>(null)
    val session = _session.asStateFlow()
    private val _message = MutableStateFlow("")
    val message = _message.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()
    private val _exporting = MutableStateFlow(false)
    val exporting = _exporting.asStateFlow()
    private val _exported = MutableStateFlow(false)
    val exported = _exported.asStateFlow()
    private val _exportFailed = MutableStateFlow(false)
    val exportFailed = _exportFailed.asStateFlow()
    private val _exportError = MutableStateFlow<String?>(null)
    /** The exception's own message for the last failed export, when it had one; cleared by the next export or recording. */
    val exportError = _exportError.asStateFlow()
    private val _importing = MutableStateFlow(false)
    val importing = _importing.asStateFlow()
    private val _importFailed = MutableStateFlow(false)
    val importFailed = _importFailed.asStateFlow()
    private val _importKind = MutableStateFlow<ImportKind?>(null)
    /** Which kind of evidence is being read right now; null when no import is running. */
    val importKind = _importKind.asStateFlow()
    private val _importFailure = MutableStateFlow<ImportFailure?>(null)
    /** Which import failed last and why, until the next import starts or a new recording begins; null otherwise. */
    val importFailure = _importFailure.asStateFlow()
    private var recording: Job? = null
    private var scenarioJob: Job? = null
    private val lifecycle = RecorderLifecycle()
    private val captureLifecycleBackend = DiagnosticCaptureLifecycle(scope)
    /** Package-manager identity for a single installed build; not a cryptographic fingerprint. */
    private data class InstalledTarget(val uid: Int, val lastUpdateTime: Long, val kind: DiagnosticBuildKind)
    private data class StartRequest(
        val packageName: String, val target: InstalledTarget, val captureUi: Boolean, val captureLogcat: Boolean = false,
        val captureCalls: CaptureConfig? = null,
        val captureSimpleperf: Boolean = false,
    )
    private var pendingStart: StartRequest? = null
    private var activeTarget: InstalledTarget? = null
    private val _starting = MutableStateFlow(false)
    val starting = _starting.asStateFlow()
    private val _serviceActive = MutableStateFlow(false)
    val serviceActive = _serviceActive.asStateFlow()
    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected = _accessibilityConnected.asStateFlow()

    private val checkpointFile = File(application.noBackupFilesDir, "diagnostic-session.json")
    private val store = DiagnosticCheckpointStore(checkpointFile)
    private val archive = DiagnosticArchiveStore(File(application.noBackupFilesDir, "diagnostic-archive"))
    private val _restoring = MutableStateFlow(true)
    val restoring = _restoring.asStateFlow()
    private val _restoreFailed = MutableStateFlow(false)
    val restoreFailed = _restoreFailed.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving = _saving.asStateFlow()
    private val _checkpointFailed = MutableStateFlow(false)
    val checkpointFailed = _checkpointFailed.asStateFlow()
    private var restoreJob: Job? = null
    private var checkpointRevision = 0L
    /** [checkpoint] is the snapshot to write, or null to delete the checkpoint (after a discard). */
    private data class CheckpointRequest(val revision: Long, val checkpoint: DiagnosticCheckpoint?)
    private val checkpoints = Channel<CheckpointRequest>(Channel.CONFLATED)
    /** True from a discard until the recovery file is gone, so a failed deletion can be retried with no session in memory. */
    private var clearPending = false

    init {
        // A single writer preserves order. Rapid updates may coalesce to the latest snapshot.
        scope.launch {
            for (request in checkpoints) {
                val succeeded = try {
                    withContext(Dispatchers.IO) {
                        val checkpoint = request.checkpoint
                        if (checkpoint != null) store.write(checkpoint) else deleteCheckpoint()
                    }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (request.revision == checkpointRevision) {
                    _saving.value = false
                    _checkpointFailed.value = !succeeded
                    if (request.checkpoint == null && succeeded) clearPending = false
                }
            }
        }
        restoreCheckpoint()
    }

    /** Remove the recovery file and its backup, and fail if either remains. Call on an IO dispatcher. */
    private fun deleteCheckpoint() {
        AtomicFile(checkpointFile).delete()
        check(!checkpointFile.exists() && !File(checkpointFile.path + ".bak").exists()) { "Could not delete the recovery checkpoint" }
    }

    /**
     * Read the immutable, explicitly exported and checkpointed report on Main. Shared by local
     * MCP and the assistant preview; neither may silently expose an in-progress session.
     */
    internal fun exportedSnapshot(): DiagnosticSession? = _session.value?.takeIf { RecorderRules.mayServeExport(it, flags()) }

    /** The current admission flags; see [RecorderRules]. */
    private fun flags() = RecorderFlags(
        starting = _starting.value, serviceActive = _serviceActive.value, restoring = _restoring.value,
        restoreFailed = _restoreFailed.value, saving = _saving.value, checkpointFailed = _checkpointFailed.value,
        exporting = _exporting.value, importing = _importing.value, recordingActive = recording?.isActive == true,
        hasSession = _session.value != null, exported = _exported.value,
    )

    /** Restore without resuming target observation or destroying a failed recovery file. */
    fun restoreCheckpoint() {
        if (restoreJob?.isActive == true || (!_restoring.value && !_restoreFailed.value)) return
        _restoring.value = true
        _restoreFailed.value = false
        // RecorderCheckpointRestore owns the single beginRestore transition.
        restoreJob = scope.launch {
            try {
                val outcome = RecorderCheckpointRestore.restore(
                    lifecycle = lifecycle,
                    read = { withContext(Dispatchers.IO) { store.read() } },
                    apply = { recovered ->
                        _session.value = recovered.session
                        _exported.value = recovered.exported
                        if (recovered.session.interrupted) queueCheckpoint()
                    }
                )
                _restoreFailed.value = outcome == CheckpointRestoreOutcome.FAILED
            } catch (cancelled: CancellationException) {
                _restoreFailed.value = true
                throw cancelled
            } finally {
                _restoring.value = false
            }
        }
    }

    private val _comparisonBaseline = MutableStateFlow<String?>(Preferences.comparisonBaselineSessionId.ifBlank { null })

    /** The operator's chosen comparison baseline session id, or null for the default (newest archived session of the package). */
    val comparisonBaseline: StateFlow<String?> get() = _comparisonBaseline

    /** Archived sessions of [packageName], for the operator to choose a comparison baseline from. */
    fun archivedCandidates(packageName: String): List<ArchiveEntry> = archive.list().filter { it.packageName == packageName }

    /** Set the comparison baseline to a specific archived session, or null to go back to the default (always the newest). */
    fun setComparisonBaseline(sessionId: String?) {
        val available = sessionId?.takeIf { id -> archive.list().any { it.sessionId == id } }
        _comparisonBaseline.value = available
        Preferences.comparisonBaselineSessionId = available.orEmpty()
    }

    /**
     * The chosen baseline for [snapshot]'s package if one is set and still archived, else the newest archived session of
     * the same package other than this one, for comparison; null if none or unreadable.
     */
    private fun previousArchived(snapshot: DiagnosticSession): DiagnosticSession? = runCatching {
        val candidates = archive.list().filter { it.packageName == snapshot.packageName && it.sessionId != snapshot.sessionId }
        val chosen = _comparisonBaseline.value?.let { id -> candidates.firstOrNull { it.sessionId == id } }
        (chosen ?: candidates.firstOrNull())?.let { archive.load(it.sessionId) }
    }.getOrNull()

    /** Keep a redacted copy of an exported session. Archiving never fails or delays the export it follows. */
    private suspend fun archiveQuietly(snapshot: DiagnosticSession, exported: Boolean) {
        val outcome = try {
            withContext(Dispatchers.IO) {
                archive.save(redacted(snapshot).session, exported = exported)
                archive.enforceRetention(
                    Preferences.archiveRetentionCount,
                    ArchiveRetentionInput.ageMillis(Preferences.archiveMaxAgeDays),
                    ArchiveRetentionInput.totalBytes(Preferences.archiveMaxTotalMiB),
                )
            }
            "success"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "failure"
        }
        Audit.record("archive.save", outcome)
        refreshArchive()
    }

    /** Free-form text is redacted before it leaves memory: in the checkpoint file and in exports. */
    private fun redacted(session: DiagnosticSession) =
        DiagnosticRedaction.apply(
            session,
            TextRedactor.fromPatterns(Preferences.redactionPatterns),
            DiagnosticRedactionPolicy(
                traceSymbols = Preferences.redactTraceSymbols,
                staticMappingSymbols = Preferences.redactStaticMappingSymbols,
            ),
        )

    /** Re-checkpoint the in-memory session with the currently selected redaction policy. */
    fun reapplyRedactionPolicy() {
        if (_session.value != null && !_restoring.value && !_restoreFailed.value) queueCheckpoint()
    }

    /** Publish a complete state transition, then queue its private checkpoint. */
    private fun publish(session: DiagnosticSession, exported: Boolean = false) {
        _saving.value = true
        _session.value = session
        _exported.value = exported
        queueCheckpoint()
    }

    /** Retry the latest in-memory snapshot; never discard an unreadable recovery file. */
    fun retryCheckpoint() {
        if (!_restoring.value && !_restoreFailed.value && !_saving.value) queueCheckpoint()
    }

    private fun queueCheckpoint() {
        val session = _session.value
        if (session == null && !clearPending) return
        // A snapshot written after a discard replaces the pending deletion in the conflated channel, so nothing is left to delete.
        if (session != null) clearPending = false
        val revision = ++checkpointRevision
        _saving.value = true
        val queued = checkpoints.trySend(
            CheckpointRequest(
                revision,
                session?.let { DiagnosticCheckpoint(session = redacted(it).session, exported = _exported.value) }
            )
        ).isSuccess
        if (!queued) {
            _saving.value = false
            _checkpointFailed.value = true
        }
    }

    /**
     * Read documented manifest flags, not hidden APIs or root privileges.
     * isProfileableByShell is public on API 31+, so earlier releases remain unknown.
     */
    private fun installedTarget(packageName: String): InstalledTarget? = runCatching {
        val info = pm.getPackageInfo(packageName, 0)
        val app = requireNotNull(info.applicationInfo)
        val debug = app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val shell = if (Build.VERSION.SDK_INT >= 31) app.isProfileableByShell() else null
        InstalledTarget(app.uid, info.lastUpdateTime, DiagnosticBuildKind.classify(debug, shell))
    }.getOrNull()

    private val _archived = MutableStateFlow<List<ArchiveEntry>>(emptyList())
    /** Exported sessions kept in the archive, newest first. */
    val archived = _archived.asStateFlow()

    fun refreshArchive() {
        scope.launch {
            _archived.value = withContext(Dispatchers.IO) { runCatching { archive.list() }.getOrDefault(emptyList()) }
        }
    }

    /**
     * Set how many archived sessions are kept and apply it now: the oldest beyond the new limit are deleted and the
     * audit log records how many. Returns false, changing nothing, when [text] is not a whole number from 0 to 200.
     */
    fun setArchiveRetention(text: String): Boolean {
        val count = ArchiveRetentionInput.parse(text) ?: return false
        Preferences.archiveRetentionCount = count
        scope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatching { archive.enforceRetention(
                    count,
                    ArchiveRetentionInput.ageMillis(Preferences.archiveMaxAgeDays),
                    ArchiveRetentionInput.totalBytes(Preferences.archiveMaxTotalMiB),
                ).size }.getOrNull()
            }
            Audit.record("archive.retention", if (deleted == null) "failure" else "success",
                mapOf("keep" to count.toString(), "deleted" to (deleted ?: 0).toString()))
            refreshArchive()
        }
        return true
    }

    /**
     * Set the age limit in days (0 = none) and apply it now: archived sessions older than that are deleted and the audit
     * log records how many. Returns false, changing nothing, when [text] is not a whole number from 0 to 3650.
     */
    fun setArchiveMaxAgeDays(text: String): Boolean {
        val days = ArchiveRetentionInput.parseDays(text) ?: return false
        Preferences.archiveMaxAgeDays = days
        scope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatching { archive.enforceRetention(
                    Preferences.archiveRetentionCount,
                    ArchiveRetentionInput.ageMillis(days),
                    ArchiveRetentionInput.totalBytes(Preferences.archiveMaxTotalMiB),
                ).size }.getOrNull()
            }
            Audit.record("archive.retention", if (deleted == null) "failure" else "success",
                mapOf("max_age_days" to days.toString(), "deleted" to (deleted ?: 0).toString()))
            refreshArchive()
        }
        return true
    }

    /** Set and immediately enforce the aggregate archive quota in MiB. */
    fun setArchiveMaxTotalMiB(text: String): Boolean {
        val mib = ArchiveRetentionInput.parseTotalMiB(text) ?: return false
        Preferences.archiveMaxTotalMiB = mib
        scope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatching {
                    archive.enforceRetention(
                        Preferences.archiveRetentionCount,
                        ArchiveRetentionInput.ageMillis(Preferences.archiveMaxAgeDays),
                        ArchiveRetentionInput.totalBytes(mib),
                    ).size
                }.getOrNull()
            }
            Audit.record("archive.retention", if (deleted == null) "failure" else "success",
                mapOf("max_total_mib" to mib.toString(), "deleted" to (deleted ?: 0).toString()))
            refreshArchive()
        }
        return true
    }

    /** Archived sessions for read-only MCP access, newest first. Blocking disk read: call off the main thread. */
    fun archivedEntries(): List<ArchiveEntry> = runCatching { archive.list().filter { it.exported != false } }.getOrDefault(emptyList())

    /** One archived session after its integrity check, or null if it is unknown, invalid or fails the check. Blocking. */
    fun loadArchivedSession(sessionId: String): DiagnosticSession? = runCatching {
        archive.list().firstOrNull { it.sessionId == sessionId && it.exported != false }?.let { archive.load(sessionId) }
    }.getOrNull()

    /**
     * Open a saved session into the single-session review workspace. Refuse to replace any current or in-flight session.
     * Archive bytes are verified before becoming the recovery checkpoint.
     */
    fun openArchived(sessionId: String) {
        if (_session.value != null || _starting.value || _serviceActive.value || _restoring.value ||
            _saving.value || _exporting.value || _importing.value
        ) {
            _message.value = "Finish or discard the current session before opening an archived recording."
            return
        }
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { archive.load(sessionId) }
                val entry = withContext(Dispatchers.IO) { archive.list().firstOrNull { it.sessionId == sessionId } }
                    ?: error("No such archived recording.")
                check(_session.value == null && !_starting.value && !_serviceActive.value) {
                    "A recording started before the archived session could be opened."
                }
                _session.value = loaded
                _exported.value = entry.exported != false
                _exportFailed.value = false
                _exportError.value = null
                _message.value = "Opened saved recording for ${loaded.packageName}."
                Audit.record("archive.open", "success", mapOf("package" to loaded.packageName))
                queueCheckpoint()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Audit.record("archive.open", "failure")
                _message.value = "Could not open that saved recording: ${e.message?.take(120) ?: "archive error"}"
            }
        }
    }

    /** Delete one archived session and its file; the audit log records that it happened. */
    fun deleteArchived(sessionId: String) {
        scope.launch {
            val deleted = withContext(Dispatchers.IO) { runCatching { archive.delete(sessionId) }.getOrDefault(false) }
            if (deleted && _comparisonBaseline.value == sessionId) setComparisonBaseline(null)
            Audit.record("archive.delete", if (deleted) "success" else "not-found")
            refreshArchive()
        }
    }

    /** Reuse the installed-app inventory without excluding release or system apps. */
    fun refresh() {
        refreshArchive()
        if (_loading.value) return
        _loading.value = true
        _message.value = ""
        scope.launch {
            try {
                _apps.value = withContext(Dispatchers.IO) {
                    MyPackageManager.getAllInstalledApps(application)
                        .sortedBy { it.name.lowercase() }
                        .map { DiagnosticTarget(it, installedTarget(it.packageName)?.kind) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = RecorderMessages.APPS_FAILED
            } finally {
                _loading.value = false
            }
        }
    }

    /** Request a visible foreground recording; never start at boot or from accessibility. */
    fun start(packageName: String, captureUi: Boolean, captureLogcat: Boolean = false, captureCalls: CaptureConfig? = null, captureSimpleperf: Boolean = false) {
        // A refusal is reported in [message], never swallowed: the screen shows why nothing happened.
        RecorderRules.startRefusal(flags())?.let { _message.value = it; return }
        val target = installedTarget(packageName)
        if (_apps.value.none { it.app.packageName == packageName } || target == null) {
            _message.value = RecorderMessages.NOT_INSTALLED
            return
        }
        if (!DiagnosticRecordingService.notificationAvailable(application)) {
            _message.value = RecorderMessages.NOTIFICATIONS
            return
        }
        val rootAvailable = RootAvailabilityProbe.isAvailable()
        RecorderRules.captureRefusal(
            captureUi, _accessibilityConnected.value, target.kind, captureLogcat, rootAvailable == true, captureCalls,
            captureSimpleperf = captureSimpleperf,
        )?.let { _message.value = it.message; return }
        if (!lifecycle.requestStart()) {
            _message.value = "The recorder lifecycle is not ready for a new session."
            return
        }
        pendingStart = StartRequest(packageName, target, captureUi, captureLogcat, captureCalls, captureSimpleperf)
        _serviceActive.value = true
        _starting.value = true
        _message.value = ""
        try {
            DiagnosticRecordingService.requestStart(application)
        } catch (_: Exception) {
            cancelStart(RecorderMessages.FOREGROUND_FAILED)
            _serviceActive.value = false
        }
    }

    /** Called only after startForeground succeeds; no session starts merely because a service exists. */
    fun servicePromoted(): Boolean = lifecycle.servicePromoted()

    /** Called after foreground promotion; no session starts merely because a service exists. */
    fun beginRequested(): Boolean {
        val request = pendingStart ?: run { lifecycle.cancelStart(); return false }
        pendingStart = null
        _starting.value = false
        val packageName = request.packageName
        val target = request.target
        val uid = target.uid
        val rootAvailable = RootAvailabilityProbe.isAvailable()
        if (installedTarget(packageName) != target || !DiagnosticRecordingService.notificationAvailable(application) ||
            (request.captureUi && (!_accessibilityConnected.value || target.kind != DiagnosticBuildKind.DEBUGGABLE)) ||
            (request.captureSimpleperf && rootAvailable != true)) {
            lifecycle.cancelStart()
            _message.value = RecorderMessages.PREREQUISITES_CHANGED
            return false
        }
        val currentGeneration = lifecycle.beginRecording() ?: return false
        _serviceActive.value = true
        activeTarget = target
        val started = SystemClock.elapsedRealtime()
        val startedEpoch = System.currentTimeMillis()
        val simpleperfAvailable = when (rootAvailable) {
            false -> false
            null -> null
            true -> runCatching {
                val result = LibsuShellRunner.run(SimpleperfCommands.locate(SimpleperfCommands.DEFAULT_BINARY_PATH))
                result.isSuccess && SimpleperfCommands.isPresent(result.out.firstOrNull())
            }.getOrDefault(false)
        }
        captureLifecycleBackend.begin(
            logcatCollector = if (request.captureLogcat) LogcatCollector(startedEpoch) else null,
            capture = request.captureCalls?.let { FridaCaptureHub.get(application) },
        )
        var captureAttempted = false
        var attachPolls = 0
        publish(DiagnosticSession(
            packageName, startedEpoch,
            startedAtElapsedRealtimeMillis = started,
            logcat = if (request.captureLogcat) emptyList() else null,
            calls = if (request.captureCalls != null) emptyList() else null,
            uiEvents = if (request.captureUi) emptyList() else null,
            targetBuildKind = target.kind,
            targetLastUpdateTime = target.lastUpdateTime,
            sessionId = UUID.randomUUID().toString(),
            capabilities = DiagnosticCapabilities.resolve(CapabilityInputs(
                sdkInt = Build.VERSION.SDK_INT,
                supportedAbis = Build.SUPPORTED_ABIS.toList(),
                targetBuildKind = target.kind,
                accessibilityConnected = _accessibilityConnected.value,
                notificationsAvailable = true, // verified a few lines above; recording would not have begun otherwise
                rootAvailable = rootAvailable,
                simpleperfAvailable = simpleperfAvailable,
                perfettoAvailable = PerfettoProbe.isExecutable(),
            ))
        ))
        _exportFailed.value = false
        _exportError.value = null
        _importFailed.value = false
        _importFailure.value = null
        _message.value = if (request.captureSimpleperf) {
            RecorderRules.simpleperfRefusal(simpleperfAvailable)?.message.orEmpty()
        } else ""
        var simpleperfAttempted = false
        var simpleperfAttachPolls = 0
        val environment = object : SamplingEnvironment {
            override fun active() = lifecycle.isRecording(currentGeneration) && _session.value?.stopped == false
            override fun notificationAvailable() = DiagnosticRecordingService.notificationAvailable(application)
            override fun uiObservationLost() = request.captureUi && !_accessibilityConnected.value
            override fun targetChanged() = installedTarget(packageName) != target
            override suspend fun queryProcesses() = withContext(Dispatchers.IO) {
                if (installedTarget(packageName) != target) null
                else runCatching { MyPackageManager.getDiagnosticProcessSnapshot(packageName, uid) }.getOrNull()
            }
            override fun now() = SystemClock.elapsedRealtime()
            override fun record(sample: DiagnosticSample) {
                _session.value?.append(sample)?.let { publish(it) }
            }
            override suspend fun afterSample(processes: com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot?) {
                if (request.captureSimpleperf && simpleperfAvailable == true && !simpleperfAttempted) {
                    val main = processes?.processes?.firstOrNull { it.name == packageName }
                    simpleperfAttachPolls++
                    if (main != null) {
                        simpleperfAttempted = true
                        val sessionId = _session.value?.sessionId ?: return
                        val output = File(application.cacheDir, "simpleperf-$sessionId.data").absolutePath
                        captureLifecycleBackend.trackSimpleperf(scope.launch(Dispatchers.IO) {
                            val folded = runCatching {
                                val backend = SimpleperfBackend(
                                    shell = { command ->
                                        val result = LibsuShellRunner.run(command)
                                        check(result.isSuccess) { result.err.joinToString(" ").take(240).ifBlank { "Root shell command failed" } }
                                        result.out
                                    },
                                    binaryPath = SimpleperfCommands.DEFAULT_BINARY_PATH,
                                    pid = main.pid,
                                    durationSeconds = SimpleperfCommands.CAPTURE_DURATION_SECONDS,
                                    outputPath = output,
                                )
                                backend.prepare()
                                if (backend.isReady()) {
                                    currentCoroutineContext().ensureActive()
                                    backend.captureFoldedProfile()
                                } else null
                            }.getOrNull()
                            val profile = folded?.let { text -> runCatching {
                                DiagnosticFoldedProfileReader.read(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
                            }.getOrNull() }
                            withContext(Dispatchers.Main.immediate) {
                                if (lifecycle.isRecording(currentGeneration)) {
                                    val current = _session.value?.takeIf { it.sessionId == sessionId && !it.stopped }
                                    if (profile != null && current != null) publish(current.copy(foldedProfile = profile))
                                    else if (current != null) _message.value = "Live Simpleperf did not produce a usable CPU profile."
                                }
                            }
                        })
                    } else if (simpleperfAttachPolls >= MAX_ATTACH_POLLS) {
                        simpleperfAttempted = true
                        _message.value = "Live Simpleperf did not start: the app's main process was not seen."
                    }
                }
                val capture = captureLifecycleBackend.capture()
                if (capture != null && request.captureCalls != null) {
                    if (!captureAttempted) {
                        // Attach to the app's main process (the one named for the package) once it is running.
                        // Only the process named for the package is attached; wait for it for up to a minute of samples.
                        val main = processes?.processes?.firstOrNull { it.name == packageName }
                        attachPolls++
                        if (main != null) {
                            captureAttempted = true
                            val refusal = withContext(Dispatchers.IO) { capture.start(main.pid, request.captureCalls, startedEpoch) { } }
                            if (refusal != null) _message.value = "Call capture did not start: $refusal"
                        } else if (attachPolls >= MAX_ATTACH_POLLS) {
                            captureAttempted = true
                            _message.value = "Call capture did not start: the app's main process was not seen."
                        }
                    }
                    val (entries, truncated, dropped) = capture.collected()
                    val current = _session.value
                    val next = current?.withCalls(entries, truncated, dropped, callNotes(capture))
                    if (next != null && next !== current && lifecycle.isRecording(currentGeneration)) publish(next)
                }
                val logcatCollector = captureLifecycleBackend.logcatCollector() ?: return
                val pids = processes?.processes?.map { it.pid }?.take(MAX_LOG_PIDS).orEmpty()
                if (pids.isEmpty()) return
                val lines = withContext(Dispatchers.IO) { pids.flatMap { dumpLogcat(it) } }
                val added = logcatCollector.accept(lines, pids.toSet())
                val current = _session.value
                val next = current?.withLogcat(added, logcatCollector.truncated)
                if (next != null && next !== current && lifecycle.isRecording(currentGeneration)) publish(next)
            }
            override fun say(message: String) { _message.value = message }
            override suspend fun pause(millis: Long) = delay(millis)
        }
        recording = scope.launch {
            try {
                SamplingLoop(packageName, started, environment).run()
            } finally {
                if (lifecycle.samplingFinished(currentGeneration)) {
                    // The sampling limit stops the session itself: the capture must still be ended and its last calls kept.
                    _session.value?.let { s ->
                        val finished = finishCalls(s)
                        captureLifecycleBackend.stopAll()
                        val completed = if (!s.stopped) finished.copy(stopped = true) else finished
                        if (completed !== s) publish(completed)
                        if (completed.stopped) scope.launch { archiveQuietly(completed, exported = false) }
                    }
                }
            }
        }
        return true
    }

    /**
     * Run a small, explicit live smoke scenario against the package currently being recorded.
     * The positive process assertion means "visible to the process query", not "the only process that exists".
     */
    fun runLaunchSmokeScenario() = runLiveScenario("launch_visibility")

    /** Run one finite, pre-reviewed live scenario against the currently recorded target. */
    fun runLiveScenario(scenarioId: String) {
        val definition = LiveScenarioCatalog.find(scenarioId) ?: run {
            _message.value = "That live scenario is not supported."
            return
        }
        val current = _session.value?.takeIf { !it.stopped } ?: run {
            _message.value = "Start a recording before running a scenario."
            return
        }
        val target = activeTarget ?: run {
            _message.value = "The recorded app is no longer available."
            return
        }
        if (scenarioJob?.isActive == true) {
            _message.value = "A scenario is already running."
            return
        }
        val runGeneration = lifecycle.generation
        val environment = AndroidScenarioEnvironment(application, current.packageName, target.uid) {
            lifecycle.isRecording(runGeneration) &&
                _session.value?.let { !it.stopped && it.packageName == current.packageName } == true &&
                installedTarget(current.packageName) == target
        }
        _message.value = "Running ${definition.title}."
        scenarioJob = scope.launch {
            try {
                val result = ScenarioRunner(environment).run(definition.scenario)
                if (!lifecycle.isRecording(runGeneration)) return@launch
                _message.value = when {
                    result.end == ScenarioEnd.CANCELLED -> "${definition.title} cancelled because recording ended."
                    result.passed -> "${definition.title} passed: the selected app's process was visible."
                    result.steps.lastOrNull()?.step?.operation is ScenarioOperation.Assert ->
                        "${definition.title} could not confirm the expected state. Android may restrict process visibility."
                    else -> "${definition.title} failed at step ${result.steps.size}: ${result.steps.lastOrNull()?.outcome ?: "not run"}."
                }
            } finally {
                if (scenarioJob?.isActive == true) scenarioJob = null
            }
        }
    }

    /** The target pid's recent log lines (threadtime with epoch). Failure yields nothing, never a guess. */
    private fun dumpLogcat(pid: Int): List<String> = runCatching {
        LibsuShellRunner.run("logcat -d -v threadtime -v epoch -t $MAX_LOG_LINES_PER_POLL --pid=$pid").out
    }.getOrDefault(emptyList())

    /** Bookmark the current moment of an active recording. */
    fun addBookmark(label: String) {
        val session = _session.value?.takeIf { !it.stopped } ?: return
        val origin = session.startedAtElapsedRealtimeMillis ?: return
        session.withBookmark(SystemClock.elapsedRealtime() - origin, label).takeIf { it !== session }?.let { publish(it) }
    }

    /** Cancel a start request without creating an empty session. */
    fun cancelStart(reason: String? = null) {
        captureLifecycleBackend.stopAll()
        pendingStart = null
        lifecycle.cancelStart()
        _starting.value = false
        if (reason != null) _message.value = reason
    }

    /** Service destruction closes the capture boundary before any subsequent session. */
    /**
     * The live-capture backend behind the sampler, as a thin adapter over the existing methods it already called
     * directly: no behavior changes, only the call in [serviceDestroyed] now goes through [DiagnosticBackend].
     */
    private val backend: DiagnosticBackend = object : DiagnosticBackend {
        override fun prepare() = Unit
        override fun isReady(): Boolean = _serviceActive.value
        override fun cancel() = cancelStart()
        override fun cleanup() = stop()
    }

    fun serviceDestroyed() {
        backend.cleanup()
        lifecycle.serviceDestroyed()
        activeTarget = null
        _serviceActive.value = false
    }

    /** Report the actual accessibility connection; stop an opted-in session on disconnect. */
    fun setAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
        if (!connected && _session.value?.let { !it.stopped && it.uiEvents != null } == true) {
            _message.value = RecorderMessages.ACCESSIBILITY_LOST
            stop()
        }
    }

    /** Receive only content-free events from the chosen debug package during foreground capture. */
    fun observeUi(packageName: String, kind: DiagnosticUiKind) {
        val current = _session.value ?: return
        if (!_serviceActive.value || current.stopped || current.uiEvents == null ||
            current.packageName != packageName || !_accessibilityConnected.value ||
            activeTarget?.kind != DiagnosticBuildKind.DEBUGGABLE || installedTarget(packageName) != activeTarget ||
            !DiagnosticRecordingService.notificationAvailable(application)) return
        val origin = current.startedAtElapsedRealtimeMillis ?: return
        val next = current.appendUiEvent(DiagnosticUiEvent(SystemClock.elapsedRealtime() - origin, kind))
        // Periodic observations and the final stop checkpoint include the latest UI events.
        if (next !== current) _session.value = next
    }

    /** Stop without launching or modifying the target application. */
    fun stop() {
        scenarioJob?.cancel()
        scenarioJob = null
        captureLifecycleBackend.stopSimpleperf()
        val stoppedRecording = lifecycle.stop()
        if (!stoppedRecording) {
            cancelStart()
            return
        }
        pendingStart = null
        _starting.value = false
        val active = _session.value?.takeUnless { it.stopped } ?: return
        recording?.cancel()
        recording = null
        val completed = finishCalls(active).copy(stopped = true)
        captureLifecycleBackend.stopAll()
        publish(completed)
        scope.launch { archiveQuietly(completed, exported = false) }
    }

    private fun callNotes(capture: FridaCapture): List<String> =
        capture.notes() + listOfNotNull((capture.state as? CaptureState.Failed)?.let { "Capture failed: ${it.reason}" })

    /** Take the capture's final view into an active session, then end the injector off the calling thread. */
    private fun finishCalls(session: DiagnosticSession): DiagnosticSession {
        val capture = captureLifecycleBackend.takeCapture() ?: return session
        val (entries, truncated, dropped) = capture.collected()
        val notes = callNotes(capture)
        scope.launch(Dispatchers.IO) { runCatching { capture.stop() } }
        // A session the sampling limit already stopped still takes the capture's final view.
        return if (session.stopped) {
            if (session.calls == null) session else session.copy(calls = entries, callsTruncated = truncated, callsDropped = dropped, callNotes = notes)
        } else session.withCalls(entries, truncated, dropped, notes)
    }

    /**
     * Attach a metadata report explicitly supplied by a cooperating application.
     * Only a stopped, unexported session with the same claimed target can accept a report.
     * This is document intake, not attachment to or execution inside another process.
     */
    fun importTrace(uri: Uri) {
        val snapshot = _session.value?.takeIf { it.traceReport == null && RecorderRules.mayModifyStopped(it, flags()) } ?: return
        beginImport(ImportKind.TRACE)
        scope.launch {
            try {
                val report = withContext(Dispatchers.IO) {
                    val resolver = application.contentResolver
                    checkNotNull(resolver.openInputStream(uri)).use {
                        DiagnosticTraceReader.read(it, snapshot.packageName)
                    }
                }
                if (_session.value === snapshot) {
                    publish(snapshot.copy(traceReport = report))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failImport(ImportKind.TRACE, e)
            } finally {
                endImport()
            }
        }
    }

    /** Mark an import as running and forget the previous failure. */
    private fun beginImport(kind: ImportKind) {
        _importing.value = true
        _importFailed.value = false
        _importFailure.value = null
        _importKind.value = kind
    }

    private fun failImport(kind: ImportKind, error: Exception) {
        _importFailed.value = true
        _importFailure.value = ImportFailure(kind, error.message)
    }

    private fun endImport() {
        _importing.value = false
        _importKind.value = null
    }

    /** Attach an explicitly selected external profile, independent of the timed trace. */
    fun importFoldedProfile(uri: Uri) = attachStatic(ImportKind.CPU_PROFILE) { snapshot ->
        val profile = checkNotNull(application.contentResolver.openInputStream(uri)).use {
            DiagnosticFoldedProfileReader.read(it)
        }
        snapshot.copy(foldedProfile = profile)
    }

    /** Record the operator's claim of which build the imported profile came from (blank clears it). */
    fun claimProfileBuild(text: String) {
        val snapshot = _session.value?.takeIf { RecorderRules.mayModifyStopped(it, flags()) } ?: return
        snapshot.withProfileBuildClaim(text).takeIf { it !== snapshot }?.let { publish(it) }
    }

    /** Attach a supplied baseline; replacing it invalidates dependent comparison evidence. */
    fun importArtifact(uri: Uri) = attachStatic(ImportKind.BUILD_APK) { snapshot ->
        withSuppliedApk(uri, snapshot.packageName) { scratch ->
            val inventory = StaticArtifactReader.read(scratch)
            val security = MyPackageManager.inspectArchiveSecurity(pm, scratch, snapshot.packageName)
            snapshot.copy(staticArtifact = inventory.copy(
                buildFingerprint = requireNotNull(inventory.buildFingerprint).copy(security = security)
            ), staticMapping = null, comparisonCandidate = null)
        }
    }

    /**
     * Analyse every installed APK (base and splits) of the recorded package. Paths come from `pm path` and are
     * validated; each file is copied read-only into private scratch storage through root, read, and deleted.
     * Nothing is installed, modified or executed.
     */
    fun importInstalledApkSet() = attachStatic(ImportKind.INSTALLED_APK_SET) { snapshot ->
        val packageName = snapshot.packageName
        val paths = InstalledApkPaths.validate(MyPackageManager.getApkPaths(packageName))
        val scratchDir = File(application.cacheDir, "apkset")
        scratchDir.deleteRecursively()
        scratchDir.mkdirs()
        try {
            val copies = paths.map { path ->
                val name = path.substringAfterLast('/')
                val target = File(scratchDir, name)
                val quotedTarget = FridaCommands.quote(target.absolutePath)
                val result = Shell.cmd("cp ${FridaCommands.quote(path)} $quotedTarget", "chmod 644 $quotedTarget").exec()
                check(result.isSuccess) { "Could not copy $name" }
                name to target
            }
            val base = copies.single { it.first == StaticArtifactSetReader.BASE_NAME }.second
            require(pm.getPackageArchiveInfo(base.absolutePath, 0)?.packageName == packageName) { "APK package does not match" }
            val set = StaticArtifactSetReader.read(copies)
            Audit.record("static.apkset", "success", mapOf("package" to packageName, "artifacts" to set.entries.size.toString()))
            snapshot.copy(staticArtifactSet = set)
        } catch (e: Exception) {
            Audit.record("static.apkset", "failure", mapOf("package" to packageName))
            throw e
        } finally {
            scratchDir.deleteRecursively()
        }
    }

    /** Attach one normalized, bounded allocation, contention or ANR evidence document to a stopped session. */
    fun importExternalEvidence(kind: ImportKind, uri: Uri) {
        require(kind in setOf(ImportKind.ALLOCATION_EVIDENCE, ImportKind.CONTENTION_EVIDENCE, ImportKind.ANR_EVIDENCE))
        attachStatic(kind) { snapshot ->
            when (kind) {
                ImportKind.ALLOCATION_EVIDENCE -> require(snapshot.allocationEvidence == null) { "Allocation evidence cannot be replaced." }
                ImportKind.CONTENTION_EVIDENCE -> require(snapshot.contentionEvidence == null) { "Contention evidence cannot be replaced." }
                ImportKind.ANR_EVIDENCE -> require(snapshot.anrEvidence == null) { "ANR evidence cannot be replaced." }
                else -> error("Unsupported evidence kind.")
            }
            val bytes = checkNotNull(application.contentResolver.openInputStream(uri)).use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= DiagnosticExternalEvidenceReader.MAX_BYTES) { "Evidence file exceeds 1 MiB." }
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            }
            when (val imported = DiagnosticExternalEvidenceReader.read(bytes, snapshot.packageName)) {
                is ImportedDiagnosticEvidence.Allocation -> {
                    require(kind == ImportKind.ALLOCATION_EVIDENCE) { "This document contains allocation evidence, not the selected evidence type." }
                    Audit.record("evidence.import", "success", mapOf("kind" to "allocation", "source" to imported.value.source))
                    snapshot.copy(allocationEvidence = imported.value)
                }
                is ImportedDiagnosticEvidence.Contention -> {
                    require(kind == ImportKind.CONTENTION_EVIDENCE) { "This document contains contention evidence, not the selected evidence type." }
                    Audit.record("evidence.import", "success", mapOf("kind" to "contention", "source" to imported.value.source))
                    snapshot.copy(contentionEvidence = imported.value)
                }
                is ImportedDiagnosticEvidence.Anr -> {
                    require(kind == ImportKind.ANR_EVIDENCE) { "This document contains ANR evidence, not the selected evidence type." }
                    Audit.record("evidence.import", "success", mapOf("kind" to "anr", "source" to imported.value.source))
                    snapshot.copy(anrEvidence = imported.value)
                }
            }
        }
    }

    /** Attach a scenario document; the session is checked against it when exported. Replacing it is allowed. */
    fun importScenario(uri: Uri) = attachStatic(ImportKind.SCENARIO) { snapshot ->
        val bytes = checkNotNull(application.contentResolver.openInputStream(uri)).use { ScenarioReader.readBounded(it) }
        snapshot.copy(scenario = ScenarioReader.read(bytes))
    }

    /** Attach the separately built candidate without modifying the baseline or either APK. */
    fun importComparison(uri: Uri) = attachStatic(ImportKind.COMPARISON_APK) { snapshot ->
        requireNotNull(snapshot.staticArtifact?.buildFingerprint)
        withSuppliedApk(uri, snapshot.packageName) { scratch ->
            val fingerprint = StaticArtifactReader.fingerprint(scratch)
            val security = MyPackageManager.inspectArchiveSecurity(pm, scratch, snapshot.packageName)
            snapshot.copy(comparisonCandidate = fingerprint.copy(security = security))
        }
    }

    /** Remove only candidate evidence from the current unexported session. */
    fun clearComparison() {
        val snapshot = _session.value?.takeIf { it.comparisonCandidate != null && RecorderRules.mayModifyStopped(it, flags()) } ?: return
        publish(snapshot.copy(comparisonCandidate = null))
    }

    /** Shared bounded, read-only import; the temporary copy is never installed or executed. */
    private fun <T> withSuppliedApk(uri: Uri, packageName: String, read: (File) -> T): T {
        val scratch = File.createTempFile("rifling-artifact-", ".apk", application.cacheDir)
        try {
            checkNotNull(application.contentResolver.openInputStream(uri)).use {
                StaticArtifactReader.copyBounded(it, scratch)
            }
            val archive = pm.getPackageArchiveInfo(scratch.absolutePath, 0)
            require(archive?.packageName == packageName) { "APK package does not match" }
            return read(scratch)
        } finally {
            scratch.delete()
        }
    }

    /** Attach a mapping supplied by the developer. Its build association remains a claim. */
    fun importMapping(uri: Uri) = attachStatic(ImportKind.MAPPING) { snapshot ->
        requireNotNull(snapshot.staticArtifact)
        val mapping = checkNotNull(application.contentResolver.openInputStream(uri)).use {
            StaticNameMappingReader.read(it)
        }
        snapshot.copy(staticMapping = mapping)
    }

    /** Serialize static attachment with trace import and export, preserving the original on failure. */
    private fun attachStatic(kind: ImportKind, read: (DiagnosticSession) -> DiagnosticSession) {
        val snapshot = _session.value?.takeIf { RecorderRules.mayModifyStopped(it, flags()) } ?: return
        beginImport(kind)
        scope.launch {
            try {
                val next = withContext(Dispatchers.IO) { read(snapshot) }
                if (_session.value === snapshot) publish(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failImport(kind, e)
            } finally {
                endImport()
            }
        }
    }

    /** Write a completed immutable snapshot to the document selected by the operator. */
    fun export(uri: Uri) {
        val snapshot = _session.value?.takeIf { RecorderRules.mayModifyStopped(it, flags()) } ?: return
        _exporting.value = true
        _exportFailed.value = false
        _exportError.value = null
        scope.launch {
            try {
                val exportedSession = withContext(Dispatchers.IO) {
                    val resolver = application.contentResolver
                    // Both sides of the comparison are redacted, so labels agree and the stored comparison is safe to keep.
                    val result = redacted(snapshot)
                    val previous = previousArchived(snapshot)
                    val comparison = previous?.let { DiagnosticSessionComparison.compare(it, result.session, Tolerance(relative = ComparisonToleranceInput.fraction(Preferences.comparisonTolerancePercent))) }
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { stream ->
                        stream.bufferedWriter(Charsets.UTF_8).use { writer ->
                            Gson().toJson(
                                DiagnosticExport.toJson(result.session.copy(previousComparison = comparison), redaction = result.report, previous = previous),
                                writer
                            )
                        }
                    }
                    // What is served afterwards (MCP, the assistant) must be the redacted session, not the in-memory original.
                    result.session.copy(previousComparison = comparison)
                }
                publish(exportedSession, exported = true)
                archiveQuietly(exportedSession, exported = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _exportFailed.value = true
                _exportError.value = e.message
            } finally {
                _exporting.value = false
            }
        }
    }

    /**
     * Throw away the stopped, unexported recording and its recovery checkpoint, so a new recording can start. This ends the one-way
     * trap of a session that can only be left by exporting it. Refused, with the reason in [message], whenever
     * [RecorderRules.mayDiscard] says no. The audit log records the package and sample count, never content; the recovery file is
     * deleted by the checkpoint writer, and a failed deletion shows as a checkpoint failure that [retryCheckpoint] repeats.
     */
    fun discard() {
        val snapshot = _session.value
        RecorderRules.discardRefusal(snapshot, flags())?.let { _message.value = it; return }
        if (snapshot == null) return
        Audit.record("diagnostic.discard", "success",
            mapOf("package" to snapshot.packageName, "samples" to snapshot.samples.size.toString()))
        clearPending = true
        _session.value = null
        _exported.value = false
        _exportFailed.value = false
        _exportError.value = null
        _importFailed.value = false
        _importFailure.value = null
        _message.value = ""
        queueCheckpoint()
    }

    /** Forget the last message once the screen has shown it. */
    fun clearMessage() {
        _message.value = ""
    }
}
