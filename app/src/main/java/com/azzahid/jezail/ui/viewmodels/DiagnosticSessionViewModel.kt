package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        if (_exporting.value || _importing.value || recording?.isActive == true) return
        if (_session.value != null && !_exported.value) return
        val uid = installedUid(packageName)
        if (_apps.value.none { it.packageName == packageName } || uid == null) {
            _message.value = "Target is no longer an installed app."
            return
        }
        val currentGeneration = ++generation
        val started = SystemClock.elapsedRealtime()
        _session.value = DiagnosticSession(packageName, System.currentTimeMillis())
        _exported.value = false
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
                    _session.value = _session.value?.append(sample)
                    if (installedUid(packageName) != uid) {
                        _message.value = "Target is no longer an installed app."
                        break
                    }
                    if (_session.value?.stopped == false) delay(1000)
                }
            } finally {
                if (generation == currentGeneration) {
                    _session.value = _session.value?.copy(stopped = true)
                }
            }
        }
    }

    /** Stop the recording without launching or modifying the target application. */
    fun stop() {
        generation++
        recording?.cancel()
        recording = null
        _session.value = _session.value?.copy(stopped = true)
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
                    _session.value = snapshot.copy(traceReport = report)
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
                _exported.value = true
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
