package com.azzahid.jezail.core.data.models

/**
 * One row of the merged timeline. [index] points back into the source list (`samples`, `uiEvents` or the
 * trace report's `events`) so a reader can fetch the full record; [elapsedMillis] is the offset from session start.
 */
data class TimelineEntry(
    val source: EvidenceSource,
    val status: EvidenceStatus,
    val elapsedMillis: Long,
    val index: Int,
    val kind: String,
)

/** A trace event whose clock could not be tied to the session; it is listed, never given an invented time. */
data class UnalignedTraceEvent(val index: Int, val kind: String)

data class DiagnosticTimeline(
    val entries: List<TimelineEntry>,
    val unalignedTraceEvents: List<UnalignedTraceEvent>,
) {
    companion object {
        private const val NANOS_PER_MILLI = 1_000_000L

        /**
         * Merge process samples, UI events and clock-aligned trace events in chronological order.
         *
         * Ties keep a fixed source order (sample, UI event, trace event) and then source index, so the result
         * is deterministic. Trace events are placed only when the supplied clock claim is consistent with the
         * session's (the same check symbol analysis uses); otherwise they appear in [unalignedTraceEvents].
         * Imported profiles and static artifacts carry no timestamps and are reported by coverage, not here.
         */
        fun build(session: DiagnosticSession): DiagnosticTimeline {
            val entries = mutableListOf<TimelineEntry>()
            session.samples.forEachIndexed { i, s ->
                entries += TimelineEntry(
                    EvidenceSource.PROCESS_SAMPLES, EvidenceStatus.COLLECTED, s.elapsedMillis, i, s.observation.name
                )
            }
            session.uiEvents?.forEachIndexed { i, e ->
                entries += TimelineEntry(EvidenceSource.UI_EVENTS, EvidenceStatus.COLLECTED, e.elapsedMillis, i, e.kind.name)
            }
            session.logcat?.forEachIndexed { i, e ->
                entries += TimelineEntry(EvidenceSource.LOGCAT, EvidenceStatus.COLLECTED, e.elapsedMillis, i, e.priority)
            }
            session.calls?.forEachIndexed { i, e ->
                entries += TimelineEntry(EvidenceSource.CALLS, EvidenceStatus.COLLECTED, e.elapsedMillis, i, e.kind.name)
            }
            val unaligned = mutableListOf<UnalignedTraceEvent>()
            session.traceReport?.let { report ->
                val aligned = DiagnosticSymbolAnalysis.alignment(session, report) == DiagnosticClockAlignment.CONSISTENT_CLAIM
                val offset = (report.startedAtElapsedRealtimeMillis ?: 0L) - (session.startedAtElapsedRealtimeMillis ?: 0L)
                report.events.forEachIndexed { i, e ->
                    if (aligned) {
                        entries += TimelineEntry(
                            EvidenceSource.TRACE, EvidenceStatus.IMPORTED,
                            offset + e.elapsedNanos / NANOS_PER_MILLI, i, e.category.name
                        )
                    } else {
                        unaligned += UnalignedTraceEvent(i, e.category.name)
                    }
                }
            }
            val order = compareBy<TimelineEntry>({ it.elapsedMillis }, { it.source.ordinal }, { it.index })
            return DiagnosticTimeline(entries.sortedWith(order), unaligned)
        }
    }
}
