package com.azzahid.jezail.core.data.models

/** Report-local identity; equal IDs in distinct categories are not the same symbol. */
data class DiagnosticSiteKey(val category: TraceCategory, val siteId: Int)
data class DiagnosticCallEdge(val parent: DiagnosticSiteKey, val child: DiagnosticSiteKey, val occurrences: Int)
data class DiagnosticSiteProfile(
    val site: DiagnosticSiteKey,
    val suppliedSymbol: String?,
    val suggestedRole: String,
    val occurrences: Int,
    val failures: Int,
    val measuredDurations: Int,
    val lowerMedianNanos: Long?,
    val maxDurationNanos: Long?,
    val childCategories: List<TraceCategory>,
    val precedingUiEvents: Int,
    val entryStackCount: Int = 0,
    val exceptionStackCount: Int = 0,
    val sampleStackCount: Int = 0
)
data class DiagnosticBehaviorGroup(
    val category: TraceCategory,
    val childCategories: List<TraceCategory>,
    val sites: List<DiagnosticSiteKey>
)
/** Events the app itself marked with one correlation identifier (version 5). Asserted by the app, not verified. */
data class DiagnosticCorrelationGroup(
    val correlationId: Int,
    val eventIndexes: List<Int>,
    val categories: List<TraceCategory>,
    val spanNanos: Long,
)

enum class DiagnosticClockAlignment { UNAVAILABLE, CONSISTENT_CLAIM }

/** Temporal association, not a claim of causality. */
data class DiagnosticUiAssociation(val traceEventIndex: Int, val uiEventIndex: Int, val lagMillis: Long)

