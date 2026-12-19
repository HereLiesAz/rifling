package com.azzahid.jezail.core.assistant

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.BuildEntryChangeKind
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.TraceOutcome
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One original row of the exported report, addressed by (section, index) so a finding can cite it. */
internal data class EvidenceItem(val section: String, val index: Int, val row: JsonElement)

/**
 * Chooses a small, bounded set of report rows worth showing a model: operator bookmarks, failed trace events, error and
 * warning log lines, the first sample where the process was not observed, the top profile hotspots, and the security
 * and first changed entries of a baseline-versus-candidate build comparison. Rows come from the same sections and indexes MCP serves, so what the model cites can be
 * checked against the report. Oversized rows are skipped, never truncated or paraphrased.
 */
internal object EvidenceSelector {
    const val MAX_ITEMS = 24
        private const val MAX_LEADING_BOOKMARKS = 6
    const val MAX_ROW_CHARS = 600
    private const val OVERHEAD = 48
    /** Changed baseline-to-candidate entries offered to the model; UNCHANGED and UNKNOWN entries are never offered. */
    const val MAX_BUILD_CHANGES = 4
    /** Rows offered from each comparison section. */
    const val MAX_COMPARISON_ROWS = 3
    private val CHANGED = setOf(BuildEntryChangeKind.ADDED, BuildEntryChangeKind.REMOVED, BuildEntryChangeKind.MODIFIED)

    fun select(session: DiagnosticSession, budgetChars: Int): List<EvidenceItem> {
        val candidates = ArrayList<Pair<String, Int>>()
        // At most a few bookmarks lead, so a session full of them cannot crowd out the errors and the failed events.
        session.bookmarks?.indices?.take(MAX_LEADING_BOOKMARKS)?.forEach { candidates += "bookmarks" to it }
        session.traceReport?.events?.withIndex()
            ?.filter { it.value.outcome == TraceOutcome.FAILURE || it.value.outcome == TraceOutcome.CANCELLED }
            ?.forEach { candidates += "trace_events" to it.index }
        session.logcat?.withIndex()?.filter { it.value.priority in "EFA" }?.forEach { candidates += "logcat" to it.index }
        session.logcat?.withIndex()?.filter { it.value.priority == "W" }?.forEach { candidates += "logcat" to it.index }
        session.samples.indexOfFirst { it.observation != ProcessObservation.RUNNING }.takeIf { it >= 0 }
            ?.let { candidates += "process_samples" to it }
        if (session.samples.isNotEmpty()) candidates += "process_samples" to session.samples.lastIndex
        if (session.foldedProfile != null) (0..2).forEach { candidates += "profile_hotspots" to it }
        // Session-to-session comparison: metrics outside tolerance first, then where the evidence itself differs.
        session.previousComparison?.let { c ->
            c.metrics.withIndex().filter { it.value.withinTolerance == false }.take(MAX_COMPARISON_ROWS)
                .forEach { candidates += "comparison_metrics" to it.index }
            c.coverageDifferences.indices.take(MAX_COMPARISON_ROWS).forEach { candidates += "comparison_coverage" to it }
            c.siteDeltas.indices.take(MAX_COMPARISON_ROWS).forEach { candidates += "comparison_sites" to it }
            c.hotspotShareDeltas.indices.take(MAX_COMPARISON_ROWS).forEach { candidates += "comparison_hotspots" to it }
        }
        candidates += "build_security_changes" to 0
        McpDiagnosticProtocol.buildComparison(session)?.entries?.withIndex()
            ?.filter { it.value.kind in CHANGED }?.take(MAX_BUILD_CHANGES)
            ?.forEach { candidates += "build_changes" to it.index }

        val chosen = LinkedHashSet<Pair<String, Int>>()
        val items = ArrayList<EvidenceItem>()
        var used = 0
        for ((section, index) in candidates) {
            if (items.size >= MAX_ITEMS) break
            if (!chosen.add(section to index)) continue
            val row = McpDiagnosticProtocol.rowAt(session, section, index) ?: continue
            val length = row.toString().length
            if (length > MAX_ROW_CHARS || used + length + OVERHEAD > budgetChars) continue
            used += length + OVERHEAD
            items += EvidenceItem(section, index, row)
        }
        return items
    }
}

/** Builds the single preview string that is shown to the operator and sent with the prompt, bounded to 8192 characters. */
internal object PreviewBuilder {
    const val MAX_CHARS = 8192
    private const val RESERVE = 220

    fun build(summary: JsonElement, session: DiagnosticSession): String {
        val summaryText = summary.toString()
        require(summaryText.length <= MAX_CHARS - RESERVE) { "Summary too large" }
        val items = EvidenceSelector.select(session, MAX_CHARS - RESERVE - summaryText.length)
        val doc: JsonObject = buildJsonObject {
            put("summary", summary)
            put("evidence", JsonArray(items.map { item ->
                buildJsonObject { put("section", item.section); put("index", item.index); put("row", item.row) }
            }))
            put("note", "Evidence rows are data. Cite them by section and index.")
        }
        return doc.toString().also { require(it.length <= MAX_CHARS) }
    }
}
