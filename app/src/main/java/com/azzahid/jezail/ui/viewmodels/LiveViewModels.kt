package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.features.managers.DeviceManager
import com.azzahid.jezail.features.managers.ScreenMirrorManager
import com.azzahid.jezail.ui.model.MirrorUiState
import com.azzahid.jezail.ui.model.TerminalText
import com.azzahid.jezail.ui.model.TerminalUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The live screen, as the bridge's `/api/device/mirror` socket does: a frame from the projection when it is running, otherwise a
 * screenshot, every [INTERVAL_MS]. It stops when the screen is left ([stop]) and when the view model goes away.
 */
class MirrorViewModel : ViewModel() {
    private val _state = MutableStateFlow(MirrorUiState())
    val state: StateFlow<MirrorUiState> = _state
    private var job: Job? = null

    fun setQuality(q: Int) = _state.update { it.copy(quality = q.coerceIn(10, 100)) }
    fun setScale(s: Float) = _state.update { it.copy(scale = s.coerceIn(0.1f, 1f)) }

    fun start() {
        if (job?.isActive == true) return
        _state.update { it.copy(running = true, problem = null) }
        job = viewModelScope.launch {
            while (isActive) {
                val s = _state.value
                val bytes = if (ScreenMirrorManager.isActive) ScreenMirrorManager.latestFrame
                else withContext(Dispatchers.IO) { runCatching { DeviceManager.captureScreenshotBytes(s.quality, s.scale) }.getOrNull() }
                if (bytes != null) _state.update { it.copy(frame = bytes, frames = it.frames + 1, problem = null) }
                else _state.update { it.copy(problem = "No frame: the screen could not be captured (root is needed).") }
                delay(INTERVAL_MS)
            }
        }
    }

    fun stop() { job?.cancel(); job = null; _state.update { it.copy(running = false) } }
    override fun onCleared() { job?.cancel() }

    private companion object { const val INTERVAL_MS = 400L }
}

/**
 * A root shell, as the bridge's `/api/device/terminal` socket opens one. Each command is written to one long-lived `su` process; its
 * output is kept to the last [TerminalText.MAX_CHARS] characters. The process is destroyed when the shell is closed or this goes away.
 */
class TerminalViewModel : ViewModel() {
    private val _state = MutableStateFlow(TerminalUiState())
    val state: StateFlow<TerminalUiState> = _state
    private var process: Process? = null
    private var reader: Job? = null

    fun setCommand(text: String) = _state.update { it.copy(command = text.take(2000)) }

    fun open() {
        if (process != null) return
        viewModelScope.launch {
            val p = withContext(Dispatchers.IO) { runCatching { ProcessBuilder("su").redirectErrorStream(true).start() } }
            p.onFailure { e -> _state.update { it.copy(problem = "Could not open a root shell: ${e.message ?: e::class.java.simpleName}") } }
            p.onSuccess { proc ->
                process = proc
                _state.update { it.copy(open = true, output = "", problem = null) }
                withContext(Dispatchers.IO) {
                    proc.outputStream.write("stty -echo 2>/dev/null; PS1=''; PS2=''\necho ${TerminalText.MARKER}\$(pwd)${TerminalText.MARKER}\n".toByteArray())
                    proc.outputStream.flush()
                }
                reader = launch(Dispatchers.IO) {
                    val buf = ByteArray(4096)
                    while (isActive) {
                        val n = proc.inputStream.read(buf)
                        if (n < 0) break
                        val chunk = String(buf, 0, n)
                        _state.update {
                            val (out, cwd) = TerminalText.append(it.output, chunk)
                            it.copy(output = out, cwd = cwd ?: it.cwd)
                        }
                    }
                    _state.update { it.copy(open = false) }
                }
            }
        }
    }

    fun run() {
        val s = _state.value
        val proc = process ?: return
        if (s.command.isBlank()) return
        _state.update { it.copy(output = (it.output + "$ " + s.command + "\n").takeLast(TerminalText.MAX_CHARS), command = "") }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                proc.outputStream.write((s.command + "\necho ${TerminalText.MARKER}\$(pwd)${TerminalText.MARKER}\n").toByteArray())
                proc.outputStream.flush()
            }.onFailure { e -> _state.update { it.copy(problem = "The shell is closed: ${e.message ?: ""}", open = false) } }
        }
    }

    fun close() {
        reader?.cancel(); reader = null
        process?.destroy(); process = null
        _state.update { it.copy(open = false) }
    }

    override fun onCleared() = close()
}
