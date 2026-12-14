package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.data.DiagnosticCheckpoint
import com.azzahid.jezail.core.data.DiagnosticCheckpointStore
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTraceReader
import com.azzahid.jezail.core.data.models.SimplePackageInfo
import com.azzahid.jezail.features.managers.MyPackageManager
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Local process diagnostics. No injection, private data reads or remote submission. */
class DiagnosticSessionViewModel(application: Application) : AndroidViewModel(application) {
    private val pm = application.packageManager
    private val _apps = MutableStateFlow<List<SimplePackageInfo>>(emptyList())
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
    private val _importing = MutableStateFlow(false)
    val importing = _importing.asStateFlow()
    private val _importFailed = MutableStateFlow(false)
    val importFailed = _importFailed.asStateFlow()
    private var recording: Job? = null
    private var generation = 0L

    private val store = DiagnosticCheckpointStore(File(application.noBackupFilesDir, "diagnostic-session.json"))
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
    private data class CheckpointRequest(val revision: Long, val checkpoint: DiagnosticCheckpoint)
    private val checkpoints = Channel<CheckpointRequest>(Channel.CONFLATED)

    init {
        // A single writer preserves order. Rapid updates may coalesce to the latest snapshot.
        viewModelScope.launch {
            for (request in checkpoints) {
                val succeeded = try {
                    withContext(Dispatchers.IO) { store.write(request.checkpoint) }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (request.revision == checkpointRevision) {
                    _saving.value = false
                    _checkpointFailed.value = !succeeded
                }
            }
        }
        restoreCheckpoint()
    }

    /** Restore without resuming target observation or destroying a failed recovery file. */
    fun restoreCheckpoint() {
        if (restoreJob?.isActive == true || (!_restoring.value && !_restoreFailed.value)) return
        _restoring.value = true
        _restoreFailed.value = false
        restoreJob = viewModelScope.launch {
            try {
                val original = withContext(Dispatchers.IO) { store.read() }
                if (original != null) {
                    val recovered = original.recovered()
                    _session.value = recovered.session
                    _exported.value = recovered.exported
                    if (recovered != original) queueCheckpoint()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _restoreFailed.value = true
            } finally {
                _restoring.value = false
            }
        }
    }

    /** Publish a complete state transition, then queue its private checkpoint. */
    private fun publish(session: DiagnosticSession, exported: Boolean = false) {
        _session.value = session
        _exported.value = exported
        queueCheckpoint()
    }

    /** Retry the latest in-memory snapshot; never discard an unreadable recovery file. */
    fun retryCheckpoint() {
        if (!_restoring.value && !_restoreFailed.value && !_saving.value) queueCheckpoint()
    }

    private fun queueCheckpoint() {
        val session = _session.value ?: return
        val revision = ++checkpointRevision
        _saving.value = true
        val queued = checkpoints.trySend(
            CheckpointRequest(revision, DiagnosticCheckpoint(session = session, exported = _exported.value))
        ).isSuccess
        if (!queued) {
            _saving.value = false
            _checkpointFailed.value = true
        }
    }

    private fun installedUid(packageName: String): Int? =
        runCatching { pm.getApplicationInfo(packageName, 0).uid }.getOrNull()

    /** Reuse the installed-app inventory without excluding release or system apps. */
    fun refresh() {
        if (_loading.value) return
        _loading.value = true
        _message.value = ""
        viewModelScope.launch {
            try {
                _apps.value = withContext(Dispatchers.IO) {
                    MyPackageManager.getAllInstalledApps(getApplication<Application>())
                        .sortedBy { it.name.lowercase() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not load installed apps."
            } finally {
                _loading.value = false
            }
        }
    }

    /**
     * Start explicit recording for an installed app. An existing recording cannot be
     * replaced until a completed snapshot has been successfully exported.
     */
    fun start(packageName: String) {
        if (_restoring.value || _restoreFailed.value || _saving.value || _checkpointFailed.value) return
        if (_exporting.value || _importing.value || recording?.isActive == true) return
        if (_session.value != null && !_exported.value) return
        val uid = installedUid(packageName)
        if (_apps.value.none { it.packageName == packageName } || uid == null) {
            _message.value = "Target is no longer an installed app."
            return
        }
        val currentGeneration = ++generation
        val started = SystemClock.elapsedRealtime()
        publish(DiagnosticSession(packageName, System.currentTimeMillis()))
        _exportFailed.value = false
        _importFailed.value = false
        _message.value = ""
        recording = viewModelScope.launch {
            try {
                while (generation == currentGeneration && _session.value?.stopped == false) {
                    val queryStarted = SystemClock.elapsedRealtime()
                    val processes = withContext(Dispatchers.IO) {
                        if (installedUid(packageName) != uid) null
                        else runCatching {
                            MyPackageManager.getDiagnosticProcessSnapshot(packageName, uid)
                        }.getOrNull()
                    }
                    if (generation != currentGeneration || _session.value?.stopped != false) break
                    val sample = DiagnosticSample(
                        SystemClock.elapsedRealtime() - started,
                        DiagnosticSession.classify(packageName, processes?.processes?.map { it.name }?.toSet()),
                        SystemClock.elapsedRealtime() - queryStarted,
                        processSnapshot = processes
                    )
                    _session.value?.append(sample)?.let { publish(it) }
                    if (installedUid(packageName) != uid) {
                        _message.value = "Target is no longer an installed app."
                        break
                    }
                    if (_session.value?.stopped == false) delay(1000)
                }
            } finally {
                if (generation == currentGeneration) {
                    _session.value?.takeUnless { it.stopped }?.let { publish(it.copy(stopped = true)) }
                }
            }
        }
    }

    /** Stop the recording without launching or modifying the target application. */
    fun stop() {
        val active = _session.value?.takeUnless { it.stopped } ?: return
        generation++
        recording?.cancel()
        recording = null
        publish(active.copy(stopped = true))
    }

    /**
     * Attach a metadata report explicitly supplied by a cooperating application.
     * Only a stopped, unexported session with the same claimed target can accept a report.
     * This is document intake, not attachment to or execution inside another process.
     */
    fun importTrace(uri: Uri) {
        val snapshot = _session.value?.takeIf { it.stopped && it.traceReport == null } ?: return
        if (_exported.value || _exporting.value || _importing.value) return
        _importing.value = true
        _importFailed.value = false
        viewModelScope.launch {
            try {
                val report = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    checkNotNull(resolver.openInputStream(uri)).use {
                        DiagnosticTraceReader.read(it, snapshot.packageName)
                    }
                }
                if (_session.value === snapshot) {
                    publish(snapshot.copy(traceReport = report))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _importFailed.value = true
            } finally {
                _importing.value = false
            }
        }
    }

    /** Write a completed immutable snapshot to the document selected by the operator. */
    fun export(uri: Uri) {
        val snapshot = _session.value?.takeIf { it.stopped } ?: return
        if (_exporting.value || _importing.value || _exported.value) return
        _exporting.value = true
        _exportFailed.value = false
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { stream ->
                        stream.bufferedWriter(Charsets.UTF_8).use { it.write(Gson().toJson(snapshot)) }
                    }
                }
                publish(snapshot, exported = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _exportFailed.value = true
            } finally {
                _exporting.value = false
            }
        }
    }
}
