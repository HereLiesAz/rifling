package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.features.managers.DeviceManager
import com.azzahid.jezail.ui.model.DeviceGroup
import com.azzahid.jezail.ui.model.DeviceRows
import com.azzahid.jezail.ui.model.DeviceSection
import com.azzahid.jezail.ui.model.DeviceUiState
import com.azzahid.jezail.ui.model.LogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Device destination's state. Every read goes through [DeviceManager], the same code the bridge's routes call, so the app shows
 * exactly what the web interface shows. A read that fails becomes [DeviceUiState.problem]; none fails silently.
 */
class DeviceViewModel : ViewModel() {
    private val _state = MutableStateFlow(DeviceUiState())
    val state: StateFlow<DeviceUiState> = _state

    fun select(section: DeviceSection) {
        if (section != DeviceSection.Logs) stopLive()
        _state.update { it.copy(section = section, problem = null, done = null) }
        refresh()
    }

    fun setBuffer(buffer: LogBuffer) { stopLive(); _state.update { it.copy(buffer = buffer) }; refresh() }

    private var liveJob: kotlinx.coroutines.Job? = null
    private var liveProcess: Process? = null

    /** Streams the selected buffer as the bridge's `/api/device/logs/live` socket does, keeping the newest [com.azzahid.jezail.ui.model.LiveLog.MAX_LINES] lines. */
    fun startLive() {
        if (liveJob?.isActive == true) return
        val s = _state.value
        val name = s.buffer.name.lowercase()
        _state.update { it.copy(live = true, lines = emptyList(), problem = null) }
        liveJob = viewModelScope.launch(Dispatchers.IO) {
            val proc = runCatching { DeviceManager.startLogcatProcess(name, s.filter.ifBlank { null }) }
            proc.onFailure { e -> _state.update { it.copy(live = false, problem = "Could not stream the log: ${e.message ?: e::class.java.simpleName}") } }
            proc.onSuccess { p ->
                liveProcess = p
                try {
                    p.inputStream.bufferedReader().useLines { seq ->
                        for (line in seq) {
                            if (!kotlinx.coroutines.currentCoroutineContext().isActive) break
                            _state.update { it.copy(lines = com.azzahid.jezail.ui.model.LiveLog.append(it.lines, line)) }
                        }
                    }
                } finally {
                    p.destroy()
                    _state.update { it.copy(live = false) }
                }
            }
        }
    }

    fun stopLive() { liveProcess?.destroy(); liveProcess = null; liveJob?.cancel(); liveJob = null; _state.update { it.copy(live = false) } }
    override fun onCleared() { stopLive() }
    fun setFilter(text: String) { _state.update { it.copy(filter = text.take(80)) } }

    fun refresh() {
        val s = _state.value
        _state.update { it.copy(loading = true, problem = null) }
        viewModelScope.launch {
            val next = runCatching { withContext(Dispatchers.IO) { load(s) } }
            _state.update { cur ->
                next.fold(
                    { it(cur).copy(loading = false) },
                    { cur.copy(loading = false, problem = "Could not read ${s.section.label.lowercase()}: ${it.message ?: it::class.java.simpleName}") },
                )
            }
        }
    }

