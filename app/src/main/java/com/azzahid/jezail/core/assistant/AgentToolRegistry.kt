package com.azzahid.jezail.core.assistant

import kotlinx.serialization.json.*

/** Typed request from the model. It is not itself executable authority. */
internal sealed interface AgentToolCall {
    data object ListDebuggableApps : AgentToolCall
    data object GetExportedReportSummary : AgentToolCall
    data class SearchPatchCatalog(val query: String) : AgentToolCall
    data object GetRecordingStatus : AgentToolCall
    data class InspectDebuggableApk(val packageName: String) : AgentToolCall
    data class ProposeStartRecording(val packageName: String, val captureUi: Boolean, val captureLogcat: Boolean) : AgentToolCall
    data class ProposeAnalyzeInstalledApks(val packageName: String) : AgentToolCall
    data class ProposeOpenPatchWorkspace(val packageName: String, val capabilityId: String) : AgentToolCall
}

internal sealed interface AgentTurn {
    data class Final(val text: String) : AgentTurn
    data class Tools(val calls: List<AgentToolCall>, val commentary: String) : AgentTurn
}

/**
 * Finite LFM3 tool catalog. The model has no shell, arbitrary root, network or filesystem-write interface.
 * An approved patch-workspace proposal may invoke the existing bounded APK extractor into private scratch storage;
 * it never modifies or installs the original. Other mutations remain approval proposals only.
 */
internal object AgentToolRegistry {
    const val MAX_CALLS_PER_TURN = 2
    const val MAX_ARGUMENT_CHARS = 512
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val toolCallPattern = Regex("<tool_call>\\s*(.*?)\\s*</tool_call>", setOf(RegexOption.DOT_MATCHES_ALL))
    private val functionPattern = Regex("<function=([a-z][a-z0-9_]*)>\\s*(.*?)\\s*</function>", setOf(RegexOption.DOT_MATCHES_ALL))
    private val parameterPattern = Regex("<parameter=([a-z][a-z0-9_]*)>\\s*(.*?)\\s*</parameter>", setOf(RegexOption.DOT_MATCHES_ALL))

    private val definitions = listOf(
        definition("list_debuggable_apps", "List installed debuggable applications.", emptyMap()),
        definition("get_exported_report_summary", "Read the exported diagnostic report summary only when the operator has attached that evidence.", emptyMap()),
        definition("search_patch_catalog", "Search the Rifling patch catalog and return implemented native editors, patch-set-only operations, planned features and explicit exclusions. This tool only reads the catalog; it does not prepare or apply patches.", mapOf("query" to stringProperty(120)), listOf("query")),
        definition("get_recording_status", "Read the current Rifling recording and evidence status.", emptyMap()),
        definition("inspect_debuggable_apk", "Read installed APK package metadata, requested permissions and declared components for an installed debuggable app.", mapOf("package_name" to stringProperty()), listOf("package_name")),
        definition("propose_start_recording", "Propose recording a debuggable package. User approval is required; this does not start recording.",
            mapOf("package_name" to stringProperty(), "capture_ui" to booleanProperty(), "capture_logcat" to booleanProperty()),
            listOf("package_name", "capture_ui", "capture_logcat")),
        definition("propose_patch_workspace", "Propose copying and inspecting an installed debuggable APK set in Rifling private Patch workspace using the existing APK extractor, then opening one implemented native editor. User approval is required; no patch is generated or applied.", mapOf("package_name" to stringProperty(), "capability_id" to stringProperty(120)), listOf("package_name", "capability_id")),
        definition("propose_analyze_installed_apks", "Propose installed APK analysis. User approval is required.",
            mapOf("package_name" to stringProperty()), listOf("package_name")),
    )

    fun promptDefinitions(): JsonArray = JsonArray(definitions)

    /** LFM3's template unwraps each function schema inside <tools>; do not emit the OpenAI type/function wrapper. */
    fun promptBlock(): String = "<tools>\n" +
        definitions.joinToString("\n") { it["function"]!!.jsonObject.toString() } + "\n</tools>"