/** Derived evidence, kept separate from developer-supplied observations. */
data class DiagnosticSymbolAnalysis(
    val sites: List<DiagnosticSiteProfile>,
    val suppliedEdges: List<DiagnosticCallEdge>,
    val behaviorGroups: List<DiagnosticBehaviorGroup>,
    val clockAlignment: DiagnosticClockAlignment,
    val uiAssociations: List<DiagnosticUiAssociation>,
    val nativeStackMatches: List<DiagnosticNativeMatch> = emptyList(),
    val correlationGroups: List<DiagnosticCorrelationGroup> = emptyList()
) {
    companion object {
        private const val MAX_BOOT_DIFFERENCE_MS = 2000L
        private const val MAX_UI_LAG_MS = 1000L

        /** Analyze only a bounded cooperating-app report; never infer an edge from event order. */
        fun analyze(session: DiagnosticSession): DiagnosticSymbolAnalysis? {
            val report = session.traceReport ?: return null
            DiagnosticTraceReader.validateRelationships(report)
            val events = report.events
            val keys = events.map { DiagnosticSiteKey(it.category, it.siteId) }
            val counts = linkedMapOf<Pair<DiagnosticSiteKey, DiagnosticSiteKey>, Int>()
            events.forEachIndexed { i, event ->
                event.parentEventIndex?.let { parent ->
                    val edge = keys[parent] to keys[i]
                    counts[edge] = (counts[edge] ?: 0) + 1
                }
            }
            val edges = counts.map { (edge, count) -> DiagnosticCallEdge(edge.first, edge.second, count) }
            val children = edges.groupBy { it.parent }.mapValues { (_, list) ->
                list.map { it.child.category }.distinct().sortedBy { it.ordinal }
            }
            val alignment = alignment(session, report)
            val ui = session.uiEvents.orEmpty()
            val associations = if (alignment == DiagnosticClockAlignment.CONSISTENT_CLAIM && ui.isNotEmpty()) {
                val offset = report.startedAtElapsedRealtimeMillis!! - session.startedAtElapsedRealtimeMillis!!
                val end = maxOf(session.samples.lastOrNull()?.elapsedMillis ?: 0L, ui.last().elapsedMillis)
                var cursor = -1
                buildList {
                    events.forEachIndexed { i, event ->
                        val elapsed = event.elapsedNanos / 1_000_000
                        if (offset > 0 && elapsed > Long.MAX_VALUE - offset) return@forEachIndexed
                        val time = offset + elapsed
                        if (time !in 0..end) return@forEachIndexed
                        while (cursor + 1 < ui.size && ui[cursor + 1].elapsedMillis <= time) cursor++
                        if (cursor >= 0) {
                            val lag = time - ui[cursor].elapsedMillis
                            if (lag in 0..MAX_UI_LAG_MS) add(DiagnosticUiAssociation(i, cursor, lag))
                        }
                    }
                }
            } else emptyList()
            val associationCounts = associations.groupingBy { keys[it.traceEventIndex] }.eachCount()
            val profiles = events.indices.groupBy { keys[it] }.map { (key, indices) ->
                val records = indices.map { events[it] }
                val durations = records.mapNotNull { it.durationNanos }.sorted()
                val childCategories = children[key].orEmpty()
                DiagnosticSiteProfile(
                    key, records.firstNotNullOfOrNull { it.symbolName },
                    role(key.category, childCategories), records.size,
                    records.count { it.outcome == TraceOutcome.FAILURE }, durations.size,
                    if (durations.isEmpty()) null else durations[(durations.size - 1) / 2],
                    durations.lastOrNull(), childCategories, associationCounts[key] ?: 0,
                    records.count { it.entryStack != null }, records.count { it.exceptionStack != null },
                    records.count { it.sampleStack != null }
                )
            }.sortedWith(compareByDescending<DiagnosticSiteProfile> { it.occurrences }
                .thenBy { it.site.category.ordinal }.thenBy { it.site.siteId })
            val groups = profiles.groupBy { it.site.category to it.childCategories }.map { (signature, members) ->
                DiagnosticBehaviorGroup(signature.first, signature.second, members.map { it.site })
            }
            return DiagnosticSymbolAnalysis(profiles, edges, groups, alignment, associations,
                DiagnosticNativeMatch.resolve(report, session.staticArtifact), correlationGroups(report))
        }

        /** Group events by the identifier the app assigned. Groups are listed by identifier; indexes are in event order. */
        internal fun correlationGroups(report: DiagnosticTraceReport): List<DiagnosticCorrelationGroup> =
            report.events.withIndex().filter { it.value.correlationId != null }
                .groupBy { it.value.correlationId!! }.toSortedMap().map { (id, rows) ->
                    val first = rows.minOf { it.value.elapsedNanos }
                    val last = rows.maxOf { it.value.elapsedNanos + (it.value.durationNanos ?: 0L) }
                    DiagnosticCorrelationGroup(
                        id, rows.map { it.index }, rows.map { it.value.category }.distinct().sortedBy { it.ordinal }, last - first
                    )
                }

        /** Same-boot claim consistency check, not verification of the reporter or its clock. */
        internal fun alignment(session: DiagnosticSession, report: DiagnosticTraceReport): DiagnosticClockAlignment {
            val local = session.startedAtElapsedRealtimeMillis ?: return DiagnosticClockAlignment.UNAVAILABLE
            val supplied = report.startedAtElapsedRealtimeMillis ?: return DiagnosticClockAlignment.UNAVAILABLE
            if (report.schemaVersion < 2 || local !in 0..session.startedAtEpochMillis ||
                supplied !in 0..report.startedAtEpochMillis) return DiagnosticClockAlignment.UNAVAILABLE
            val a = session.startedAtEpochMillis - local
            val b = report.startedAtEpochMillis - supplied
            return if (maxOf(a, b) - minOf(a, b) <= MAX_BOOT_DIFFERENCE_MS)
                DiagnosticClockAlignment.CONSISTENT_CLAIM else DiagnosticClockAlignment.UNAVAILABLE
        }

        /** Fixed role suggestions backed by directly reported child categories only. */
        private fun role(category: TraceCategory, children: List<TraceCategory>): String {
            if (category !in listOf(TraceCategory.JAVA_KOTLIN, TraceCategory.NATIVE, TraceCategory.FLUTTER))
                return category.name.lowercase().replace('_', ' ') + " site"
            val operations = children.filter { it in listOf(
                TraceCategory.NETWORK, TraceCategory.DATABASE, TraceCategory.FILE,
                TraceCategory.INTENT, TraceCategory.BROADCAST, TraceCategory.SERVICE
            ) }
            return when {
                operations.size > 1 -> "multi-operation caller candidate"
                operations.size == 1 -> operations.single().name.lowercase() + " caller candidate"
                children.isNotEmpty() -> "caller with reported children"
                else -> "unclassified function site"
            }
        }
    }
}
