package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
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
    private var recording: Job? = null
    private var generation = 0L

    private fun isDebuggable(packageName: String): Boolean =
        runCatching {
            pm.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        }.getOrDefault(false)

    /** Reuse the installed-app inventory, limiting selection to debug builds. */
    fun refresh() {
        if (_loading.value) return
        _loading.value = true
        _message.value = ""
        viewModelScope.launch {
            try {
                _apps.value = withContext(Dispatchers.IO) {
                    MyPackageManager.getAllInstalledApps(getApplication<Application>())
                        .filter { isDebuggable(it.packageName) }
                        .sortedBy { it.name.lowercase() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not load installed debug apps."
            } finally {
                _loading.value = false
            }
        }
    }

    /**
     * Start explicit recording for an installed debug build. An existing recording cannot be
     * replaced until a completed snapshot has been successfully exported.
     */
    fun start(packageName: String) {
        if (_exporting.value || recording?.isActive == true) return
        if (_session.value != null && !_exported.value) return
        if (_apps.value.none { it.packageName == packageName } || !isDebuggable(packageName)) {
            _message.value = "Target is no longer an installed debug app."
            return
        }
        val currentGeneration = ++generation
        val started = SystemClock.elapsedRealtime()
        _session.value = DiagnosticSession(packageName, System.currentTimeMillis())
        _exported.value = false
        _exportFailed.value = false
        _message.value = ""
        recording = viewModelScope.launch {
            try {
                while (generation == currentGeneration && _session.value?.stopped == false) {
                    val names = withContext(Dispatchers.IO) {
                        if (!isDebuggable(packageName)) null
                        else runCatching {
                            MyPackageManager.getRunningPackageNames(requireSuccess = true)
                        }.getOrNull()
                    }
                    if (generation != currentGeneration || _session.value?.stopped != false) break
                    val sample = DiagnosticSample(
                        SystemClock.elapsedRealtime() - started,
                        DiagnosticSession.classify(packageName, names)
                    )
                    _session.value = _session.value?.append(sample)
                    if (!isDebuggable(packageName)) {
                        _message.value = "Target is no longer an installed debug app."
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

    /** Write a completed immutable snapshot to the document selected by the operator. */
    fun export(uri: Uri) {
        val snapshot = _session.value?.takeIf { it.stopped } ?: return
        if (_exporting.value || _exported.value) return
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
