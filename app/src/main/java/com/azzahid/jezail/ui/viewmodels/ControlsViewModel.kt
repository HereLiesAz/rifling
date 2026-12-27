package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.api.routes.buildAmCommand
import com.azzahid.jezail.core.api.routes.executeAmCommand
import com.azzahid.jezail.features.managers.DeviceManager
import com.azzahid.jezail.ui.model.ControlsUiState
import com.azzahid.jezail.ui.model.IntentFields
import com.azzahid.jezail.ui.model.IntentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Remote controls: hardware keys, typed text, clipboard, screenshot and intents, through [DeviceManager] and the bridge's intent builder. */
class ControlsViewModel : ViewModel() {
    private val _state = MutableStateFlow(ControlsUiState())
    val state: StateFlow<ControlsUiState> = _state

    fun edit(f: (ControlsUiState) -> ControlsUiState) = _state.update(f)

    fun key(name: String) {
        val press: () -> Boolean = when (name) {
            "Home" -> DeviceManager::pressHomeKey
            "Back" -> DeviceManager::pressBackKey
            "Menu" -> DeviceManager::pressMenuKey
            "Recent" -> DeviceManager::pressRecentAppsKey
            "Power" -> DeviceManager::pressPowerKey
            "Volume up" -> DeviceManager::pressVolumeUpKey
            "Volume down" -> DeviceManager::pressVolumeDownKey
            "Mute" -> DeviceManager::pressVolumeeMuteKey
            else -> return
        }
        act("Pressed $name.", "Could not press $name", press)
    }

    fun sendKeycode() {
        val code = _state.value.keycode.toIntOrNull()
        if (code == null || code !in 0..400) { _state.update { it.copy(problem = "A key code is a number from 0 to 400.", done = null) }; return }
        act("Sent key code $code.", "Could not send key code $code") { DeviceManager.sendKeyCode(code) }
    }

    fun type() { val t = _state.value.text; if (t.isNotEmpty()) act("Typed ${t.length} characters.", "Could not type the text") { DeviceManager.inputText(t) } }

    fun readClipboard() {
        viewModelScope.launch {
            val text = runCatching { DeviceManager.getClipboard() }.getOrNull()
            _state.update { it.copy(clipboard = text.orEmpty(), done = if (text == null) null else "Clipboard read.", problem = if (text == null) "The clipboard is empty or not readable." else null) }
        }
    }

    fun writeClipboard() { val t = _state.value.clipboard; act("Clipboard set.", "Could not set the clipboard") { DeviceManager.setClipboard("rifling", t); true } }
    fun clearClipboard() = act("Clipboard cleared.", "Could not clear the clipboard") { DeviceManager.clearClipboard(); true }

    fun screenshot() {
        viewModelScope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { DeviceManager.captureScreenshotBytes(quality = 80, scale = 0.6f) }.getOrNull() }
            _state.update { it.copy(shot = bytes, problem = if (bytes == null) "Could not capture the screen." else null, done = if (bytes != null) "Screenshot taken." else null) }
        }
    }

    fun sendIntent() {
        val s = _state.value
        val map = IntentFields.toMap(s)
        if (map.isEmpty()) { _state.update { it.copy(problem = "Give the intent an action, a package or data.", done = null) }; return }
        viewModelScope.launch {
            val (ok, out) = executeAmCommand(buildAmCommand(s.kind.command, map))
            _state.update { it.copy(output = out.take(4000), done = if (ok) "Sent." else null, problem = if (ok) null else "The intent failed. See the output.") }
        }
    }

    private fun act(ok: String, bad: String, block: () -> Boolean) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) { runCatching(block).getOrDefault(false) }
            _state.update { it.copy(done = if (success) ok else null, problem = if (success) null else "$bad.") }
        }
    }
}
