package com.azzahid.jezail.core.data.models

/** A process-name observation, not proof that the application was used or tested. */
enum class ProcessObservation { RUNNING, NOT_OBSERVED, UNAVAILABLE }

/** A single observation at a monotonic offset from the beginning of a session. */
data class DiagnosticSample(
    val elapsedMillis: Long,
    val observation: ProcessObservation,
    val queryDurationMillis: Long = 0
)

/** A bounded process recording for one selected installed application. */
data class DiagnosticSession(
    val packageName: String,
    val startedAtEpochMillis: Long,
    val samples: List<DiagnosticSample> = emptyList(),
    val stopped: Boolean = false,
    val traceReport: DiagnosticTraceReport? = null
) {
    /** Append an observation; stop automatically when the recording reaches its limit. */
    fun append(sample: DiagnosticSample): DiagnosticSession {
        if (stopped) return this
        require(sample.elapsedMillis >= (samples.lastOrNull()?.elapsedMillis ?: 0L))
        val next = samples + sample
        return copy(samples = next, stopped = next.size >= MAX_SAMPLES)
    }

    companion object {
        const val MAX_SAMPLES = 600

        /** Match the selected package or its colon-delimited private process names only. */
        fun classify(packageName: String, runningNames: Set<String>?): ProcessObservation = when {
            runningNames == null -> ProcessObservation.UNAVAILABLE
            runningNames.any { it == packageName || it.startsWith("$packageName:") } ->
                ProcessObservation.RUNNING
            else -> ProcessObservation.NOT_OBSERVED
        }
    }
}
