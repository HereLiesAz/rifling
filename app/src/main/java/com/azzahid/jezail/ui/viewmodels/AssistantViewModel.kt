package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.assistant.ActionApprovals
import com.azzahid.jezail.core.assistant.ActionProposals
import com.azzahid.jezail.core.assistant.ApprovedAction
import com.azzahid.jezail.core.assistant.AssistantChatClient
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.assistant.FindingsParser
import com.azzahid.jezail.core.assistant.FindingsResult
import com.azzahid.jezail.core.assistant.PreviewBuilder
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.assistant.AzphaltModel
import com.azzahid.jezail.core.assistant.AzphaltModelReader
import com.azzahid.jezail.core.assistant.LocalModelStore
import com.azzahid.jezail.core.assistant.LocalInference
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
    val preview: String? = null,
    val localReady: Boolean = false,
    /** Findings the model proposed, kept only where they cite a real report row. */
    val findings: FindingsResult? = null,
    /** Actions the model suggested for owned debug targets. Suggestions only: nothing runs until the operator approves. */
    val proposals: List<ActionApprovals.Pending> = emptyList(),
    val actionResult: String? = null
)

/** Native assistant with explicit store selection and one user-initiated text request at a time. */
internal class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(AssistantState())
    val state = _state.asStateFlow()
    private var operation: Job? = null
    /** The exported report the current preview was built from; findings are checked against it. */
    private var evidenceSession: DiagnosticSession? = null
    private val approvals = ActionApprovals()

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
                val ready = model.local?.let { LocalModelStore.verified(getApplication(), it) != null } ?: false
                _state.value = AssistantState(model = model, localReady = ready)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = AssistantState(error =
                    "Package rejected or unsupported. Select a signed LFM3-1.7B Uncensored model asset or direct-chat package; paid and sandbox-only packages are not supported.")
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    /** Explicitly install the signed asset; the model license is displayed before this action. */
    fun installLocal() {
        val current = _state.value
        val asset = current.model?.local ?: return
        if (current.busy) return
        _state.value = current.copy(busy = true, error = null, localReady = false)
        operation = viewModelScope.launch {
            try {
                LocalModelStore.install(getApplication(), asset)
                _state.value = _state.value.copy(localReady = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = _state.value.copy(error = "Local model installation failed: check storage, network and signed checksum.")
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
                val summary = requireNotNull(result?.get("result")?.jsonObject?.get("structuredContent"))
                val preview = PreviewBuilder.build(summary, snapshot)
                evidenceSession = snapshot
                _state.value = _state.value.copy(busy = false, preview = preview, findings = null)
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
        if (!_state.value.busy) {
            evidenceSession = null
            _state.value = _state.value.copy(preview = null, findings = null)
        }
    }

    /** The send button is the only path to the model; it displays the destination and preview. */
    /** Ask for structured findings about the attached evidence; the reply is checked against the report. */
    fun askFindings(url: String, key: String) {
        if (_state.value.preview == null || evidenceSession == null) return
        send(url, key, FINDINGS_PROMPT, parseFindings = true)
    }

    /** Ask the model to suggest diagnostic actions. They are shown for approval; none runs by itself. */
    fun askActions(url: String, key: String) {
        send(url, key, ACTIONS_PROMPT, parseActions = true)
    }

    /** Run exactly the action the operator approved: one-shot, expiring and bound to what was displayed. */
    fun approveAction(id: String, shownFingerprint: String) {
        val action = approvals.approve(id, shownFingerprint)
        _state.value = _state.value.copy(proposals = _state.value.proposals.filterNot { it.id == id })
        if (action == null) {
            Audit.record("assistant.action", "refused")
            _state.value = _state.value.copy(actionResult = "That suggestion expired or no longer matches; nothing was run.")
            return
        }
        val recorder = DiagnosticRecorder.get(getApplication())
        val message = when (action) {
            is ApprovedAction.StartRecording -> {
                recorder.start(action.packageName, action.captureUi, action.captureLogcat)
                "Requested a recording of ${action.packageName}; the recording screen shows whether it started."
            }
            is ApprovedAction.AnalyzeInstalledApks -> {
                if (recorder.session.value?.takeIf { it.stopped }?.packageName == action.packageName) {
                    recorder.importInstalledApkSet()
                    "Started the installed-APK analysis for ${action.packageName}."
                } else "Not run: it needs a completed, unexported session of ${action.packageName}."
            }
        }
        Audit.record("assistant.action", "approved", mapOf("type" to action::class.simpleName, "package" to action.packageName))
        _state.value = _state.value.copy(actionResult = message)
    }

    fun dismissAction(id: String) {
        approvals.reject(id)
        _state.value = _state.value.copy(proposals = _state.value.proposals.filterNot { it.id == id })
    }

    fun send(url: String, key: String, prompt: String, parseFindings: Boolean = false, parseActions: Boolean = false) {
        val current = _state.value
        val model = current.model ?: return
        if (current.busy || (model.local != null && !current.localReady)) return
        _state.value = current.copy(busy = true, reply = null, error = null)
        operation = viewModelScope.launch {
            try {
                val reply = if (model.local != null) LocalInference.complete(getApplication(), model, prompt, current.preview)
                    else AssistantChatClient.complete(model, url, key, prompt, current.preview)
                val checked = if (parseFindings) evidenceSession?.let { FindingsParser.parse(reply, it) } else null
                val suggested = if (parseActions) {
                    val owned = DiagnosticRecorder.get(getApplication()).apps.value
                        .filter { it.buildKind == DiagnosticBuildKind.DEBUGGABLE }.map { it.app.packageName }.toSet()
                    ActionProposals.parse(reply, owned).actions.map { approvals.propose(it) }
                } else emptyList()
                _state.value = _state.value.copy(
                    busy = false, reply = reply, findings = checked,
                    proposals = suggested, actionResult = null
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = _state.value.copy(busy = false, error = if (model.local != null) "Local inference failed. Check model compatibility, context size and device memory." else "Model request failed. Check the selected endpoint and credentials.")
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    /** Discard a pending response. An already transmitted prompt cannot be recalled. */
    fun cancel() {
        if (!_state.value.busy) return
        operation?.cancel()
        _state.value = _state.value.copy(error = if (_state.value.model?.local != null) "Cancelling local operation." else "Cancelling locally. Already transmitted prompts cannot be recalled.")
    }

    /** Forget the selected connection and all in-memory evidence and output. */
    fun clear() {
        if (_state.value.busy) return
        evidenceSession = null
        _state.value = AssistantState()
    }

    companion object {
        const val ACTIONS_PROMPT = "Suggest up to 3 diagnostic actions for the app in the evidence. Reply with only this JSON and nothing else: " +
            "{\"actions\":[{\"type\":\"start_recording\",\"package\":\"<package>\",\"ui\":false,\"logcat\":false}," +
            "{\"type\":\"analyze_installed_apks\",\"package\":\"<package>\"}]}. " +
            "Use only the package named in the evidence. You cannot run anything; the operator decides."

        const val FINDINGS_PROMPT = "List up to 5 findings about the evidence rows shown. Reply with only this JSON and nothing else: " +
            "{\"findings\":[{\"claim\":\"one sentence\",\"section\":\"<section of a shown row>\",\"index\":<index of that row>," +
            "\"confidence\":\"low|medium|high\",\"limitation\":\"what this evidence does not show\"}]}. " +
            "Cite only rows that appear in the evidence, and state a limitation for every finding."
    }
}
