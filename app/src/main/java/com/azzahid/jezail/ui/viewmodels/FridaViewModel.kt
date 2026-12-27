package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.JezailApp
import com.azzahid.jezail.core.api.routes.fridaRouteMutex
import com.azzahid.jezail.features.managers.FridaManager
import com.azzahid.jezail.ui.model.FridaUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The Frida server's lifecycle, through [FridaManager] and under the same lock the bridge's `/api/frida` routes take. */
class FridaViewModel : ViewModel() {
    private val _state = MutableStateFlow(FridaUiState())
    val state: StateFlow<FridaUiState> = _state

    fun refresh() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { FridaManager.getStatus() to FridaManager.getInfo() } }
                .onSuccess { (st, info) ->
                    _state.update {
                        it.copy(
                            running = st["isRunning"] == true, port = st["port"]?.toString().orEmpty(), version = st["version"]?.toString().orEmpty(),
                            installPath = info["installPath"]?.toString().orEmpty(),
                        )
                    }
                }
                .onFailure { e -> _state.update { it.copy(problem = "Could not read Frida's state: ${e.message ?: e::class.java.simpleName}") } }
        }
    }

    fun start() = act("Starting Frida…", "Frida is running.", "Could not start Frida") { FridaManager.start() }
    fun stop() = act("Stopping Frida…", "Frida is stopped.", "Could not stop Frida") { check(FridaManager.stop()) { "It did not stop" } }
    fun install() = act("Installing Frida (downloads and verifies the pinned build)…", "Frida is installed.", "Could not install Frida") { FridaManager.install(JezailApp.appContext) }
    fun update() = act("Updating Frida…", "Frida is up to date.", "Could not update Frida") { FridaManager.updateToLatest(JezailApp.appContext) }

    private fun act(busy: String, ok: String, bad: String, block: suspend () -> Unit) {
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = busy, problem = null, done = null) }
        viewModelScope.launch {
            val r = runCatching { fridaRouteMutex.withLock { withContext(Dispatchers.IO) { block() } } }
            _state.update { it.copy(busy = null, done = if (r.isSuccess) ok else null, problem = r.exceptionOrNull()?.let { e -> "$bad: ${e.message ?: e::class.java.simpleName}" }) }
            refresh()
        }
    }
}
