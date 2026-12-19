package com.azzahid.jezail.core.data.models

/**
 * One log line from the recorded app's own process(es). The message is the app's text: it may contain sensitive
 * data, so capture is opt-in, root-only, filtered to the target's PIDs and redacted before it is saved or exported.
 */
data class LogcatEntry(
    val elapsedMillis: Long,
    val priority: String,
    val pid: Int,
    val tag: String,
    val message: String,
)

/** A parsed `logcat -v threadtime -v epoch` line, before it is tied to a session. */
data class ParsedLogLine(
    val epochMillis: Long,
    val pid: Int,
    val tid: Int,
    val priority: String,
    val tag: String,
    val message: String,
)

object LogcatParser {
    const val MAX_TAG = 64
    const val MAX_MESSAGE = 500

    /** `1700000000.123  1234  1250 I Tag: message` (threadtime with the epoch modifier). */
    private val line = Regex("^\\s*(\\d{9,11})\\.(\\d{3})\\s+(\\d+)\\s+(\\d+)\\s+([VDIWEFA])\\s+(.{0,128}?)\\s*:\\s?(.*)$")

    /** Lines that do not match (headers, buffer markers, wrapped text) are skipped, never guessed at. */
    fun parse(rawLines: List<String>): List<ParsedLogLine> = rawLines.mapNotNull { raw ->
        val m = line.matchEntire(raw) ?: return@mapNotNull null
        val seconds = m.groupValues[1].toLongOrNull() ?: return@mapNotNull null
        val pid = m.groupValues[3].toIntOrNull() ?: return@mapNotNull null
        val tid = m.groupValues[4].toIntOrNull() ?: return@mapNotNull null
        ParsedLogLine(
            seconds * 1000 + m.groupValues[2].toLong(), pid, tid, m.groupValues[5],
            m.groupValues[6].take(MAX_TAG), m.groupValues[7].take(MAX_MESSAGE)
        )
    }
}

/**
 * Turns repeated `logcat -d` dumps into a de-duplicated, bounded, ordered list for one session. Only lines from the
 * given target PIDs and at or after the session start are kept. Lines are never invented or reordered across time.
 */
class LogcatCollector(private val sessionStartEpochMillis: Long, private val maxEntries: Int = MAX_ENTRIES) {

    private val kept = ArrayList<LogcatEntry>()
    private var lastEpoch = Long.MIN_VALUE
    /** How many lines of each kind were already kept at [lastEpoch], so a repeated dump adds only what is new and real repeats stay. */
    private val seenAtLastEpoch = HashMap<String, Int>()

    /** True once [maxEntries] was reached and later lines were discarded. */
    var truncated: Boolean = false
        private set

    fun entries(): List<LogcatEntry> = kept.toList()

    /** Returns the entries newly kept by this call. */
    fun accept(rawLines: List<String>, targetPids: Set<Int>): List<LogcatEntry> {
        val added = ArrayList<LogcatEntry>()
        val candidates = LogcatParser.parse(rawLines)
            .filter { it.pid in targetPids && it.epochMillis >= sessionStartEpochMillis }
            .sortedBy { it.epochMillis }
        // Two identical lines in one millisecond are two lines: within one dump they are counted, not collapsed.
        val inThisDump = HashMap<String, Int>()
        for (p in candidates) {
            if (p.epochMillis < lastEpoch) continue
            val key = "${p.epochMillis}|${p.pid}|${p.tid}|${p.priority}|${p.tag}|${p.message}"
            if (p.epochMillis > lastEpoch) {
                lastEpoch = p.epochMillis
                seenAtLastEpoch.clear()
                inThisDump.clear()
            }
            val nth = (inThisDump[key] ?: 0) + 1
            inThisDump[key] = nth
            if (nth <= (seenAtLastEpoch[key] ?: 0)) continue
            seenAtLastEpoch[key] = nth
            if (kept.size >= maxEntries) {
                truncated = true
                continue
            }
            val entry = LogcatEntry(p.epochMillis - sessionStartEpochMillis, p.priority, p.pid, p.tag, p.message)
            kept += entry
            added += entry
        }
        return added
    }

    companion object {
        const val MAX_ENTRIES = 5000
    }
}
