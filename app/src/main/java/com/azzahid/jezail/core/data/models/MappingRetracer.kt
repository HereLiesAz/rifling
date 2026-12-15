package com.azzahid.jezail.core.data.models

/** One possible original frame for an obfuscated frame. [line] is the original source line when the mapping gives one. */
data class RetracedFrame(val className: String, val methodName: String, val line: Int?)

/**
 * Line-aware lookup in a supplied R8/ProGuard mapping. Exact obfuscated class and method names only; when several lines
 * of the mapping fit (overloads, inlined frames) every candidate is returned in mapping order and none is chosen, and a
 * name the mapping does not contain yields nothing. The mapping is operator-supplied and may not belong to the build.
 */
object MappingRetracer {

    /**
     * Candidates for [className].[methodName] at [line] (null when the frame has no line). A mapped line range must
     * contain the line; a line-less mapping entry matches any line but contributes no original line. With no [line],
     * every entry for the method is a candidate and none has an original line.
     */
    fun retrace(mapping: StaticNameMapping, className: String, methodName: String, line: Int?): List<RetracedFrame> {
        val entries = mapping.methodLines.orEmpty().filter { it.obfuscatedClass == className && it.obfuscatedMethod == methodName }
        val matching = entries.filter { entry ->
            val start = entry.obfStart
            val end = entry.obfEnd
            line == null || start == null || end == null || line in start..end
        }
        return matching.map { entry ->
            RetracedFrame(entry.originalClass, entry.originalMethod, originalLine(entry, line))
        }.distinct()
    }

    /** Offset into the original range when both ranges are known; the start of a single-line original otherwise. */
    private fun originalLine(entry: MappingMethodLine, line: Int?): Int? {
        val obfStart = entry.obfStart ?: return null
        val obfEnd = entry.obfEnd ?: return null
        val origStart = entry.originalStart ?: return null
        if (line == null || line !in obfStart..obfEnd) return null
        val origEnd = entry.originalEnd
        // R8 maps a range of obfuscated lines onto the same-length original range, or onto a single original line.
        return if (origEnd == null || origEnd == origStart) origStart else origStart + (line - obfStart)
    }

    /** Retrace a `pkg.Class.method` symbol as the producer writes it; null when it has no class part. */
    fun retraceSymbol(mapping: StaticNameMapping, symbol: String, line: Int?): List<RetracedFrame>? {
        val cut = symbol.lastIndexOf('.')
        if (cut <= 0 || cut == symbol.lastIndex) return null
        return retrace(mapping, symbol.substring(0, cut), symbol.substring(cut + 1), line)
    }
}

/** One trace stack frame with the original frames a mapping gives for it. Only frames the mapping knows are listed. */
data class RetracedStackFrame(
    val eventIndex: Int,
    val stack: String,
    val frameIndex: Int,
    val symbol: String,
    val line: Int?,
    val originals: List<RetracedFrame>,
)

object DiagnosticRetrace {
    const val MAX_ROWS = 512

    /** Retrace the entry and exception stacks of every trace event, bounded to [MAX_ROWS] rows in event order. */
    fun of(report: DiagnosticTraceReport, mapping: StaticNameMapping): List<RetracedStackFrame> {
        val rows = ArrayList<RetracedStackFrame>()
        for ((eventIndex, event) in report.events.withIndex()) {
            for ((label, stack) in listOf("entry" to event.entryStack, "exception" to event.exceptionStack)) {
                for ((frameIndex, frame) in stack?.frames.orEmpty().withIndex()) {
                    val symbol = frame.symbol ?: continue
                    val originals = MappingRetracer.retraceSymbol(mapping, symbol, frame.lineNumber).orEmpty()
                    if (originals.isEmpty()) continue
                    if (rows.size >= MAX_ROWS) return rows
                    rows += RetracedStackFrame(eventIndex, label, frameIndex, symbol, frame.lineNumber, originals)
                }
            }
        }
        return rows
    }
}
