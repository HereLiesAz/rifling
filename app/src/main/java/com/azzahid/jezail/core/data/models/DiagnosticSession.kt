package com.azzahid.jezail.core.data.models

/** A process-name observation, not proof that the application was used or tested. */
enum class ProcessObservation { RUNNING, NOT_OBSERVED, UNAVAILABLE }

/** A single observation at a monotonic offset from the beginning of a session. */
data class DiagnosticSample(
    val elapsedMillis: Long,
    val observation: ProcessObservation,
    val queryDurationMillis: Long = 0,
    val processSnapshot: DiagnosticProcessSnapshot? = null,
    val processChanges: DiagnosticProcessChanges? = null
)

/** An operator's note on a moment of the recording. The label is free text and is redacted before saving. */
data class DiagnosticBookmark(val elapsedMillis: Long, val label: String) {
    companion object {
        const val MAX_BOOKMARKS = 32
        const val MAX_LABEL = 80
    }
}

/** Content-free accessibility metadata timestamped when delivered to Rifling. */
enum class DiagnosticUiKind { CLICK, SCROLL, WINDOW_TRANSITION }
data class DiagnosticUiEvent(val elapsedMillis: Long, val kind: DiagnosticUiKind)

/** Public Android manifest capability; not proof of a working profiler backend. */
enum class DiagnosticBuildKind {
    DEBUGGABLE, PROFILEABLE_RELEASE, ORDINARY_RELEASE, PROFILEABILITY_UNKNOWN;

    companion object {
        /** Debuggability takes priority; unavailable profileability must not be treated as false. */
        fun classify(debuggable: Boolean, profileableByShell: Boolean?): DiagnosticBuildKind = when {
            debuggable -> DEBUGGABLE
            profileableByShell == true -> PROFILEABLE_RELEASE
            profileableByShell == false -> ORDINARY_RELEASE
            else -> PROFILEABILITY_UNKNOWN
        }
    }
}

/** A diagnostic-only inventory item; the existing package API remains unchanged. */
data class DiagnosticTarget(val app: SimplePackageInfo, val buildKind: DiagnosticBuildKind?)

