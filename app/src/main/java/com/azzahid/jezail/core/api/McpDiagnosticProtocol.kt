package com.azzahid.jezail.core.api

import com.azzahid.jezail.core.data.ArchiveEntry
import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticCoverage
import com.azzahid.jezail.core.data.models.DiagnosticSymbolAnalysis
import com.azzahid.jezail.core.data.models.DiagnosticTimeline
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
    private const val SEARCH = "rifling_report_search"
    private const val ARCHIVE_LIST = "rifling_archive_list"
    private const val MAX_ARCHIVE_LIST = 50
    private val archiveId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private const val MAX_PAGE = 32
    private const val MAX_SEARCH_SCAN = 256
    private const val MAX_QUERY_LENGTH = 160
    private val gson = Gson()
    private val sections = listOf(
        "process_samples", "ui_events", "trace_events", "static_symbols", "dex_files",
        "native_libraries", "skipped_entries", "mapping_candidates", "baseline_entries",
        "baseline_security", "candidate_entries", "candidate_security", "build_changes",
        "build_security_changes", "profile_stacks", "profile_hotspots", "site_profiles",
        "call_edges", "behavior_groups", "ui_associations", "native_matches", "timeline", "timeline_unaligned", "apk_artifacts", "logcat", "calls", "correlation_groups", "bookmarks", "dex_classes", "native_needs", "dex_methods",
        "dex_calls", "abis", "dex_class_bytes", "application_class", "comparison_metrics", "comparison_coverage", "comparison_sites", "comparison_hotspots", "allocation_events", "contention_events", "anr_evidence"
    )

    /** A missing response denotes a notification, never a fabricated tool result. */
    suspend fun handle(
        body: String,
        loadArchived: suspend (String) -> DiagnosticSession? = { null },
        listArchived: suspend () -> List<ArchiveEntry> = { emptyList() },
        loadReport: suspend () -> DiagnosticSession?,
    ): JsonObject? {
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
                        tool(ARCHIVE_LIST, "List archived (redacted, completed) sessions by id. An id can be used as report_id in the page and search tools.", emptyMap(), emptyList()),
                        tool(PAGE, "Read a bounded page of evidence from that exact report.", mapOf(
                            "report_id" to mapOf("type" to "string"),
                            "section" to mapOf("type" to "string", "enum" to sections),
                            "offset" to mapOf("type" to "integer", "minimum" to 0, "default" to 0),
                            "limit" to mapOf("type" to "integer", "minimum" to 1, "maximum" to MAX_PAGE, "default" to 8)
                        ), listOf("report_id", "section")),
                        tool(SEARCH, "Find literal text in a bounded window of an exported report section. Results retain original row indices.", mapOf(
                            "report_id" to mapOf("type" to "string"),
                            "section" to mapOf("type" to "string", "enum" to sections),
                            "query" to mapOf("type" to "string", "minLength" to 1, "maxLength" to MAX_QUERY_LENGTH),
                            "source" to mapOf("type" to "string", "maxLength" to MAX_QUERY_LENGTH,
                                "description" to "Optional. Keep only rows whose top-level `source` field equals this (case-insensitive), e.g. LOGCAT in the timeline section. Rows without a `source` field never match."),
                            "from_ms" to mapOf("type" to "integer", "minimum" to 0,
                                "description" to "Optional. Keep only rows whose top-level `elapsedMillis` is at least this. Rows without that field never match."),
                            "to_ms" to mapOf("type" to "integer", "minimum" to 0,
                                "description" to "Optional. Keep only rows whose top-level `elapsedMillis` is at most this. Rows without that field never match."),
                            "offset" to mapOf("type" to "integer", "minimum" to 0, "default" to 0),
                            "limit" to mapOf("type" to "integer", "minimum" to 1, "maximum" to MAX_PAGE, "default" to 8)
                        ), listOf("report_id", "section", "query"))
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
                        ARCHIVE_LIST -> {
                            require(arguments.isEmpty())
                            result(id, toolResult(json(mapOf(
                                "archived" to listArchived().take(MAX_ARCHIVE_LIST).map {
                                    mapOf("report_id" to it.sessionId, "packageName" to it.packageName,
                                        "startedAtEpochMillis" to it.startedAtEpochMillis,
                                        "savedAtEpochMillis" to it.savedAtEpochMillis,
                                        "sizeBytes" to it.sizeBytes, "sha256" to it.sha256)
                                },
                                "note" to "Archived sessions are redacted copies of completed exports; use report_id with the page and search tools."
                            )) as JsonObject))
                        }
                        PAGE, SEARCH -> {
                            val isSearch = name == SEARCH
                            val allowed = setOf("report_id", "section", "offset", "limit") +
                                if (isSearch) setOf("query", "source", "from_ms", "to_ms") else emptySet()
                            require(arguments.keys.all { it in allowed })
                            val expectedId = requireNotNull(string(arguments["report_id"]))
                            require(expectedId.length <= 512)
                            val section = requireNotNull(string(arguments["section"]))
                            require(section in sections)
                            val offset = integer(arguments, "offset", 0)
                            val limit = integer(arguments, "limit", 8)
                            require(offset >= 0 && limit in 1..MAX_PAGE)
                            val query = if (isSearch) requireNotNull(string(arguments["query"])).also {
                                require(it.isNotBlank() && it.length <= MAX_QUERY_LENGTH && it.none(Char::isISOControl))
                            } else null
                            val filter = if (isSearch) RowFilter(
                                source = arguments["source"]?.let { requireNotNull(string(it)).also { v ->
                                    require(v.isNotBlank() && v.length <= MAX_QUERY_LENGTH && v.none(Char::isISOControl)) } },
                                fromMs = longArg(arguments, "from_ms"),
                                toMs = longArg(arguments, "to_ms")
                            ).also { require(it.fromMs == null || it.toMs == null || it.fromMs <= it.toMs) } else RowFilter()
                            val report = loadReport()?.takeIf { it.stopped && reportId(it) == expectedId }
                                ?: expectedId.takeIf { archiveId.matches(it) }
                                    ?.let { loadArchived(it) }?.takeIf { it.stopped && it.sessionId == expectedId }
                            if (report == null) result(id, toolError("Exported report unavailable or changed. Read the summary again."))
                            else result(id, toolResult(if (query == null) page(report, section, offset, limit)
                                else search(report, section, query, filter, offset, limit)))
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

    private fun longArg(args: JsonObject, key: String): Long? {
        val value = args[key] ?: return null
        require(value is JsonPrimitive && !value.isString)
        return requireNotNull(value.longOrNull).also { require(it >= 0) }
    }

    /** Optional additive search narrowing. A set criterion a row cannot answer excludes the row. */
    internal data class RowFilter(val source: String? = null, val fromMs: Long? = null, val toMs: Long? = null) {
        val active get() = source != null || fromMs != null || toMs != null

        fun accepts(row: JsonElement): Boolean {
            if (!active) return true
            val fields = row as? JsonObject ?: return false
            if (source != null) {
                val value = (fields["source"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
                if (!value.equals(source, ignoreCase = true)) return false
            }
            if (fromMs != null || toMs != null) {
                val at = (fields["elapsedMillis"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return false
                if (fromMs != null && at < fromMs) return false
                if (toMs != null && at > toMs) return false
            }
            return true
        }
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

    /**
     * Stable within the immutable exported session; changing sessions invalidates old page requests.
     * Uses the session identifier; sessions recorded before identifiers existed fall back to the old composite.
     */
    private fun reportId(report: DiagnosticSession) = report.sessionId
        ?: (report.packageName + ":" + report.startedAtEpochMillis + ":" + report.startedAtElapsedRealtimeMillis)

    private fun summary(report: DiagnosticSession?): JsonObject {
        if (report == null) return buildJsonObject { put("available", false) }
        return json(mapOf(
            "available" to true,
            "report_id" to reportId(report),
            "packageName" to report.packageName,
            "startedAtEpochMillis" to report.startedAtEpochMillis,
            "startedAtElapsedRealtimeMillis" to report.startedAtElapsedRealtimeMillis,
            "interrupted" to report.interrupted,
            "allocationEvidenceCount" to report.allocationEvidence?.entries?.size,
            "contentionEvidenceCount" to report.contentionEvidence?.entries?.size,
            "anrEvidenceAvailable" to (report.anrEvidence != null),
            "capabilities" to report.capabilities?.backends?.map { capability -> mapOf(
                "backend" to capability.backend.name,
                "availability" to capability.availability.name,
                "reason" to capability.reason,
            ) },
            "targetBuildKind" to report.targetBuildKind,
            "targetLastUpdateTime" to report.targetLastUpdateTime,
            "uiEventsTruncated" to report.uiEventsTruncated,
            "trace" to report.traceReport?.let { mapOf(
                "schemaVersion" to it.schemaVersion, "startedAtEpochMillis" to it.startedAtEpochMillis,
                "startedAtElapsedRealtimeMillis" to it.startedAtElapsedRealtimeMillis,
                "artifactSha256" to it.artifactSha256,
                "symbolsRedacted" to it.symbolsRedacted
            ) },
            "baseline" to report.staticArtifact?.let { mapOf(
                "sha256" to it.sha256, "truncated" to it.truncated,
                "entryListComplete" to it.buildFingerprint?.entryListComplete
            ) },
            "candidate" to report.comparisonCandidate?.let { mapOf(
                "sha256" to it.sha256, "entryListComplete" to it.entryListComplete
            ) },
            "mapping" to report.staticMapping?.let { mapOf(
                "sha256" to it.sha256, "truncated" to it.truncated, "symbolsRedacted" to it.symbolsRedacted
            ) },
            "profile" to report.foldedProfile?.let { mapOf("sha256" to it.sha256,
                "source" to (it.source?.name ?: "SIMPLEPERF_FOLDED"), "totalWeight" to it.totalWeight) },
            "coverage" to DiagnosticCoverage.of(report).map { row -> mapOf(
                "source" to row.source.name,
                "status" to row.status.name,
                "count" to row.count,
                "note" to row.note,
            ) },
            "sections" to sections
        )) as JsonObject
    }

    internal fun isSection(name: String) = name in sections
    /** Stable allowlist shared with the local agent's typed tool schema. */
    internal fun sectionNames(): List<String> = sections

    /** The baseline-versus-candidate comparison served as `build_changes`, or null without both fingerprints. */
    internal fun buildComparison(report: DiagnosticSession): BuildComparison? {
        val fingerprint = report.staticArtifact?.buildFingerprint
        val candidate = report.comparisonCandidate
        return if (fingerprint != null && candidate != null) BuildComparison.compare(fingerprint, candidate) else null
    }

    /** One original row of a section, or null when the section or index does not exist. */
    internal fun rowAt(report: DiagnosticSession, section: String, index: Int): JsonElement? {
        if (!isSection(section) || index < 0) return null
        return sectionRows(report, section)?.getOrNull(index)?.let { json(it) }
    }

    /** Explicit allowlist of existing evidence and analysis functions, never an arbitrary JSON path. */
    private fun sectionRows(report: DiagnosticSession, section: String): List<*>? {
        val baseline = report.staticArtifact
        val candidate = report.comparisonCandidate
        val analysis by lazy { DiagnosticSymbolAnalysis.analyze(report) }
        val timeline by lazy { DiagnosticTimeline.build(report) }
        val comparison by lazy { buildComparison(report) }
        return when (section) {
            "process_samples" -> report.samples
            "ui_events" -> report.uiEvents
            "trace_events" -> report.traceReport?.events
            "static_symbols" -> baseline?.symbols
            "dex_files" -> baseline?.dexFiles
            "dex_classes" -> baseline?.dexClasses
            "abis" -> report.staticArtifactSet?.mergedAbis() ?: baseline?.abis
            "dex_class_bytes" -> report.staticArtifactSet?.mergedClassBytes() ?: baseline?.dexClassBytes
            "application_class" -> report.staticArtifactSet?.mergedApplicationClass()?.let { listOf(it) }
                ?: baseline?.applicationClass?.let { listOf(it) }
            "native_needs" -> baseline?.nativeNeeds
            "dex_methods" -> baseline?.dexMethods
            "dex_calls" -> baseline?.dexCalls
            "comparison_metrics" -> report.previousComparison?.metrics
            "comparison_coverage" -> report.previousComparison?.coverageDifferences
            "comparison_sites" -> report.previousComparison?.siteDeltas
            "comparison_hotspots" -> report.previousComparison?.hotspotShareDeltas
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
            "timeline" -> timeline.entries
            "timeline_unaligned" -> timeline.unalignedTraceEvents
            "logcat" -> report.logcat
            "calls" -> report.calls
            "bookmarks" -> report.bookmarks
            "allocation_events" -> report.allocationEvidence?.entries
            "contention_events" -> report.contentionEvidence?.entries
            "anr_evidence" -> report.anrEvidence?.let { listOf(it) }
            "correlation_groups" -> analysis?.correlationGroups
            "apk_artifacts" -> report.staticArtifactSet?.entries?.map { e ->
                mapOf(
                    "name" to e.name, "role" to e.role.name, "sha256" to e.inventory.sha256,
                    "dexFiles" to e.inventory.dexFiles.size, "nativeLibraries" to e.inventory.nativeLibraries.size,
                    "symbols" to e.inventory.symbols.size, "abis" to e.inventory.abis.orEmpty(), "classByteRecords" to e.inventory.dexClassBytes?.size, "truncated" to e.inventory.truncated
                )
            }
            else -> null
        }
    }

    /** Read a contiguous page, retaining the same indices as search and the JSON report. */
    private fun page(report: DiagnosticSession, section: String, offset: Int, limit: Int): JsonObject {
        val rows = sectionRows(report, section)
        val pageLimit = if (section == "dex_class_bytes") minOf(limit, 1) else limit
        val items = rows?.drop(offset)?.take(pageLimit).orEmpty()
        return buildJsonObject {
            put("report_id", reportId(report)); put("section", section)
            put("available", rows != null); put("offset", offset)
            put("total", rows?.size?.let { JsonPrimitive(it) } ?: JsonNull)
            put("items", json(items))
            val next = offset.toLong() + items.size
            put("next_offset", if (rows != null && next < rows.size) JsonPrimitive(next) else JsonNull)
        }
    }

    /** Match literal text in scalar values only, never regexes, field names or cross-field strings. */
    private fun containsText(value: JsonElement, query: String): Boolean = when (value) {
        is JsonObject -> value.values.any { containsText(it, query) }
        is JsonArray -> value.any { containsText(it, query) }
        is JsonPrimitive -> value != JsonNull && value.content.contains(query, ignoreCase = true)
        else -> false
    }

    /**
     * Scan at most MAX_SEARCH_SCAN original rows per request. An empty page may have a
     * continuation; the cursor always advances past the last inspected row, not the last match.
     */
    private fun search(report: DiagnosticSession, section: String, query: String, filter: RowFilter, offset: Int, limit: Int): JsonObject {
        val rows = sectionRows(report, section)
        val matches = mutableListOf<JsonObject>()
        var cursor = offset
        var scanned = 0
        val matchLimit = if (section == "dex_class_bytes") minOf(limit, 1) else limit
        val scanLimit = if (section == "dex_class_bytes") 1 else MAX_SEARCH_SCAN
        if (rows != null) {
            while (cursor < rows.size && scanned < scanLimit && matches.size < matchLimit) {
                val row = json(rows[cursor])
                if (filter.accepts(row) && containsText(row, query)) matches.add(buildJsonObject {
                    put("index", cursor)
                    put("item", row)
                })
                cursor++
                scanned++
            }
        }
        return buildJsonObject {
            put("report_id", reportId(report)); put("section", section)
            put("available", rows != null); put("offset", offset)
            put("total", rows?.size?.let { JsonPrimitive(it) } ?: JsonNull)
            put("scanned", scanned)
            put("matches", JsonArray(matches))
            put("next_offset", if (rows != null && cursor < rows.size) JsonPrimitive(cursor) else JsonNull)
        }
    }
}
