package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.assistant.ActionApprovals
import com.azzahid.jezail.core.assistant.ActionProposals
import com.azzahid.jezail.core.assistant.AgentApkSummary
import com.azzahid.jezail.core.assistant.AgentPatchCatalogSummary
import com.azzahid.jezail.core.assistant.AgentLoop
import com.azzahid.jezail.core.assistant.AgentMessage
import com.azzahid.jezail.core.assistant.AgentModel
import com.azzahid.jezail.core.assistant.AgentProgress
import com.azzahid.jezail.core.assistant.AgentToolCall
import com.azzahid.jezail.core.assistant.AgentToolExecutor
import com.azzahid.jezail.core.assistant.AgentToolRegistry
import com.azzahid.jezail.core.assistant.AgentMcpToolAdapter
import com.azzahid.jezail.core.assistant.ApprovedAction
import com.azzahid.jezail.core.assistant.AssistantChatClient
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.assistant.FindingsParser
import com.azzahid.jezail.core.assistant.FindingsResult
import com.azzahid.jezail.core.assistant.PreviewBuilder
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.assistant.AzphaltModel
import com.azzahid.jezail.core.assistant.AzphaltModelReader
import com.azzahid.jezail.core.assistant.AzphaltRepository
import com.azzahid.jezail.core.assistant.LocalModelStore
import com.azzahid.jezail.core.assistant.LocalInference
import com.azzahid.jezail.features.managers.MyPackageManager
import com.azzahid.jezail.core.services.DiagnosticRecorder
import com.azzahid.jezail.core.services.RecorderFlags
import com.azzahid.jezail.core.services.RecorderRules
import com.azzahid.jezail.ui.app.AssistantFailureText
import com.azzahid.jezail.ui.app.AssistantNotice
import com.azzahid.jezail.ui.app.AssistantRequestKind
import com.azzahid.jezail.ui.app.AssistantUiMapper
import com.azzahid.jezail.ui.model.UiMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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
    val actionResult: String? = null,
    /** The weights are downloading ([busy] is set too); only the download should look busy then. */
    val installing: Boolean = false,
    /** How far the weights download has got, 0 to 1; null before it starts or when the size is unknown. */
    val installProgress: Float? = null,
    /** What the reply is the answer to, so the screen can introduce it in words. */
    val request: AssistantRequestKind = AssistantRequestKind.Prompt,
    /** How many actions the last request suggested and how many were dropped; [proposals] shrinks as they are decided or expire. */
    val actionsSuggested: Int = 0,
    val actionsRejected: Int = 0,
    /** The next message for the notice slot, until the route reports it shown. Holds no credential or address. */
    val notice: AssistantNotice? = null,
    val agentStatus: String? = null,
    val agentSteps: List<String> = emptyList(),
    val modelPackages: List<AzphaltRepository.ModelPackage> = emptyList(),
    val loadingCatalog: Boolean = false,
)