    private fun load(s: DeviceUiState): (DeviceUiState) -> DeviceUiState = when (s.section) {
        DeviceSection.Info -> {
            val groups = listOf(
                DeviceGroup("Device", DeviceRows.flatten(DeviceManager.getDeviceInfo())),
                DeviceGroup("Build", DeviceRows.flatten(DeviceManager.getDeviceBuildInfo())),
                DeviceGroup("SELinux", listOf("mode" to DeviceManager.getSELinuxStatus())),
                DeviceGroup("Battery", DeviceRows.flatten(DeviceManager.getBatteryInfo())),
                DeviceGroup("CPU", DeviceRows.flatten(DeviceManager.getCpuInfo())),
                DeviceGroup("Memory", DeviceRows.flatten(DeviceManager.getRamInfo())),
                DeviceGroup("Storage", DeviceRows.flatten(DeviceManager.getStorageInfo())),
                DeviceGroup("Network", DeviceRows.flatten(DeviceManager.getNetworkInfo())),
            )
            patch { it.copy(groups = groups) }
        }
        DeviceSection.Logs -> {
            val filter = s.filter.ifBlank { null }
            val lines = when (s.buffer) {
                LogBuffer.Main -> DeviceManager.getMainLogs(200, filter)
                LogBuffer.System -> DeviceManager.getSystemLogs(200, filter)
                LogBuffer.Kernel -> DeviceManager.getKernelLogs(200, filter)
                LogBuffer.Radio -> DeviceManager.getRadioLogs(200, filter)
                LogBuffer.Crash -> DeviceManager.getCrashLogs(200, filter)
                LogBuffer.Events -> DeviceManager.getEventsLogs(200, filter)
            }
            patch { it.copy(lines = lines) }
        }
        DeviceSection.Files, DeviceSection.Packages, DeviceSection.AppData, DeviceSection.Certs, DeviceSection.Controls, DeviceSection.Frida, DeviceSection.Mirror, DeviceSection.Terminal -> patch { it }
        DeviceSection.Processes -> {
            val rows = DeviceRows.processes(DeviceManager.getRunningProcesses())
            patch { it.copy(processes = rows) }
        }
        DeviceSection.System -> {
            val groups = listOf(
                DeviceGroup("Proxy", DeviceRows.flatten(DeviceManager.getProxy())),
                DeviceGroup("DNS", DeviceRows.flatten(DeviceManager.getDnsConfig())),
                DeviceGroup("Environment", DeviceManager.getEnvironmentVariables().toSortedMap().map { it.key to it.value }),
                DeviceGroup("Properties", DeviceManager.getAllSystemProperties().toSortedMap().map { it.key to it.value }),
            )
            patch { it.copy(groups = groups) }
        }
    }

    fun setProxy(host: String, port: String) {
        val p = port.toIntOrNull()
        if (host.isBlank() || p == null || p !in 1..65535) { _state.update { it.copy(problem = "Enter a host and a port from 1 to 65535.", done = null) }; return }
        act("Proxy set to $host:$p.", "Could not set the proxy") { DeviceManager.setProxy(host.trim(), p); true }
    }

    fun clearProxy() = act("Proxy cleared.", "Could not clear the proxy") { DeviceManager.clearProxy(); true }

    fun setDns(primary: String, secondary: String) {
        if (primary.isBlank()) { _state.update { it.copy(problem = "Enter a primary DNS address.", done = null) }; return }
        act("DNS set.", "Could not set DNS") { DeviceManager.setDns(primary.trim(), secondary.trim().ifEmpty { null }); true }
    }

    fun clearDns() = act("DNS cleared.", "Could not clear DNS") { DeviceManager.clearDns(); true }

    /** A system property is changed through the same `setprop` the bridge uses; the key is limited to the characters properties allow. */
    fun setProperty(key: String, value: String) {
        if (!key.matches(Regex("[A-Za-z0-9_.-]{1,92}"))) { _state.update { it.copy(problem = "A property name is letters, digits, dots, dashes and underscores.", done = null) }; return }
        act("Set $key.", "Could not set $key") { DeviceManager.setSystemProperty(key, value) }
    }

    private fun patch(f: (DeviceUiState) -> DeviceUiState) = f

    fun clearLogs() = act("Logs cleared.", "Could not clear the logs.") { DeviceManager.clearLogs("all") }
    fun kill(pid: Int) = act("Stopped process $pid.", "Could not stop process $pid.") { DeviceManager.killProcess(pid) }
    fun toggleSelinux(enforcing: Boolean) =
        act("SELinux is now ${if (enforcing) "enforcing" else "permissive"}.", "Could not change SELinux.") { DeviceManager.setSELinuxMode(enforcing) }

    private fun act(ok: String, bad: String, run: () -> Boolean) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) { runCatching(run).getOrDefault(false) }
            _state.update { it.copy(done = if (success) ok else null, problem = if (success) null else bad) }
            if (success) refresh()
        }
    }
}
