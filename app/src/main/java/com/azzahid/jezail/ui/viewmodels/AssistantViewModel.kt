package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.assistant.AssistantChatClient
import com.azzahid.jezail.core.assistant.AzphaltModel
import com.azzahid.jezail.core.assistant.AzphaltModelReader
import com.azzahid.jezail.core.services.DiagnosticRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Session-only UI state. No selected package, prompts, reply or credentials are persisted. */
internal data class AssistantState(
    val model: AzphaltModel? = null,
    val busy: Boolean = false,
    val reply: String? = null,
    val error: String? = null,
    val preview: String? = null
)

/** Native assistant with explicit store selection and one user-initiated text request at a time. */
internal class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(AssistantState())
    val state = _state.asStateFlow()
    private var operation: Job? = null

    /** Accept the granted content URI only, and never run any setup script from the package. */
    fun acquire(uri: Uri?, id: String?, version: String?, entitlement: String?) {
        if (_state.value.busy) return
        _state.value = AssistantState(busy = true)
        operation = viewModelScope.launch {
            try {
                require(uri?.scheme == "content")
                require(entitlement.isNullOrEmpty()) { "Paid model entitlement verification is not implemented" }
                val model = withContext(Dispatchers.IO) {
                    checkNotNull(getApplication<Application>().contentResolver.openInputStream(requireNotNull(uri))).use {
                        AzphaltModelReader.read(it, id, version)
                    }
                }
                _state.value = AssistantState(model = model)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = AssistantState(error =
                    "Package rejected or unsupported. Select a signed LFM3-1.7B Uncensored direct-chat package; sandbox-only weights and paid packages are not supported.")
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    /** Generate a local preview using the same exported-evidence summary as MCP. No network. */
    fun preparePreview() {
        if (_state.value.busy || _state.value.model == null) return
        _state.value = _state.value.copy(busy = true, preview = null, error = null)
        operation = viewModelScope.launch {
            try {
                val snapshot = DiagnosticRecorder.get(getApplication()).exportedSnapshot()
                    ?: error("Export a stopped diagnostic report first")
                val result = withContext(Dispatchers.Default) {
                    McpDiagnosticProtocol.handle(
                        """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_summary","arguments":{}}}"""
                    ) { snapshot }
                }
                val preview = requireNotNull(result?.get("result")?.jsonObject?.get("structuredContent")).toString()
                require(preview.length <= 8192)
                _state.value = _state.value.copy(busy = false, preview = preview)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = _state.value.copy(busy = false, error = "No eligible exported diagnostic summary.")
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    fun clearPreview() {
        if (!_state.value.busy) _state.value = _state.value.copy(preview = null)
    }

    /** The send button is the only path to the model; it displays the destination and preview. */
    fun send(url: String, key: String, prompt: String) {
        val current = _state.value
        val model = current.model ?: return
        if (current.busy) return
        _state.value = current.copy(busy = true, reply = null, error = null)
        operation = viewModelScope.launch {
            try {
                val reply = AssistantChatClient.complete(model, url, key, prompt, current.preview)
                _state.value = _state.value.copy(busy = false, reply = reply)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = _state.value.copy(busy = false, error = "Model request failed. Check the selected endpoint and credentials.")
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    /** Discard a pending response. An already transmitted prompt cannot be recalled. */
    fun cancel() {
        if (!_state.value.busy) return
        operation?.cancel()
        _state.value = _state.value.copy(error = "Cancelling locally. Already transmitted prompts cannot be recalled.")
    }

    /** Forget the selected connection and all in-memory evidence and output. */
    fun clear() {
        if (_state.value.busy) return
        _state.value = AssistantState()
    }
}