/** Native assistant with explicit store selection and one user-initiated text request at a time. */
internal class AssistantViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(AssistantState())
    val state = _state.asStateFlow()
    private var operation: Job? = null
    /** The exported report the current preview was built from; findings are checked against it. */
    private var evidenceSession: DiagnosticSession? = null
    // The approval window is the one the screen counts down.
    private val approvals = ActionApprovals(ttlMillis = AssistantUiMapper.PROPOSAL_WINDOW_SECONDS * 1000L)
    private var noticeSeq = 0L

    /** An exported recording exists that the assistant may read, by the recorder's own admission rule. */
    val evidenceAvailable: StateFlow<Boolean> by lazy {
        val recorder = DiagnosticRecorder.get(getApplication())
        val flags = combine(recorder.exported, recorder.restoring, recorder.restoreFailed, recorder.saving, recorder.checkpointFailed) {
            exported, restoring, restoreFailed, saving, checkpointFailed ->
            RecorderFlags(
                exported = exported, restoring = restoring, restoreFailed = restoreFailed,
                saving = saving, checkpointFailed = checkpointFailed,
            )
        }
        combine(recorder.session, flags) { session, f -> session != null && RecorderRules.mayServeExport(session, f) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    }

    private fun notice(kind: UiMessage.Kind, text: String) = AssistantNotice(++noticeSeq, kind, text)

    /** The route reports that it has shown the notice with this [seq]; a newer notice is kept. */
    fun noticeShown(seq: Long) {
        _state.update { if (it.notice?.seq == seq) it.copy(notice = null) else it }
    }

    /** Load the host-scoped model catalog directly from Azphalt's Repository API. */
    fun loadCatalog() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, loadingCatalog = true, error = null, modelPackages = emptyList()) }
        operation = viewModelScope.launch {
            try {
                val packages = AzphaltRepository.listModels()
                _state.update {
                    it.copy(
                        busy = false,
                        loadingCatalog = false,
                        modelPackages = packages,
                        error = if (packages.isEmpty()) "Azphalt has no free compatible LFM3 model packages for Rifling right now." else null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = "Could not load Azphalt's model catalog: ${e.message?.take(180) ?: "network error"}"
                _state.update { it.copy(busy = false, loadingCatalog = false, error = text, notice = notice(UiMessage.Kind.Problem, text)) }
            }
        }
    }

    /** Download the selected package, verify its repository digest, then verify its signed AZP manifest. */
    fun acquire(id: String, version: String) {
        if (_state.value.busy) return
        val selected = _state.value.modelPackages.firstOrNull { it.id == id && it.version == version } ?: return
        _state.value = _state.value.copy(busy = true, error = null)
        operation = viewModelScope.launch {
            try {
                val model = AzphaltRepository.acquire(selected)
                val ready = model.local?.let { LocalModelStore.verified(getApplication(), it) != null } ?: false
                _state.value = AssistantState(model = model, localReady = ready)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = AssistantFailureText.acquire(e)
                _state.value = _state.value.copy(error = text, notice = notice(UiMessage.Kind.Problem, text))
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Explicitly install the signed asset; the model license is displayed before this action. */
    fun installLocal() {
        val current = _state.value
        val asset = current.model?.local ?: return
        if (current.busy) return
        _state.value = current.copy(busy = true, installing = true, installProgress = 0f, error = null, localReady = false)
        operation = viewModelScope.launch {
            try {
                LocalModelStore.install(getApplication(), asset) { done, total ->
                    if (total > 0) _state.update { it.copy(installProgress = (done.toFloat() / total).coerceIn(0f, 1f)) }
                }
                _state.value = _state.value.copy(localReady = true, notice = notice(UiMessage.Kind.Done, "Model weights downloaded and verified."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val mib = 1024L * 1024
                val text = AssistantFailureText.install(e, (asset.size + mib - 1) / mib, asset.minRamMB)
                _state.value = _state.value.copy(error = text, notice = notice(UiMessage.Kind.Problem, text))
            } finally {
                _state.value = _state.value.copy(busy = false, installing = false, installProgress = null)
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
            } catch (e: Exception) {
                val text = AssistantFailureText.preview(e)
                _state.value = _state.value.copy(busy = false, error = text, notice = notice(UiMessage.Kind.Problem, text))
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
    fun approveAction(id: String, shownFingerprint: String, onOpenPatchWorkspace: (String, String) -> Unit) {
        val action = approvals.approve(id, shownFingerprint)
        _state.value = _state.value.copy(proposals = _state.value.proposals.filterNot { it.id == id })
        if (action == null) {
            Audit.record("assistant.action", "refused")
            _state.value = _state.value.copy(
                actionResult = "That suggestion expired or no longer matches; nothing was run.",
                notice = notice(UiMessage.Kind.Attention, AssistantFailureText.REFUSED),
            )
            return
        }
        val recorder = DiagnosticRecorder.get(getApplication())
        var ran = true
        val message = when (action) {
            is ApprovedAction.StartRecording -> {
                recorder.start(action.packageName, action.captureUi, action.captureLogcat)
                "Requested a recording of ${action.packageName}; the recording screen shows whether it started."
            }
            is ApprovedAction.AnalyzeInstalledApks -> {
                if (recorder.session.value?.takeIf { it.stopped }?.packageName == action.packageName) {
                    recorder.importInstalledApkSet()
                    "Started the installed-APK analysis for ${action.packageName}."
                } else {
                    ran = false
                    "Not run: it needs a completed, unexported session of ${action.packageName}."
                }
            }
            is ApprovedAction.OpenPatchWorkspace -> {
                val stillDebuggable = recorder.apps.value.any {
                    it.app.packageName == action.packageName && it.buildKind == DiagnosticBuildKind.DEBUGGABLE
                }
                if (stillDebuggable) {
                    onOpenPatchWorkspace(action.packageName, action.capabilityId)
                    "Opened the Patch workspace for ${action.packageName} with a request to configure ${action.capabilityTitle}. No patch was applied."
                } else {
                    ran = false
                    "Not opened: ${action.packageName} is no longer listed as a debuggable app."
                }
            }
        }
        val audit = mutableMapOf("type" to action::class.simpleName.orEmpty(), "package" to action.packageName)
        if (action is ApprovedAction.OpenPatchWorkspace) audit["capability"] = action.capabilityId
        Audit.record("assistant.action", "approved", audit)
        _state.value = _state.value.copy(
            actionResult = message,
            notice = notice(if (ran) UiMessage.Kind.Done else UiMessage.Kind.Attention, message),
        )
    }

    fun dismissAction(id: String) {
        approvals.reject(id)
        _state.value = _state.value.copy(proposals = _state.value.proposals.filterNot { it.id == id })
    }

    /** Remove suggestions whose approval window has closed, and say so: an expired suggestion can no longer run. */
    fun expireProposals(nowMillis: Long) {
        val expired = _state.value.proposals.filter { it.expiresAtMillis <= nowMillis }
        if (expired.isEmpty()) return
        expired.forEach { approvals.reject(it.id) }
        _state.update { current ->
            current.copy(
                proposals = current.proposals.filter { it.expiresAtMillis > nowMillis },
                actionResult = AssistantFailureText.EXPIRED,
                notice = notice(UiMessage.Kind.Attention, AssistantFailureText.EXPIRED),
            )
        }
    }

    /** Run the separate on-device agent. Remote endpoints and credentials are never passed to this path. */
    fun runAgent(prompt: String) {
        val current = _state.value
        val model = current.model ?: return
        if (current.busy) return
        if (model.local == null || !current.localReady) {
            _state.value = current.copy(error = "Install an abliterated on-device LFM3 model before running the agent.")
            return
        }
        if (prompt.isBlank() || prompt.length > 8192) {
            _state.value = current.copy(error = "Enter a prompt of 1 to 8192 characters.")
            return
        }
        _state.value = current.copy(busy = true, reply = null, error = null, agentStatus = "Preparing the local agent…", agentSteps = emptyList())
        Audit.record("assistant.agent", "started")
        operation = viewModelScope.launch {
            try {
                val recorder = DiagnosticRecorder.get(getApplication())
                val executor = AgentToolExecutor { call ->
                    val mcpAdapter = AgentMcpToolAdapter(
                        loadReport = { evidenceSession },
                        loadArchived = { id -> withContext(Dispatchers.IO) { recorder.loadArchivedSession(id) } },
                        listArchived = { withContext(Dispatchers.IO) { recorder.archivedEntries() } },
                    )
                    suspend fun mcpTool(name: String, arguments: JsonObject): JsonObject? =
                        withContext(Dispatchers.Default) { mcpAdapter.call(name, arguments) }
                    fun bounded(value: JsonObject): String =
                        if (value.toString().length <= AgentLoop.MAX_TOOL_RESULT_CHARS) value.toString()
                        else """{"ok":false,"error":"The result is too large. Narrow the search or request fewer rows."}"""
                    val debuggablePackages = recorder.apps.value
                        .filter { it.buildKind == DiagnosticBuildKind.DEBUGGABLE }
                        .map { it.app.packageName }.toSet()
                    when (call) {
                        AgentToolCall.ListDebuggableApps -> buildJsonObject {
                            put("ok", true)
                            put("packages", JsonArray(debuggablePackages.sorted().take(100).map { JsonPrimitive(it) }))
                        }.toString()
                        is AgentToolCall.SearchPatchCatalog -> AgentPatchCatalogSummary.search(call.query).toString()
                        AgentToolCall.GetRecordingStatus -> {
                            val session = recorder.session.value
                            val state = when {
                                recorder.restoring.value -> "restoring"
                                recorder.starting.value -> "starting"
                                session != null && !session.stopped -> "recording"
                                session?.stopped == true -> "stopped"
                                else -> "idle"
                            }
                            buildJsonObject {
                                put("ok", true)
                                put("recording", buildJsonObject {
                                    put("state", state)
                                    session?.let {
                                        put("package_name", it.packageName)
                                        put("samples", it.samples.size)
                                        put("duration_ms", it.samples.lastOrNull()?.elapsedMillis ?: 0L)
                                        put("has_trace", it.traceReport != null)
                                        put("has_static_artifact", it.staticArtifact != null || it.staticArtifactSet != null)
                                        put("has_logcat", it.logcat != null)
                                        put("has_call_capture", it.calls != null)
                                        put("has_allocation_evidence", it.allocationEvidence != null)
                                        put("has_contention_evidence", it.contentionEvidence != null)
                                        put("has_anr_evidence", it.anrEvidence != null)
                                        it.capabilities?.let { capabilityReport ->
                                            put("capabilities", JsonArray(capabilityReport.backends.map { capability ->
                                                buildJsonObject {
                                                    put("backend", capability.backend.name)
                                                    put("availability", capability.availability.name)
                                                    put("reason", capability.reason)
                                                }
                                            }))
                                        }
                                    }
                                    put("exported", recorder.exported.value)
                                    put("exporting", recorder.exporting.value)
                                    put("importing", recorder.importing.value)
                                    put("saving", recorder.saving.value)
                                    put("checkpoint_failed", recorder.checkpointFailed.value)
                                })
                            }.toString()
                        }
                        is AgentToolCall.InspectDebuggableApk -> {
                            require(call.packageName in debuggablePackages) { "Only installed debuggable apps are eligible." }
                            val raw = withContext(Dispatchers.IO) {
                                MyPackageManager.getAppDetails(call.packageName, getApplication())
                            }
                            buildJsonObject {
                                put("ok", true)
                                put("apk", AgentApkSummary.fromPackageInfo(call.packageName, raw))
                            }.toString()
                        }
                        AgentToolCall.GetExportedReportSummary -> {
                            val snapshot = evidenceSession
                            if (snapshot == null) {
                                """{"ok":false,"error":"Attach an exported diagnostic report before asking the agent to read it."}"""
                            } else {
                                val summary = mcpTool("rifling_report_summary", buildJsonObject { })
                                if (summary == null) {
                                    """{"ok":false,"error":"The exported report summary could not be read."}"""
                                } else {
                                    buildJsonObject {
                                        put("ok", true)
                                        put("summary", PreviewBuilder.build(summary, snapshot).take(AgentLoop.MAX_TOOL_RESULT_CHARS - 64))
                                        put("report_id", summary["report_id"] ?: JsonNull)
                                    }.toString()
                                }
                            }
                        }
                        AgentToolCall.ListArchivedReports -> {
                            val payload = mcpTool("rifling_archive_list", buildJsonObject { })
                            val reports = payload?.get("archived") as? JsonArray
                            if (reports == null) """{"ok":false,"error":"The archive list is unavailable."}"""
                            else bounded(buildJsonObject {
                                put("ok", true)
                                put("reports", JsonArray(reports.take(12)))
                                put("total_reports", reports.size)
                                put("truncated", reports.size > 12)
                            })
                        }
                        is AgentToolCall.ReadReportPage -> {
                            val payload = mcpTool("rifling_report_page", buildJsonObject {
                                put("report_id", call.reportId); put("section", call.section)
                                put("offset", call.offset); put("limit", call.limit)
                            })
                            if (payload == null) """{"ok":false,"error":"The report page is unavailable or the report id is invalid."}"""
                            else bounded(buildJsonObject { put("ok", true); put("page", payload) })
                        }
                        is AgentToolCall.SearchReport -> {
                            val args = buildJsonObject {
                                put("report_id", call.reportId); put("section", call.section); put("query", call.query)
                                call.source?.let { put("source", it) }
                                call.fromMs?.let { put("from_ms", it) }
                                call.toMs?.let { put("to_ms", it) }
                                put("offset", call.offset); put("limit", call.limit)
                            }
                            val payload = mcpTool("rifling_report_search", args)
                            if (payload == null) """{"ok":false,"error":"The report search is unavailable or the report id is invalid."}"""
                            else bounded(buildJsonObject { put("ok", true); put("results", payload) })
                        }
                        is AgentToolCall.ProposeOpenPatchWorkspace -> {
                            require(call.packageName in debuggablePackages) { "Only installed debuggable apps are eligible." }
                            val capability = requireNotNull(AgentPatchCatalogSummary.nativeEditor(call.capabilityId)) {
                                "Only implemented native patch editors can be opened by the agent."
                            }
                            val pending = approvals.propose(
                                ApprovedAction.OpenPatchWorkspace(call.packageName, capability.id, capability.title)
                            )
                            _state.update { it.copy(proposals = (it.proposals + pending).takeLast(ActionApprovals.MAX_PENDING)) }
                            Audit.record("assistant.agent.proposal", "created", mapOf("type" to "open_patch_workspace", "package" to call.packageName, "capability" to capability.id))
                            buildJsonObject {
                                put("ok", true); put("proposal_id", pending.id); put("description", pending.action.describe())
                                put("expires_at_ms", pending.expiresAtMillis); put("requires_user_approval", true)
                            }.toString()
                        }
                        is AgentToolCall.ProposeStartRecording -> {
                            require(call.packageName in debuggablePackages) { "Only installed debuggable apps are eligible." }
                            val pending = approvals.propose(
                                ApprovedAction.StartRecording(call.packageName, call.captureUi, call.captureLogcat)
                            )
                            _state.update { it.copy(proposals = (it.proposals + pending).takeLast(ActionApprovals.MAX_PENDING)) }
                            Audit.record("assistant.agent.proposal", "created", mapOf("type" to "start_recording", "package" to call.packageName))
                            buildJsonObject {
                                put("ok", true); put("proposal_id", pending.id); put("description", pending.action.describe())
                                put("expires_at_ms", pending.expiresAtMillis); put("requires_user_approval", true)
                            }.toString()
                        }
                        is AgentToolCall.ProposeAnalyzeInstalledApks -> {
                            require(call.packageName in debuggablePackages) { "Only installed debuggable apps are eligible." }
                            require(recorder.session.value?.takeIf { it.stopped }?.packageName == call.packageName) {
                                "Installed APK analysis requires a completed recording of this package."
                            }
                            val pending = approvals.propose(ApprovedAction.AnalyzeInstalledApks(call.packageName))
                            _state.update { it.copy(proposals = (it.proposals + pending).takeLast(ActionApprovals.MAX_PENDING)) }
                            Audit.record("assistant.agent.proposal", "created", mapOf("type" to "analyze_installed_apks", "package" to call.packageName))
                            buildJsonObject {
                                put("ok", true); put("proposal_id", pending.id); put("description", pending.action.describe())
                                put("expires_at_ms", pending.expiresAtMillis); put("requires_user_approval", true)
                            }.toString()
                        }
                    }
                }
                val answer = AgentLoop.run(
                    systemPrompt = AgentToolRegistry.systemPrompt(),
                    request = prompt,
                    model = AgentModel { messages -> LocalInference.completeMessages(getApplication(), model, messages) },
                    executor = executor,
                    onProgress = { progress ->
                        when (progress) {
                            is AgentProgress.ToolStarted -> Audit.record(
                                "assistant.agent.tool", "started", mapOf("tool" to progress.call.agentLabel())
                            )
                            is AgentProgress.ToolFinished -> Audit.record(
                                "assistant.agent.tool",
                                if (progress.resultSummary.startsWith("Tool did not complete:") ||
                                    progress.resultSummary == "Tool returned a non-structured result.") "failed" else "completed",
                                mapOf("tool" to progress.call.agentLabel())
                            )
                            is AgentProgress.ModelTurn -> Unit
                        }
                        _state.update { state ->
                            val step = when (progress) {
                                is AgentProgress.ModelTurn -> null
                                is AgentProgress.ToolStarted -> "Calling: ${progress.call.agentLabel()}."
                                is AgentProgress.ToolFinished -> "Result: ${progress.resultSummary}"
                            }
                            state.copy(
                                agentStatus = when (progress) {
                                    is AgentProgress.ModelTurn -> "Thinking (step ${progress.number} of ${AgentLoop.MAX_MODEL_TURNS})"
                                    is AgentProgress.ToolStarted -> "Running ${progress.call.agentLabel()}"
                                    is AgentProgress.ToolFinished -> if (
                                        progress.resultSummary.startsWith("Tool did not complete:") ||
                                        progress.resultSummary == "Tool returned a non-structured result."
                                    ) "Failed ${progress.call.agentLabel()}" else "Completed ${progress.call.agentLabel()}"
                                },
                                agentSteps = if (step == null) state.agentSteps else (state.agentSteps + step).takeLast(12),
                            )
                        }
                    },
                )
                Audit.record("assistant.agent", "completed")
                _state.value = _state.value.copy(
                    busy = false, reply = answer, request = AssistantRequestKind.Agent,
                    agentStatus = null, actionResult = null,
                )
            } catch (e: CancellationException) {
                Audit.record("assistant.agent", "cancelled")
                throw e
            } catch (e: Exception) {
                Audit.record("assistant.agent", "failed")
                val text = AssistantFailureText.send(e, local = true)
                _state.value = _state.value.copy(error = text, notice = notice(UiMessage.Kind.Problem, text))
            } finally {
                _state.value = _state.value.copy(busy = false, agentStatus = null)
            }
        }
    }

    private fun AgentToolCall.agentLabel(): String = when (this) {
        AgentToolCall.ListDebuggableApps -> "installed debuggable apps"
        AgentToolCall.GetExportedReportSummary -> "exported report summary"
        is AgentToolCall.SearchPatchCatalog -> "patch catalog search"
        AgentToolCall.GetRecordingStatus -> "recording status"
        AgentToolCall.ListArchivedReports -> "archived diagnostic reports"
        is AgentToolCall.ReadReportPage -> "diagnostic report page"
        is AgentToolCall.SearchReport -> "diagnostic report search"
        is AgentToolCall.InspectDebuggableApk -> "installed APK metadata"
        is AgentToolCall.ProposeOpenPatchWorkspace -> "patch workspace proposal"
        is AgentToolCall.ProposeStartRecording -> "recording proposal"
        is AgentToolCall.ProposeAnalyzeInstalledApks -> "installed APK analysis proposal"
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
                val proposed = if (parseActions) {
                    val owned = DiagnosticRecorder.get(getApplication()).apps.value
                        .filter { it.buildKind == DiagnosticBuildKind.DEBUGGABLE }.map { it.app.packageName }.toSet()
                    ActionProposals.parse(reply, owned)
                } else null
                val suggested = proposed?.actions?.map { approvals.propose(it) }.orEmpty()
                _state.value = _state.value.copy(
                    busy = false, reply = reply, findings = checked,
                    proposals = suggested, actionResult = null,
                    request = when {
                        parseFindings -> AssistantRequestKind.Findings
                        parseActions -> AssistantRequestKind.Actions
                        else -> AssistantRequestKind.Prompt
                    },
                    actionsSuggested = suggested.size, actionsRejected = proposed?.rejected ?: 0,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = AssistantFailureText.send(e, local = model.local != null)
                _state.value = _state.value.copy(busy = false, error = text, notice = notice(UiMessage.Kind.Problem, text))
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    /** Discard a pending response. An already transmitted prompt cannot be recalled. */
    fun cancel() {
        if (!_state.value.busy) return
        operation?.cancel()
        val local = _state.value.model?.local != null
        _state.value = _state.value.copy(
            notice = notice(
                UiMessage.Kind.Attention,
                if (local) "Cancelled the local operation." else "Cancelled here. A prompt that was already sent cannot be recalled.",
            ),
        )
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