/** A bounded process recording for one selected installed application. */
data class DiagnosticSession(
    val packageName: String,
    val startedAtEpochMillis: Long,
    val samples: List<DiagnosticSample> = emptyList(),
    val stopped: Boolean = false,
    val traceReport: DiagnosticTraceReport? = null,
    val interrupted: Boolean = false,
    val startedAtElapsedRealtimeMillis: Long? = null,
    val uiEvents: List<DiagnosticUiEvent>? = null,
    val uiEventsTruncated: Boolean = false,
    val staticArtifact: StaticArtifactInventory? = null,
    val staticMapping: StaticNameMapping? = null,
    val targetBuildKind: DiagnosticBuildKind? = null,
    val targetLastUpdateTime: Long? = null,
    val comparisonCandidate: BuildFingerprint? = null,
    val foldedProfile: DiagnosticFoldedProfile? = null,
    /** Random identifier assigned when a session begins; null only for sessions recorded before it existed. */
    val sessionId: String? = null,
    /** What the device and target allowed when the session began; null for sessions recorded before this existed. */
    val capabilities: DiagnosticCapabilityReport? = null,
    /** Base and split APKs analysed together; independent of the single-APK [staticArtifact]. */
    val staticArtifactSet: StaticArtifactSet? = null,
    /** The target's own log lines when the operator opted in (root); null when not enabled. Redacted before saving. */
    val logcat: List<LogcatEntry>? = null,
    val logcatTruncated: Boolean = false,
    /**
     * Calls the target made, captured on the device by the Frida injector when the operator opted in (root); null when not enabled.
     * Strings are redacted before saving. See [CaptureConfig] for what is watched; bodies and headers are never read.
     */
    val calls: List<CallEntry>? = null,
    val callsTruncated: Boolean = false,
    /** Events the capture script dropped to stay under its rate limit. */
    val callsDropped: Long = 0,
    /** Status and warning lines from the capture (hooks installed, classes not found, why it stopped). */
    val callNotes: List<String>? = null,
    /** Operator bookmarks, oldest first; null when none were added. */
    val bookmarks: List<DiagnosticBookmark>? = null,
    /** A scenario the operator attached; it is evaluated against the session when the report is exported. */
    val scenario: ScenarioSpec? = null,
    /**
     * How this session compares with the previous archived session of the same package, computed once when the session
     * is exported (both sides redacted); null when there was none. Read-only evidence, served as `comparison_*` sections.
     */
    val previousComparison: SessionComparison? = null,
    /** Archive-only export gate, persisted in the archive payload so index recovery cannot expose local-only sessions. */
    val archiveExported: Boolean? = null,
    /** Operator-supplied, normalized allocation evidence; raw addresses are never accepted. */
    val allocationEvidence: AllocationEvidence? = null,
    /** Operator-supplied, normalized lock-contention evidence. */
    val contentionEvidence: ContentionEvidence? = null,
    /** Operator-supplied ANR reason and bounded main-thread stack. */
    val anrEvidence: AnrEvidence? = null
) {
    /** Append an observation; stop automatically when the recording reaches its limit. */
    fun append(sample: DiagnosticSample): DiagnosticSession {
        if (stopped) return this
        require(sample.elapsedMillis >= (samples.lastOrNull()?.elapsedMillis ?: 0L))
        val changes = DiagnosticProcessChanges.between(samples.lastOrNull()?.processSnapshot, sample.processSnapshot)
        val next = samples + sample.copy(processChanges = changes)
        return copy(samples = next, stopped = next.size >= MAX_SAMPLES)
    }

    /**
     * Add a bookmark to an active session. Labels are trimmed, 1 to 80 printable characters; at most 32 are kept and
     * their times never go backwards. A stopped session, an invalid label or a full list leaves the session unchanged.
     */
    fun withBookmark(elapsedMillis: Long, label: String): DiagnosticSession {
        val text = label.trim()
        val current = bookmarks.orEmpty()
        if (stopped || text.isEmpty() || text.length > DiagnosticBookmark.MAX_LABEL || text.any { it.isISOControl() }) return this
        if (current.size >= DiagnosticBookmark.MAX_BOOKMARKS || elapsedMillis < (current.lastOrNull()?.elapsedMillis ?: 0L)) return this
        return copy(bookmarks = current + DiagnosticBookmark(elapsedMillis, text))
    }

    /**
     * Record the build digest the operator says the imported profile came from; blank clears it. A session with no
     * profile, or text that is not a SHA-256 digest, is returned unchanged. Only a stopped session takes a claim.
     */
    fun withProfileBuildClaim(text: String): DiagnosticSession {
        val profile = foldedProfile ?: return this
        if (!stopped) return this
        val claim = if (text.isBlank()) null else ProfileBuildClaim.normalize(text) ?: return this
        return if (claim == profile.claimedBuildSha256) this else copy(foldedProfile = profile.copy(claimedBuildSha256 = claim))
    }

    /** Append log lines to an active, opted-in session; a session that did not opt in never gains any. */
    fun withLogcat(added: List<LogcatEntry>, truncated: Boolean): DiagnosticSession {
        val current = logcat ?: return this
        if (stopped || (added.isEmpty() && truncated == logcatTruncated)) return this
        return copy(logcat = current + added, logcatTruncated = logcatTruncated || truncated)
    }

    /** Replace the captured calls of an active, opted-in session with the capture's current view; a session that did not opt in never gains any. */
    fun withCalls(entries: List<CallEntry>, truncated: Boolean, dropped: Long, notes: List<String>): DiagnosticSession {
        val current = calls ?: return this
        if (stopped) return this
        if (entries.size == current.size && truncated == callsTruncated && dropped == callsDropped && notes == callNotes.orEmpty()) return this
        return copy(calls = entries, callsTruncated = truncated, callsDropped = dropped, callNotes = notes)
    }

    /** Append only to an active, opted-in session; retain no event payload. */
    fun appendUiEvent(event: DiagnosticUiEvent): DiagnosticSession {
        val events = uiEvents ?: return this
        if (stopped || uiEventsTruncated) return this
        require(event.elapsedMillis >= (events.lastOrNull()?.elapsedMillis ?: 0L))
        if (events.size >= MAX_UI_EVENTS) return copy(uiEventsTruncated = true)
        return copy(uiEvents = events + event)
    }

    companion object {
        const val MAX_SAMPLES = 600
        const val MAX_UI_EVENTS = 2048

        /** Match the selected package or its colon-delimited private process names only. */
        fun classify(packageName: String, runningNames: Set<String>?): ProcessObservation = when {
            runningNames == null -> ProcessObservation.UNAVAILABLE
            runningNames.any { it == packageName || it.startsWith("$packageName:") } ->
                ProcessObservation.RUNNING
            else -> ProcessObservation.NOT_OBSERVED
        }
    }
}