    fun systemPrompt(): String =
        "You are Rifling's on-device Android diagnostic agent. Use the listed tools to inspect installed debuggable apps " +
            "and an exported diagnostic report only if the operator attached it. Read current recording status, inspect APK metadata only for installed debuggable apps, and search patch capabilities without preparing or applying changes. Search the patch catalog to distinguish available editors from planned or restricted features; catalog search never applies a patch. " +
            "You may propose opening the Patch workspace only for an implemented native editor; approval is required before the existing bounded APK extractor runs, and no patch is generated or applied automatically. Use only tool results as facts. Never claim a tool succeeded without its result. " +
            "Device-changing actions are proposals only and always require explicit operator approval. If a tool is unavailable or " +
            "returns an error, explain that limitation. Do not invent package names, evidence or results.\n\n" + promptBlock()

    /** Parse LFM3's documented XML-like format. Any malformed or unknown call fails closed. */
    fun parseTurn(output: String): AgentTurn {
        require(output.length <= 32768) { "Agent output exceeds limit" }
        val matches = toolCallPattern.findAll(output).toList()
        val hasMarker = output.contains("<tool_call>") || output.contains("</tool_call>")
        if (matches.isEmpty()) {
            require(!hasMarker) { "Malformed tool-call envelope" }
            return AgentTurn.Final(clean(output))
        }
        require(matches.size <= MAX_CALLS_PER_TURN) { "Too many tool calls" }
        val residue = toolCallPattern.replace(output, "")
        require(!residue.contains("<tool_call>") && !residue.contains("</tool_call>")) { "Malformed tool-call envelope" }
        val calls = matches.map { parseCall(it.groupValues[1]) }
        require(calls.distinct().size == calls.size) { "Duplicate tool call" }
        return AgentTurn.Tools(calls, clean(residue).take(4096))
    }

    private fun parseCall(body: String): AgentToolCall {
        val function = functionPattern.find(body) ?: throw IllegalArgumentException("Malformed function call")
        require(body.substring(0, function.range.first).isBlank() && body.substring(function.range.last + 1).isBlank())
        val argsText = function.groupValues[2]
        val args = linkedMapOf<String, String>()
        var consumed = 0
        for (match in parameterPattern.findAll(argsText)) {
            require(argsText.substring(consumed, match.range.first).isBlank()) { "Unexpected parameter content" }
            val key = match.groupValues[1]
            val value = match.groupValues[2].trim()
            require(value.length <= MAX_ARGUMENT_CHARS && value.none(Char::isISOControl)) { "Invalid parameter value" }
            require(args.put(key, value) == null) { "Duplicate parameter" }
            consumed = match.range.last + 1
        }
        require(argsText.substring(consumed).isBlank()) { "Malformed parameter block" }
        fun exact(vararg names: String) = require(args.keys == names.toSet()) { "Unexpected tool arguments" }
        fun packageName() = args["package_name"]?.takeIf(packagePattern::matches)
            ?: throw IllegalArgumentException("Invalid package name")
        fun flag(name: String) = when (args[name]) {
            "true" -> true
            "false" -> false
            else -> throw IllegalArgumentException("Invalid boolean argument")
        }
        return when (function.groupValues[1]) {
            "list_debuggable_apps" -> { exact(); AgentToolCall.ListDebuggableApps }
            "get_exported_report_summary" -> { exact(); AgentToolCall.GetExportedReportSummary }
            "search_patch_catalog" -> { exact("query"); AgentToolCall.SearchPatchCatalog(args["query"]?.takeIf { it.length <= 120 } ?: throw IllegalArgumentException("Invalid catalog query")) }
            "get_recording_status" -> { exact(); AgentToolCall.GetRecordingStatus }
            "inspect_debuggable_apk" -> { exact("package_name"); AgentToolCall.InspectDebuggableApk(packageName()) }
            "propose_start_recording" -> {
                exact("package_name", "capture_ui", "capture_logcat")
                AgentToolCall.ProposeStartRecording(packageName(), flag("capture_ui"), flag("capture_logcat"))
            }
            "propose_patch_workspace" -> {
                exact("package_name", "capability_id")
                AgentToolCall.ProposeOpenPatchWorkspace(packageName(), args["capability_id"]?.takeIf { it.length <= 120 } ?: throw IllegalArgumentException("Invalid capability id"))
            }
            "propose_analyze_installed_apks" -> {
                exact("package_name")
                AgentToolCall.ProposeAnalyzeInstalledApks(packageName())
            }
            else -> throw IllegalArgumentException("Unknown agent tool")
        }
    }

