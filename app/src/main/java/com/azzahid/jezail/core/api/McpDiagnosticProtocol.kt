package com.azzahid.jezail.core.api

import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticSymbolAnalysis
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Stateless JSON-RPC MCP tools over an already exported, immutable local report.
 * No tool can start observation, change a target, read device files or dispatch REST commands.
 */
internal object McpDiagnosticProtocol {
    const val VERSION = "2025-06-18"
    private const val SUMMARY = "rifling_report_summary"
    private const val PAGE = "rifling_report_page"
    private const val MAX_PAGE = 32
    private val gson = Gson()
    private val sections = listOf(
        "process_samples", "ui_events", "trace_events", "static_symbols", "dex_files",
        "native_libraries", "skipped_entries", "mapping_candidates", "baseline_entries",
        "baseline_security", "candidate_entries", "candidate_security", "build_changes",
        "build_security_changes", "profile_stacks", "profile_hotspots", "site_profiles",
        "call_edges", "behavior_groups", "ui_associations", "native_matches"
    )

    /** A missing response denotes a notification, never a fabricated tool result. */
    suspend fun handle(body: String, loadReport: suspend () -> DiagnosticSession?): JsonObject? {
        val request = try { Json.parseToJsonElement(body) } catch (_: Exception) {
            return error(JsonNull, -32700, "Parse error")
        }
        if (request !is JsonObject) return error(JsonNull, -32600, "Invalid request")
        val id = request["id"]
        if (id != null && (id !is JsonPrimitive || id == JsonNull ||
                (id.isString && id.content.length > 128) ||
                (!id.isString && id.longOrNull == null))) return error(JsonNull, -32600, "Invalid request ID")
        val method = string(request["method"])
        if (string(request["jsonrpc"]) != "2.0" || method == null) {
            return error(id ?: JsonNull, -32600, "Invalid request")
        }
        val params = request["params"]
        if (params != null && params !is JsonObject) {
            return if (id == null) null else error(id, -32602, "Invalid params")
        }
        val args = params as? JsonObject ?: JsonObject(emptyMap())
        // Notifications are deliberately side-effect-free, including tools/call without an ID.
        if (id == null) return null
        return try {
            when (method) {
                "initialize" -> {
                    require(string(args["protocolVersion"]) != null &&
                        args["capabilities"] is JsonObject && args["clientInfo"] is JsonObject)
                    result(id, json(mapOf(
                        "protocolVersion" to VERSION,
                        "serverInfo" to mapOf("name" to "rifling", "version" to "1.0"),
                        "capabilities" to mapOf("tools" to mapOf("listChanged" to false)),
                        "instructions" to "Read only the locally exported diagnostic report. No live capture or privileged commands."
                    )))
                }
                "ping" -> result(id, JsonObject(emptyMap()))
                "tools/list" -> {
                    require(args.isEmpty())
                    result(id, json(mapOf("tools" to listOf(
                        tool(SUMMARY, "Identify the locally exported report and available evidence.", emptyMap(), emptyList()),
                        tool(PAGE, "Read a bounded page of evidence from that exact report.", mapOf(
                            "report_id" to mapOf("type" to "string"),
                            "section" to mapOf("type" to "string", "enum" to sections),
                            "offset" to mapOf("type" to "integer", "minimum" to 0, "default" to 0),
                            "limit" to mapOf("type" to "integer", "minimum" to 1, "maximum" to MAX_PAGE, "default" to 8)
                        ), listOf("report_id", "section"))
                    ))))
                }
                "tools/call" -> {
                    require(args.keys.all { it in setOf("name", "arguments", "_meta") })
                    val name = requireNotNull(string(args["name"]))
                    val arguments = args["arguments"] ?: JsonObject(emptyMap())
                    require(arguments is JsonObject)
                    when (name) {
                        SUMMARY -> {
                            require(arguments.isEmpty())
                            val report = loadReport()?.takeIf { it.stopped }
                            result(id, toolResult(summary(report)))
                        }
                        PAGE -> {
                            require(arguments.keys.all { it in setOf("report_id", "section", "offset", "limit") })
                            val expectedId = requireNotNull(string(arguments["report_id"]))
                            require(expectedId.length <= 512)
                            val section = requireNotNull(string(arguments["section"]))
                            require(section in sections)
                            val offset = integer(arguments, "offset", 0)
                            val limit = integer(arguments, "limit", 8)
                            require(offset >= 0 && limit in 1..MAX_PAGE)
                            val report = loadReport()?.takeIf { it.stopped && reportId(it) == expectedId }
                            if (report == null) result(id, toolError("Exported report unavailable or changed. Read the summary again."))
                            else result(id, toolResult(page(report, section, offset, limit)))
                        }
                        else -> error(id, -32602, "Unknown tool")
                    }
                }
                else -> error(id, -32601, "Method not found")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IllegalArgumentException) {
            error(id, -32602, "Invalid params")
        } catch (_: Exception) {
            error(id, -32603, "Internal error")
        }
    }

    private fun string(value: JsonElement?): String? =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun integer(args: JsonObject, key: String, default: Int): Int {
        val value = args[key] ?: return default
        require(value is JsonPrimitive && !value.isString)
        return requireNotNull(value.intOrNull)
    }

    private fun json(value: Any?): JsonElement = Json.parseToJsonElement(gson.toJson(value))

    private fun tool(name: String, description: String, properties: Map<String, Any>, required: List<String>) =
        mapOf("name" to name, "description" to description,
            "inputSchema" to mapOf("type" to "object", "properties" to properties,
                "required" to required, "additionalProperties" to false),
            "annotations" to mapOf("readOnlyHint" to true, "destructiveHint" to false,
                "idempotentHint" to true, "openWorldHint" to false))

    private fun result(id: JsonElement, value: JsonElement) =
        buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("result", value) }

