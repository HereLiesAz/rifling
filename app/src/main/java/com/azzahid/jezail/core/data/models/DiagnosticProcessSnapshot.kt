package com.azzahid.jezail.core.data.models

/** One observed process. CPU time is the platform's cumulative time field, not a method duration. */
data class DiagnosticProcess(
    val pid: Int,
    val name: String,
    val virtualMemoryKiB: Long?,
    val threadCount: Int?,
    val cpuTime: String?
)

/** A bounded snapshot of processes matching both the selected package and its Android UID. */
data class DiagnosticProcessSnapshot(
    val processes: List<DiagnosticProcess>,
    val totalCount: Int
) {
    /** True when individual process records were omitted to bound session size. */
    val truncated: Boolean get() = totalCount > processes.size

    companion object {
        const val MAX_PROCESSES = 64

        /**
         * Parse the explicit toybox ps columns PID UID VSZ TCNT TIME NAME.
         * Reject an unsupported table rather than reporting a false empty observation.
         * Never retain unrelated process records or command-line arguments.
         */
        fun parse(rows: List<String>, packageName: String, uid: Int): DiagnosticProcessSnapshot {
            val whitespace = Regex("\\s+")
            val header = rows.firstOrNull()?.trim()?.split(whitespace)
            require(header == listOf("PID", "UID", "VSZ", "TCNT", "TIME", "NAME")) {
                "Unexpected process table columns"
            }
            val matches = mutableListOf<DiagnosticProcess>()
            val seen = mutableSetOf<Int>()
            var count = 0
            for (line in rows.drop(1)) {
                if (line.isBlank()) continue
                val columns = line.trim().split(whitespace, limit = 6)
                require(columns.size == 6) { "Incomplete process table row" }
                val name = columns[5]
                if (name != packageName && !name.startsWith("$packageName:")) continue
                val rowUid = requireNotNull(columns[1].toIntOrNull())
                if (rowUid != uid) continue
                val pid = requireNotNull(columns[0].toIntOrNull())
                require(pid > 0 && seen.add(pid)) { "Invalid or duplicate process ID" }
                count++
                if (matches.size < MAX_PROCESSES) {
                    matches.add(DiagnosticProcess(
                        pid = pid,
                        name = name,
                        virtualMemoryKiB = columns[2].toLongOrNull()?.takeIf { it >= 0 },
                        threadCount = columns[3].toIntOrNull()?.takeIf { it >= 0 },
                        cpuTime = columns[4].takeIf {
                            it.length <= 24 && it.matches(Regex("[0-9]+(?:[-:.][0-9]+)+"))
                        }
                    ))
                }
            }
            return DiagnosticProcessSnapshot(matches.sortedBy { it.pid }, count)
        }
    }
}

/** Differences between two complete observed PID/name sets, not confirmed launches or exits. */
data class DiagnosticProcessChanges(val appeared: List<Int>, val disappeared: List<Int>) {
    companion object {
        fun between(
            previous: DiagnosticProcessSnapshot?,
            current: DiagnosticProcessSnapshot?
        ): DiagnosticProcessChanges? {
            if (previous == null || current == null || previous.truncated || current.truncated) return null
            val before = previous.processes.associate { it.pid to it.name }
            val after = current.processes.associate { it.pid to it.name }
            return DiagnosticProcessChanges(
                appeared = after.keys.filter { before[it] != after[it] }.sorted(),
                disappeared = before.keys.filter { after[it] != before[it] }.sorted()
            )
        }
    }
}