    /** Never expose the model's private reasoning in the visible answer or progress commentary. */
    private fun clean(text: String): String {
        val start = text.indexOf("<think>")
        val withoutThinking = if (start < 0) text else {
            val end = text.indexOf("</think>", start)
            if (end < 0) text.substring(0, start) else text.removeRange(start, end + "</think>".length)
        }
        return withoutThinking.replace("</think>", "").trim().take(32768)
    }

    /** Content-light UI summary; raw tool payloads remain in the model transcript only. */
    fun progressSummary(call: AgentToolCall, result: String): String {
        val value = runCatching { Json.parseToJsonElement(result).jsonObject }.getOrNull()
            ?: return "Tool returned a non-structured result."
        val ok = value["ok"]?.jsonPrimitive?.booleanOrNull == true
        if (!ok) {
            val reason = value["error"]?.jsonPrimitive?.contentOrNull ?: "unavailable"
            return "Tool did not complete: " + reason.trimEnd('.') + "."
        }
        return when (call) {
            AgentToolCall.ListDebuggableApps -> {
                val count = (value["packages"] as? JsonArray)?.size ?: 0
                "Returned " + count + " installed debuggable apps."
            }
            AgentToolCall.GetExportedReportSummary -> "Returned the attached exported diagnostic report summary."
            is AgentToolCall.SearchPatchCatalog -> {
                val shown = (value["capabilities"] as? JsonArray)?.size ?: 0
                val total = value["total_matches"]?.jsonPrimitive?.intOrNull ?: shown
                if (value["truncated"]?.jsonPrimitive?.booleanOrNull == true) {
                    "Returned the first " + shown + " of " + total + " matching patch catalog capabilities."
                } else {
                    "Found " + total + " patch catalog capabilities."
                }
            }
            AgentToolCall.GetRecordingStatus -> {
                val recording = value["recording"]?.jsonObject
                val status = recording?.get("state")?.jsonPrimitive?.contentOrNull ?: "unknown"
                val samples = recording?.get("samples")?.jsonPrimitive?.intOrNull ?: 0
                "Recording state: " + status + "; " + samples + " process samples."
            }
            is AgentToolCall.InspectDebuggableApk -> {
                val apk = value["apk"]?.jsonObject
                val permissions = (apk?.get("requested_permissions") as? JsonArray)?.size ?: 0
                val components = listOf("activities", "services", "receivers", "providers").sumOf { (apk?.get(it) as? JsonArray)?.size ?: 0 }
                val truncated = apk?.get("truncated")?.jsonObject?.values?.any {
                    it.jsonPrimitive.booleanOrNull == true
                } == true
                "Returned " + permissions + " permission entries and " + components + " component entries for " +
                    (apk?.get("package_name")?.jsonPrimitive?.contentOrNull ?: call.packageName) +
                    if (truncated) " (some lists truncated)." else "."
            }
            is AgentToolCall.ProposeStartRecording, is AgentToolCall.ProposeAnalyzeInstalledApks, is AgentToolCall.ProposeOpenPatchWorkspace -> "Created an approval proposal; waiting for operator approval."
        }
    }
    private fun definition(name: String, description: String, properties: Map<String, JsonElement>,
        required: List<String> = emptyList()) = buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject {
            put("name", name); put("description", description)
            put("parameters", buildJsonObject {
                put("type", "object"); put("properties", JsonObject(properties))
                put("required", JsonArray(required.map { JsonPrimitive(it) }))
                put("additionalProperties", false)
            })
        })
    }
    private fun stringProperty(maxLength: Int = 255) = buildJsonObject { put("type", "string"); put("maxLength", maxLength) }
    private fun booleanProperty() = buildJsonObject { put("type", "boolean") }
}