    private fun error(id: JsonElement, code: Int, message: String) = buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id)
        put("error", buildJsonObject { put("code", code); put("message", message) })
    }

    private fun toolResult(value: JsonObject) = buildJsonObject {
        put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", value.toString()) }) })
        put("structuredContent", value)
        put("isError", false)
    }

    private fun toolError(message: String) = buildJsonObject {
        put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", message) }) })
        put("isError", true)
    }

    /** Stable within the immutable exported session; changing sessions invalidates old page requests. */
    private fun reportId(report: DiagnosticSession) =
        report.packageName + ":" + report.startedAtEpochMillis + ":" + report.startedAtElapsedRealtimeMillis

    private fun summary(report: DiagnosticSession?): JsonObject {
        if (report == null) return buildJsonObject { put("available", false) }
        return json(mapOf(
            "available" to true,
            "report_id" to reportId(report),
            "packageName" to report.packageName,
            "startedAtEpochMillis" to report.startedAtEpochMillis,
            "startedAtElapsedRealtimeMillis" to report.startedAtElapsedRealtimeMillis,
            "interrupted" to report.interrupted,
            "targetBuildKind" to report.targetBuildKind,
            "targetLastUpdateTime" to report.targetLastUpdateTime,
            "uiEventsTruncated" to report.uiEventsTruncated,
            "trace" to report.traceReport?.let { mapOf(
                "schemaVersion" to it.schemaVersion, "startedAtEpochMillis" to it.startedAtEpochMillis,
                "startedAtElapsedRealtimeMillis" to it.startedAtElapsedRealtimeMillis,
                "artifactSha256" to it.artifactSha256
            ) },
            "baseline" to report.staticArtifact?.let { mapOf(
                "sha256" to it.sha256, "truncated" to it.truncated,
                "entryListComplete" to it.buildFingerprint?.entryListComplete
            ) },
            "candidate" to report.comparisonCandidate?.let { mapOf(
                "sha256" to it.sha256, "entryListComplete" to it.entryListComplete
            ) },
            "mapping" to report.staticMapping?.let { mapOf("sha256" to it.sha256, "truncated" to it.truncated) },
            "profile" to report.foldedProfile?.let { mapOf("sha256" to it.sha256,
                "source" to (it.source?.name ?: "SIMPLEPERF_FOLDED"), "totalWeight" to it.totalWeight) },
            "sections" to sections
        )) as JsonObject
    }

    /** Explicit allowlist of existing evidence and analysis functions, never an arbitrary JSON path. */
    private fun page(report: DiagnosticSession, section: String, offset: Int, limit: Int): JsonObject {
        val baseline = report.staticArtifact
        val candidate = report.comparisonCandidate
        val analysis by lazy { DiagnosticSymbolAnalysis.analyze(report) }
        val comparison by lazy {
            val fingerprint = baseline?.buildFingerprint
            if (fingerprint != null && candidate != null) BuildComparison.compare(fingerprint, candidate) else null
        }
        val rows: List<*>? = when (section) {
            "process_samples" -> report.samples
            "ui_events" -> report.uiEvents
            "trace_events" -> report.traceReport?.events
            "static_symbols" -> baseline?.symbols
            "dex_files" -> baseline?.dexFiles
            "native_libraries" -> baseline?.nativeLibraries
            "skipped_entries" -> baseline?.skippedEntries
            "mapping_candidates" -> report.staticMapping?.candidates
            "baseline_entries" -> baseline?.buildFingerprint?.entries
            "baseline_security" -> baseline?.buildFingerprint?.security?.let { listOf(it) }
            "candidate_entries" -> candidate?.entries
            "candidate_security" -> candidate?.security?.let { listOf(it) }
            "build_changes" -> comparison?.entries
            "build_security_changes" -> comparison?.securityChanges?.let { listOf(it) }
            "profile_stacks" -> report.foldedProfile?.stacks
            "profile_hotspots" -> report.foldedProfile?.hotspots()
            "site_profiles" -> analysis?.sites
            "call_edges" -> analysis?.suppliedEdges
            "behavior_groups" -> analysis?.behaviorGroups
            "ui_associations" -> analysis?.uiAssociations
            "native_matches" -> analysis?.nativeStackMatches
            else -> null
        }
        val items = rows?.drop(offset)?.take(limit).orEmpty()
        return buildJsonObject {
            put("report_id", reportId(report)); put("section", section)
            put("available", rows != null); put("offset", offset)
            put("total", rows?.size?.let { JsonPrimitive(it) } ?: JsonNull)
            put("items", json(items))
            val next = offset.toLong() + items.size
            put("next_offset", if (rows != null && next < rows.size) JsonPrimitive(next) else JsonNull)
        }
    }
}
