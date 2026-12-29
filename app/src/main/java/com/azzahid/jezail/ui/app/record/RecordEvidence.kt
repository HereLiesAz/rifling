package com.azzahid.jezail.ui.app.record

import com.azzahid.jezail.core.data.models.Availability
import com.azzahid.jezail.core.data.models.DiagnosticBackend
import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.ApkSignatureVerification
import com.azzahid.jezail.core.data.models.AssertionResult
import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.BuildEntryChangeKind
import com.azzahid.jezail.core.data.models.DiagnosticClockAlignment
import com.azzahid.jezail.core.data.models.DiagnosticCoverage
import com.azzahid.jezail.core.data.models.DiagnosticFlameGraph
import com.azzahid.jezail.core.data.models.DiagnosticProcess
import com.azzahid.jezail.core.data.models.DiagnosticProfileLabels
import com.azzahid.jezail.core.data.models.DiagnosticProfileSource
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticStack
import com.azzahid.jezail.core.data.models.DiagnosticSymbolAnalysis
import com.azzahid.jezail.core.data.models.DiagnosticTimeline
import com.azzahid.jezail.core.data.models.DiagnosticTrends
import com.azzahid.jezail.core.data.models.EvidenceSource
import com.azzahid.jezail.core.data.models.EvidenceStatus
import com.azzahid.jezail.core.data.models.FlameGraphText
import com.azzahid.jezail.core.data.models.MappingAssociation
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.ProfileBuildClaim
import com.azzahid.jezail.core.data.models.ScenarioAssertion
import com.azzahid.jezail.core.data.models.ScenarioEvaluator
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.core.data.models.TraceOutcome
import com.azzahid.jezail.ui.model.BuildClaimUi
import com.azzahid.jezail.ui.model.EvidenceSectionUi
import com.azzahid.jezail.ui.model.FilterListUi
import com.azzahid.jezail.ui.model.FilterRowUi
import com.azzahid.jezail.ui.model.NativeLookupUi
import com.azzahid.jezail.ui.model.NativeRangeUi
import com.azzahid.jezail.ui.model.RevealUi

/**
 * Turns a stopped recording and everything added to it into the blocks the Review tab lays out. This replaces the old screen's text
 * dump: each block has a title, a one-line summary and at most [MAX_LINES] lines, and a block that has more says how many are left
 * in the export. Every figure the old screen showed that means something is still here; internal wording is not.
 *
 * Pure: the same session gives the same blocks, with no Android types, so it is tested on the JVM. A block that cannot be built
 * (a stored value that no longer validates) says so instead of hiding the rest.
 */
object RecordEvidence {
    /** The most lines a block holds, including the closing "and N more" line. */
    const val MAX_LINES = 12

    /** The sections for [session], in reading order. Only those the session has anything for appear. */
    fun sections(session: DiagnosticSession): List<EvidenceSectionUi> {
        val analysis = lazy { runCatching { DiagnosticSymbolAnalysis.analyze(session) }.getOrNull() }
        return listOfNotNull(
            safe("coverage", "What the recording holds") { coverage(session) },
            safe("capabilities", "Available diagnostic backends") { capabilities(session) },
            safe("scenario", "Scenario result") { scenario(session) },
            safe("session", "Recording") { recording(session) },
            safe("processes", "Processes") { processes(session) },
            safe("ui", "UI events") { uiEvents(session) },
            safe("logcat", "Logcat") { logcat(session) },
            safe("calls", "Captured calls") { calls(session) },
            safe("timeline", "Timeline highlights") { timeline(session) },
            safe("apkset", "Installed APK set") { apkSet(session) },
            safe("build", "Build APK") { build(session) },
            safe("manifest", "Manifest and signature") { manifest(session) },
            safe("comparison", "Build comparison") { comparison(session) },
            safe("comparison-entries", "First differences") { comparisonEntries(session) },
            safe("symbols", "Names in the build") { symbols(session) },
            safe("native", "Native lookup") { nativeLookup(session, analysis.value) },
            safe("profile", "CPU profile") { profile(session) },
            safe("profile-hotspots", "Hot spots") { hotspots(session) },
            safe("profile-stacks", "Heaviest stacks") { heaviestStacks(session) },
            safe("profile-flame", "Flame outline") { flame(session) },
            safe("trace", "App trace") { trace(session, analysis.value) },
            safe("trace-sites", "Trace sites") { traceSites(session, analysis.value) },
            safe("trace-correlations", "Related events") { traceCorrelations(analysis.value) },
            safe("trace-stacks", "Trace stack traces") { traceStacks(session, analysis.value) },
            safe("trace-recent", "Latest trace events") { traceRecent(session) },
            safe("allocations", "Allocation evidence") { allocations(session) },
            safe("contention", "Lock contention evidence") { contention(session) },
            safe("anr", "ANR evidence") { anr(session) },
        )
    }

    /** At most [max] lines. When there are more, the last slot says how many were left out and that the export has them. */
    fun capped(lines: List<String>, max: Int = MAX_LINES): List<String> {
        if (lines.size <= max) return lines
        val shown = max - 1
        return lines.take(shown) + "… and ${lines.size - shown} more in the export"
    }

    private fun section(
        id: String,
        title: String,
        summary: String,
        lines: List<String>,
        list: FilterListUi? = null,
        lookup: NativeLookupUi? = null,
        claim: BuildClaimUi? = null,
        reveal: RevealUi? = null,
        clearLabel: String? = null,
    ) = EvidenceSectionUi(id, title, summary, capped(lines), list, lookup, claim, reveal, clearLabel)

    /**
     * The most rows of one filterable list that are shipped to the screen. The readers' own limits are below it (4096 names, 4096 trace
     * events), so in practice every row is there and the filter searches all of them; only the rows shown at once are cut, and the
     * list says how many matched.
     */
    const val MAX_ROWS = 4096

    private fun filterList(label: String, rows: List<FilterRowUi>, shown: Int): FilterListUi =
        FilterListUi(label, rows.take(MAX_ROWS), shown, moreInExport = (rows.size - MAX_ROWS).coerceAtLeast(0))

    private fun safe(id: String, title: String, build: () -> EvidenceSectionUi?): EvidenceSectionUi? =
        try {
            build()
        } catch (e: Exception) {
            EvidenceSectionUi(id, title, "This part could not be summarised.", listOf(RecordImportErrors.tidy(e.message) ?: "The stored data is not readable."))
        }

    // ---- Overview -------------------------------------------------------------------------------------------------------------

    fun sourceName(source: EvidenceSource): String = when (source) {
        EvidenceSource.PROCESS_SAMPLES -> "Process samples"
        EvidenceSource.UI_EVENTS -> "UI events"
        EvidenceSource.TRACE -> "App trace"
        EvidenceSource.PROFILE -> "CPU profile"
        EvidenceSource.STATIC_ARTIFACT -> "Build APK"
        EvidenceSource.BUILD_COMPARISON -> "Build comparison"
        EvidenceSource.LOGCAT -> "Logcat"
        EvidenceSource.CALLS -> "Captured calls"
        EvidenceSource.ALLOCATIONS -> "Allocation evidence"
        EvidenceSource.CONTENTION -> "Lock contention"
        EvidenceSource.ANR -> "ANR evidence"
    }

    private fun coverage(s: DiagnosticSession): EvidenceSectionUi {
        val items = DiagnosticCoverage.of(s)
        val lines = items.map { c ->
            val state = when (c.status) {
                EvidenceStatus.COLLECTED -> "recorded"
                EvidenceStatus.IMPORTED -> "added"
                EvidenceStatus.UNAVAILABLE -> "not available"
            }
            buildString {
                append(sourceName(c.source)).append(" · ").append(state)
                c.count?.let { append(" · ").append(it) }
                c.note?.let { append(" · ").append(it) }
            }
        }
        fun n(status: EvidenceStatus) = items.count { it.status == status }
        return section(
            "coverage", "What the recording holds",
            "${n(EvidenceStatus.COLLECTED)} recorded · ${n(EvidenceStatus.IMPORTED)} added · ${n(EvidenceStatus.UNAVAILABLE)} not available",
            lines,
        )
    }

    private fun capabilities(s: DiagnosticSession): EvidenceSectionUi? {
        val report = s.capabilities ?: return null
        val names = mapOf(
            DiagnosticBackend.PROCESS_ACCOUNTING to "Process accounting",
            DiagnosticBackend.UI_METADATA to "UI metadata",
            DiagnosticBackend.COOPERATING_TRACE to "Cooperating app trace",
            DiagnosticBackend.PROFILE_IMPORT to "Profile import",
            DiagnosticBackend.STATIC_ANALYSIS to "Static APK analysis",
            DiagnosticBackend.LIVE_PROFILING to "Live Simpleperf",
            DiagnosticBackend.LOGCAT to "Logcat",
            DiagnosticBackend.FRIDA_SERVER to "Frida server",
            DiagnosticBackend.PERFETTO_EXECUTABLE to "Perfetto executable",
        )
        fun Availability.label() = when (this) {
            Availability.AVAILABLE -> "available"
            Availability.UNSUPPORTED -> "unsupported"
            Availability.UNKNOWN -> "unknown"
        }
        val lines = report.backends.map { capability ->
            "${names[capability.backend] ?: capability.backend.name} · ${capability.availability.label()} · ${capability.reason}"
        }
        val available = report.backends.count { it.availability == Availability.AVAILABLE }
        val unsupported = report.backends.count { it.availability == Availability.UNSUPPORTED }
        val unknown = report.backends.count { it.availability == Availability.UNKNOWN }
        return section(
            "capabilities", "Available diagnostic backends",
            "$available available · $unsupported unsupported · $unknown unknown",
            listOf("Android API ${report.sdkInt}", "ABIs: ${report.supportedAbis.joinToString().ifBlank { "unknown" }}",
                "Target build: ${RecordFormat.buildKind(report.targetBuildKind).short}") + lines,
        )
    }

    fun observationWord(o: ProcessObservation) = when (o) {
        ProcessObservation.RUNNING -> "process seen"
        ProcessObservation.NOT_OBSERVED -> "process not seen"
        ProcessObservation.UNAVAILABLE -> "query unavailable"
    }

    private fun recording(s: DiagnosticSession): EvidenceSectionUi {
        val last = s.samples.lastOrNull()
        val lines = mutableListOf<String>()
        lines += "Build: ${RecordFormat.buildKind(s.targetBuildKind).short}"
        if (s.interrupted) lines += "Recovered after an interruption. The recording stopped early; nothing was filled in."
        val seen = s.samples.count { it.observation == ProcessObservation.RUNNING }
        val missing = s.samples.count { it.observation == ProcessObservation.NOT_OBSERVED }
        val unavailable = s.samples.count { it.observation == ProcessObservation.UNAVAILABLE }
        lines += "Process seen in $seen samples · not seen in $missing · query unavailable in $unavailable"
        s.samples.maxOfOrNull { it.queryDurationMillis }?.let { lines += "Slowest process query: $it ms" }
        s.bookmarks?.size?.takeIf { it > 0 }?.let { lines += "${RecordFormat.count(it, "bookmark")} (see the timeline)" }
        s.samples.takeLast(5).asReversed().forEach {
            lines += "${RecordFormat.elapsed(it.elapsedMillis)} · ${observationWord(it.observation)} · query ${it.queryDurationMillis} ms"
        }
        return section(
            "session", "Recording",
            "${s.packageName} · ${RecordFormat.count(s.samples.size, "sample")} · ${RecordFormat.elapsed(last?.elapsedMillis ?: 0)}",
            lines,
        )
    }

    // ---- Processes, UI events, logcat -------------------------------------------------------------------------------------------

    /** One process on one line; a value the platform did not give is left out, not shown as zero. */
    fun processLine(p: DiagnosticProcess): String = buildString {
        append("PID ").append(p.pid).append(" · ").append(p.name)
        p.virtualMemoryKiB?.let { append(" · ").append(it).append(" KiB virtual") }
        p.threadCount?.let { append(" · ").append(it).append(" threads") }
        p.cpuTime?.let { append(" · CPU ").append(it) }
    }

    private fun processes(s: DiagnosticSession): EvidenceSectionUi? {
        val snapshot = s.samples.lastOrNull { it.processSnapshot != null }?.processSnapshot ?: return null
        val lines = mutableListOf<String>()
        val trend = DiagnosticTrends.memory(s)
        if (trend.firstKiB != null && trend.lastKiB != null) {
            lines += "Virtual size across the recording: ${trend.firstKiB} KiB at first, ${trend.lastKiB} KiB at the end" +
                (trend.deltaKiB?.let { " (${if (it >= 0) "+" else ""}$it KiB)" } ?: "") +
                (trend.maxKiB?.let { ", peak $it KiB" } ?: "") + ". Virtual size, not memory in use."
        }
        snapshot.processes.forEach { lines += processLine(it) }
        if (snapshot.truncated) lines += "The export keeps up to 64 of the ${snapshot.totalCount} processes per sample."
        return section(
            "processes", "Processes",
            "${RecordFormat.count(snapshot.totalCount, "process", "processes")} seen in the last sample",
            lines,
        )
    }

    private fun uiEvents(s: DiagnosticSession): EvidenceSectionUi? {
        val events = s.uiEvents ?: return null
        val lines = mutableListOf<String>()
        events.groupingBy { it.kind }.eachCount().entries.sortedByDescending { it.value }.forEach {
            lines += "${it.key.name.lowercase().replace('_', ' ')} · ${it.value}"
        }
        events.takeLast(8).asReversed().forEach { lines += "${RecordFormat.elapsed(it.elapsedMillis)} · ${it.kind.name.lowercase().replace('_', ' ')}" }
        return section(
            "ui", "UI events",
            RecordFormat.count(events.size, "event") + if (s.uiEventsTruncated) " · stopped at the limit of 2048" else "",
            lines,
        )
    }

    private fun logcat(s: DiagnosticSession): EvidenceSectionUi? {
        val entries = s.logcat ?: return null
        val lines = mutableListOf<String>()
        val names = mapOf("V" to "verbose", "D" to "debug", "I" to "info", "W" to "warnings", "E" to "errors", "F" to "fatal", "A" to "assert")
        entries.groupingBy { it.priority }.eachCount().entries.sortedByDescending { it.value }.forEach {
            lines += "${names[it.key] ?: it.key} · ${it.value}"
        }
        val tags = entries.groupingBy { it.tag }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(5)
        if (tags.isNotEmpty()) lines += "Busiest tags: " + tags.joinToString(" · ") { "${it.key} ${it.value}" }
        lines += "The log text stays out of this view. The export has it, redacted."
        return section(
            "logcat", "Logcat",
            RecordFormat.count(entries.size, "line") + if (s.logcatTruncated) " · stopped at the limit of 5000" else "",
            lines,
        )
    }

    private fun calls(s: DiagnosticSession): EvidenceSectionUi? {
        val entries = s.calls ?: return null
        val lines = mutableListOf<String>()
        val names = mapOf("JAVA" to "Java methods", "HTTP" to "HTTP requests", "NET" to "connections", "DNS" to "name lookups")
        entries.groupingBy { it.kind.name }.eachCount().entries.sortedByDescending { it.value }.forEach {
            lines += "${names[it.key] ?: it.key.lowercase()} · ${it.value}"
        }
        if (s.callsDropped > 0) lines += "${s.callsDropped} more were dropped by the capture's rate limit"
        s.callNotes.orEmpty().forEach { lines += it }
        lines += "The call text stays out of this view. The export has it, redacted."
        return section(
            "calls", "Captured calls",
            RecordFormat.count(entries.size, "call") + if (s.callsTruncated) " · stopped at the limit of 5000" else "",
            lines,
        )
    }

    // ---- Imported runtime evidence ---------------------------------------------------------------------------------------------

    private fun allocations(s: DiagnosticSession): EvidenceSectionUi? {
        val report = s.allocationEvidence ?: return null
        val totalCount = report.entries.sumOf { it.allocationCount }
        val totalBytes = report.entries.sumOf { it.allocatedBytes }
        val lines = report.entries.sortedByDescending { it.allocatedBytes }.take(10).map {
            "${it.className} · ${it.allocationCount} allocations · ${it.allocatedBytes} bytes · ${RecordFormat.elapsed(it.elapsedMillis)}"
        }
        return section("allocations", "Allocation evidence",
            "${RecordFormat.count(report.entries.size, "class record")} · $totalCount allocations · $totalBytes bytes · ${report.source}",
            lines)
    }

    private fun contention(s: DiagnosticSession): EvidenceSectionUi? {
        val report = s.contentionEvidence ?: return null
        val lines = report.entries.sortedByDescending { it.durationNanos }.take(10).map {
            "${it.lockClass} · ${it.durationNanos} ns · owner ${it.ownerThread ?: "unknown"} · waiter ${it.waiterThread ?: "unknown"}"
        }
        val totalNanos = report.entries.sumOf { it.durationNanos }
        return section("contention", "Lock contention evidence",
            "${RecordFormat.count(report.entries.size, "contention event")} · $totalNanos ns total · ${report.source}",
            lines)
    }

    private fun anr(s: DiagnosticSession): EvidenceSectionUi? {
        val report = s.anrEvidence ?: return null
        return section("anr", "ANR evidence",
            "${report.reason} · main thread ${report.mainThread} · ${report.source}",
            report.stack.take(10))
    }

    // ---- Timeline -------------------------------------------------------------------------------------------------------------

    private fun timeline(s: DiagnosticSession): EvidenceSectionUi {
        val timeline = DiagnosticTimeline.build(s)
        val marks = mutableListOf<Pair<Long, String>>()
        s.bookmarks.orEmpty().forEach { marks += it.elapsedMillis to "Bookmark: ${it.label}" }
        s.samples.forEach { sample ->
            val changes = sample.processChanges ?: return@forEach
            if (changes.appeared.isNotEmpty()) marks += sample.elapsedMillis to "New process IDs: ${changes.appeared.joinToString()}"
            if (changes.disappeared.isNotEmpty()) marks += sample.elapsedMillis to "Process IDs no longer seen: ${changes.disappeared.joinToString()}"
        }
        val report = s.traceReport
        if (report != null) {
            timeline.entries.filter { it.source == EvidenceSource.TRACE }.forEach { entry ->
                val event = report.events.getOrNull(entry.index) ?: return@forEach
                if (event.outcome == TraceOutcome.FAILURE) marks += entry.elapsedMillis to "Trace failure: ${event.category.name.lowercase().replace('_', ' ')}, site ${event.siteId}"
            }
        }
        val lines = marks.sortedBy { it.first }.map { "${RecordFormat.elapsed(it.first)} · ${it.second}" }
            .ifEmpty { listOf("Nothing stands out: no bookmarks, process changes or reported failures.") }
        val sources = timeline.entries.map { it.source }.distinct().size
        val unaligned = timeline.unalignedTraceEvents.size
        return section(
            "timeline", "Timeline highlights",
            "${RecordFormat.count(timeline.entries.size, "timed entry", "timed entries")} from ${RecordFormat.count(sources, "source")}" +
                if (unaligned > 0) " · $unaligned trace events could not be placed on this clock" else "",
            lines,
        )
    }

    // ---- Build ----------------------------------------------------------------------------------------------------------------

    private fun apkSet(s: DiagnosticSession): EvidenceSectionUi? {
        val set = s.staticArtifactSet ?: return null
        val lines = mutableListOf("Set SHA-256 ${set.combinedSha256}")
        set.entries.forEach {
            lines += "${it.role.name.lowercase()} ${it.name} · ${RecordFormat.count(it.inventory.dexFiles.size, "DEX file")} · " +
                "${RecordFormat.count(it.inventory.nativeLibraries.size, "native library", "native libraries")} · ${RecordFormat.count(it.inventory.symbols.size, "name")}"
        }
        return section("apkset", "Installed APK set", "${RecordFormat.count(set.entries.size, "APK")} · identity not verified", lines)
    }

    private fun build(s: DiagnosticSession): EvidenceSectionUi? {
        val a = s.staticArtifact ?: return null
        val lines = mutableListOf("SHA-256 ${a.sha256}", "The package matches the recording. The build itself is not verified.")
        if (a.truncated) lines += "Inventory incomplete: ${RecordFormat.count(a.skippedEntries.size, "entry", "entries")} skipped."
        if (a.buildFingerprint == null) lines += "Add the build APK again to enable comparison and the manifest checks."
        s.staticMapping?.let { mapping ->
            lines += "Mapping: ${RecordFormat.count(mapping.candidates.size, "name candidate")}" + if (mapping.truncated) " (cut off at the limit)" else ""
            MappingAssociation.check(mapping, a)?.let { lines += it.note }
        }
        return section(
            "build", "Build APK",
            "${RecordFormat.count(a.dexFiles.size, "DEX file")} · ${RecordFormat.count(a.nativeLibraries.size, "native library", "native libraries")} · ${RecordFormat.count(a.symbols.size, "name")}",
            lines,
        )
    }

    private fun signatureLines(label: String, v: ApkSignatureVerification?, alreadyListed: List<String>? = null): List<String> {
        if (v == null) return listOf("$label signature check not recorded. Add the APK again.")
        val status = when (v.status) {
            ApkSignatureStatus.VERIFIED -> "verified"
            ApkSignatureStatus.NOT_VERIFIED -> "not verified"
            ApkSignatureStatus.UNAVAILABLE -> "unavailable"
        }
        return buildList {
            add(
                "$label signature check (Android API ${v.checkedApi}): $status" +
                    (if (v.verifiedSchemes.isNotEmpty()) " · schemes ${v.verifiedSchemes.joinToString { it.name }}" else "") +
                    (v.errorCount?.let { " · $it verifier errors" } ?: "")
            )
            v.verifiedSignerSha256?.filter { alreadyListed == null || it !in alreadyListed }?.forEach { add("Verified signer SHA-256 $it") }
            add("A check is not a trust or install decision.")
        }
    }

    private fun manifest(s: DiagnosticSession): EvidenceSectionUi? {
        val artifact = s.staticArtifact ?: return null
        val security = artifact.buildFingerprint?.security
            ?: return section(
                "manifest", "Manifest and signature", "Not read for this build.",
                listOf("Add the build APK again to read its manifest settings and signature."),
            )
        val lines = mutableListOf<String>()
        lines += "Targets SDK ${security.targetSdk} · debuggable: ${RecordFormat.yesNo(security.debuggable)} · " +
            "shell-profileable: ${security.profileableByShell?.let { RecordFormat.yesNo(it) } ?: "unknown"}"
        lines += "Backup allowed: ${RecordFormat.yesNo(security.allowBackup)} · cleartext traffic flag: ${RecordFormat.yesNo(security.usesCleartextTraffic)}"
        lines += "Exported: ${security.exportedActivities} activities · ${security.exportedServices} services · " +
            "${security.exportedReceivers} receivers · ${security.exportedProviders} providers"
        lines += "Requested permissions: ${security.requestedPermissions?.size?.toString() ?: "unknown"}"
        security.requestedPermissions?.take(4)?.forEach { lines += "  $it" }
        val signers = security.currentSignerSha256
        if (signers == null) lines += "Signer fingerprints unavailable." else signers.forEach { lines += "Signer SHA-256 $it" }
        lines += signatureLines("Build APK", security.signatureVerification, security.currentSignerSha256)
        return section(
            "manifest", "Manifest and signature",
            "Declared settings of the build APK, as Android's parser read them",
            lines,
        )
    }

    private fun comparison(s: DiagnosticSession): EvidenceSectionUi? {
        val baseline = s.staticArtifact?.buildFingerprint ?: return null
        val candidate = s.comparisonCandidate ?: return null
        val c = BuildComparison.compare(baseline, candidate)
        val lines = mutableListOf("Comparison APK SHA-256 ${c.candidateSha256}")
        if (!c.entryListsComplete) lines += "Entry lists are incomplete, so absent files may be missing from the list only."
        val security = c.securityChanges
        if (security == null) {
            lines += "Manifest comparison unavailable. Add both builds again."
        } else {
            lines += signatureLines("Comparison APK", security.candidateSignatureVerification)
            security.properties.forEach { lines += "${it.property}: ${it.baseline} → ${it.candidate}" }
            lines += when (security.signerFingerprintsMatch) {
                true -> "Signer fingerprints match."
                false -> "Signer fingerprints differ."
                null -> "Signer comparison unavailable."
            }
            val added = security.permissionsAdded
            val removed = security.permissionsRemoved
            if (added == null || removed == null) {
                lines += "Permission comparison unavailable."
            } else {
                lines += "Requested permissions: ${added.size} added · ${removed.size} removed"
                added.forEach { lines += "  added $it" }
                removed.forEach { lines += "  removed $it" }
            }
        }
        val counts = c.entries.groupingBy { it.kind }.eachCount()
        lines += "Entries: ${counts[BuildEntryChangeKind.ADDED] ?: 0} added · ${counts[BuildEntryChangeKind.REMOVED] ?: 0} removed · " +
            "${counts[BuildEntryChangeKind.MODIFIED] ?: 0} changed · ${counts[BuildEntryChangeKind.UNKNOWN] ?: 0} unknown"
        val changed = c.entries.count { it.kind != BuildEntryChangeKind.UNCHANGED && it.kind != BuildEntryChangeKind.UNKNOWN }
        return section(
            "comparison", "Build comparison",
            if (c.identicalArchives) "The two archives are identical." else "The archives differ: $changed of ${c.entries.size} tracked entries changed.",
            lines,
            clearLabel = "Clear comparison",
        )
    }

    private fun comparisonEntries(s: DiagnosticSession): EvidenceSectionUi? {
        val baseline = s.staticArtifact?.buildFingerprint ?: return null
        val candidate = s.comparisonCandidate ?: return null
        val changed = BuildComparison.compare(baseline, candidate).entries.filter { it.kind != BuildEntryChangeKind.UNCHANGED }
        if (changed.isEmpty()) return null
        val lines = changed.map {
            val word = when (it.kind) {
                BuildEntryChangeKind.ADDED -> "Added"
                BuildEntryChangeKind.REMOVED -> "Removed"
                BuildEntryChangeKind.MODIFIED -> "Changed"
                else -> "Unknown"
            }
            "$word · ${it.path}"
        }
        return section("comparison-entries", "First differences", (if (changed.size == 1) "1 entry differs" else "${changed.size} entries differ") + " or could not be compared", lines)
    }

    private fun symbolKind(kind: String) = when (kind) {
        "DEX_METHOD_REFERENCE" -> "Java method"
        "ELF_DEFINED_FUNCTION" -> "Native function"
        else -> kind.lowercase().replace('_', ' ')
    }

    private fun symbols(s: DiagnosticSession): EvidenceSectionUi? {
        val a = s.staticArtifact ?: return null
        if (a.symbols.isEmpty()) return null
        val rows = a.symbols.map { symbol ->
            val originals = if (symbol.kind == "DEX_METHOD_REFERENCE") s.staticMapping?.originals(symbol.name).orEmpty() else emptyList()
            FilterRowUi(
                "${symbolKind(symbol.kind)} · ${symbol.name} · ${symbol.container}" + when {
                    originals.size == 1 -> " · mapping: ${originals[0]}"
                    originals.size > 1 -> " · mapping: ${originals[0]} and ${originals.size - 1} more candidates"
                    else -> ""
                },
                haystack = "${symbol.name} ${symbol.container}",
            )
        }
        return section(
            "symbols", "Names in the build",
            "${RecordFormat.count(a.symbols.size, "name")} found. A name in the build is not proof that it is called.",
            emptyList(),
            list = filterList("Filter static symbols", rows, shown = 12),
        )
    }

    private fun hex(value: Long) = "0x" + value.toString(16)

    private fun nativeLookup(s: DiagnosticSession, analysis: DiagnosticSymbolAnalysis?): EvidenceSectionUi? {
        val a = s.staticArtifact ?: return null
        if (a.nativeLibraries.isEmpty()) return null
        val lines = mutableListOf("Addresses are ELF virtual addresses in the build, not live process addresses.")
        a.nativeLibraries.forEach { library ->
            val functions = a.symbols.count { it.container == library && it.virtualAddress != null }
            lines += "$library · ${RecordFormat.count(functions, "function with an address", "functions with an address")}"
        }
        if (a.truncated) lines += "Inventory incomplete: more functions may exist."
        analysis?.nativeStackMatches?.forEach { match ->
            val names = match.candidates.mapNotNull { c -> a.symbols.getOrNull(c.symbolIndex)?.let { it.name + " + " + hex(c.offset) } }
            lines += "${match.location.library} + ${hex(match.location.elfVirtualAddress)} · ${match.status.name.lowercase().replace('_', ' ')}" +
                if (names.isNotEmpty()) " · ${names.first()}" + if (match.candidateCount > 1) " and ${match.candidateCount - 1} more" else "" else ""
        }
        // The function ranges the lookup searches: exactly those StaticSymbol.containsAddress can match.
        val ranges = a.symbols.filter {
            it.kind == "ELF_DEFINED_FUNCTION" && it.virtualAddress != null && it.byteSize != null && it.container in a.nativeLibraries
        }.map { NativeRangeUi(it.container, it.name, requireNotNull(it.virtualAddress), requireNotNull(it.byteSize)) }
        return section(
            "native", "Native lookup",
            "${RecordFormat.count(a.nativeLibraries.size, "native library", "native libraries")} kept in the inventory",
            lines,
            lookup = NativeLookupUi(a.nativeLibraries, ranges, a.truncated),
        )
    }

    // ---- CPU profile ----------------------------------------------------------------------------------------------------------

    private fun profile(s: DiagnosticSession): EvidenceSectionUi? {
        val p = s.foldedProfile ?: return null
        val perfetto = p.source == DiagnosticProfileSource.PERFETTO_SAMPLE_COUNTS
        val lines = mutableListOf(
            (if (perfetto) "Perfetto sample profile" else "Simpleperf folded profile") + ". Which app and build it came from is not verified.",
            "SHA-256 ${p.sha256}",
        )
        ProfileBuildClaim.check(s)?.let { check ->
            lines += "Claimed build: ${check.claimedSha256 ?: "none"} · ${check.status.name.lowercase().replace('_', ' ')}"
            lines += check.note
        }
        lines += if (perfetto) "Sample counts, not call counts, elapsed time or CPU percentage."
        else "Weights are in the profiler's own units: not call counts, elapsed time or CPU percentage."
        return section(
            "profile", "CPU profile",
            "${RecordFormat.count(p.stacks.size, "distinct stack")} · ${if (perfetto) "supplied sample count" else "total event weight"} ${p.totalWeight}",
            lines,
            claim = BuildClaimUi(p.claimedBuildSha256.orEmpty()),
        )
    }

    private fun hotspots(s: DiagnosticSession): EvidenceSectionUi? {
        val p = s.foldedProfile ?: return null
        val mapping = s.staticMapping
        val rows = if (mapping != null) {
            DiagnosticProfileLabels.resolve(p, mapping).map { Triple(it.label, it.inclusiveWeight to it.selfWeight, it.originals) }
        } else {
            p.hotspots().map { Triple(it.label, it.inclusiveWeight to it.selfWeight, emptyList<String>()) }
        }
        val listRows = rows.map { (label, weights, originals) ->
            FilterRowUi(
                "$label · inclusive ${weights.first} · self ${weights.second}" + when {
                    originals.size == 1 -> " · mapping: ${originals[0]}"
                    originals.size > 1 -> " · mapping: ${originals[0]} and ${originals.size - 1} more candidates"
                    else -> ""
                },
                haystack = label,
            )
        }
        return section(
            "profile-hotspots", "Hot spots",
            "${RecordFormat.count(rows.size, "label")}, heaviest first. Inclusive counts a label once per stack; self counts only the last frame.",
            emptyList(),
            list = filterList("Filter profile labels", listRows, shown = 12),
        )
    }

    private fun heaviestStacks(s: DiagnosticSession): EvidenceSectionUi? {
        val p = s.foldedProfile ?: return null
        val rows = p.stacks.sortedByDescending { it.weight }.map { stack ->
            FilterRowUi("${stack.weight} · ${stack.frames.joinToString(" → ")}", haystack = stack.frames.joinToString(" "))
        }
        return section(
            "profile-stacks", "Heaviest stacks", "Root to last frame, heaviest first. The filter keeps the stacks that contain a matching frame.",
            emptyList(),
            list = filterList("Filter stacks by frame", rows, shown = 4),
        )
    }

    /** The outline is one block of up to [FlameGraphText.MAX_LINES] lines behind a show/hide toggle, so it is not cut to twelve. */
    private fun flame(s: DiagnosticSession): EvidenceSectionUi? {
        val p = s.foldedProfile ?: return null
        val tree = DiagnosticFlameGraph.build(p)
        val lines = FlameGraphText.lines(tree)
        return EvidenceSectionUi(
            "profile-flame", "Flame graph", "The heaviest frames, drawn and as an outline. Width and weight are the import's units, not time.", lines,
            reveal = RevealUi("Show flame graph", "Hide flame graph"),
            flameGraph = tree,
        )
    }

    // ---- App trace ------------------------------------------------------------------------------------------------------------

    private fun category(c: TraceCategory) = c.name.lowercase().replace('_', ' ')

    private fun nanos(n: Long): String = when {
        n < 1_000 -> "$n ns"
        n < 1_000_000 -> "${n / 1_000} µs"
        else -> "${n / 1_000_000}.${(n % 1_000_000) / 100_000} ms"
    }

    private fun trace(s: DiagnosticSession, analysis: DiagnosticSymbolAnalysis?): EvidenceSectionUi? {
        val report = s.traceReport ?: return null
        val lines = mutableListOf<String>()
        report.events.groupingBy { it.category }.eachCount().entries.sortedByDescending { it.value }.forEach {
            lines += "${category(it.key)} · ${RecordFormat.count(it.value, "event")}"
        }
        if (analysis != null) {
            lines += "Analysis: ${RecordFormat.count(analysis.sites.size, "site")} · ${RecordFormat.count(analysis.suppliedEdges.size, "reported call link")} · " +
                RecordFormat.count(analysis.behaviorGroups.size, "behaviour group")
            lines += if (analysis.clockAlignment == DiagnosticClockAlignment.CONSISTENT_CLAIM)
                "${analysis.uiAssociations.size} events follow a UI event closely · the app's clock claim is consistent with this recording"
            else "UI correlation unavailable: the trace gives no clock claim that fits this recording."
            if (analysis.correlationGroups.isNotEmpty()) {
                lines += "${RecordFormat.count(analysis.correlationGroups.size, "group")} the app marked as related"
            }
        } else {
            lines += "Analysis unavailable: the trace's links between events did not validate."
        }
        report.artifactSha256?.let { claimed ->
            val baseline = s.staticArtifact?.sha256
            lines += "APK fingerprint the app reported: $claimed" + when {
                baseline == null -> ""
                baseline == claimed -> " · matches the build APK"
                else -> " · differs from the build APK, so native names are not resolved"
            }
        }
        return section("trace", "App trace", "${RecordFormat.count(report.events.size, "event")}, supplied by the app and not verified", lines)
    }

    /**
     * Every group of events the app itself marked with one correlation identifier (trace schema v5), one row per group:
     * its id, what categories of event it covers, how many events, and the span from the first event's start to the
     * last event's end. The app asserts the identifier; nothing here verifies that the events are actually related.
     */
    private fun traceCorrelations(analysis: DiagnosticSymbolAnalysis?): EvidenceSectionUi? {
        analysis ?: return null
        if (analysis.correlationGroups.isEmpty()) return null
        val rows = analysis.correlationGroups.map { g ->
            val text = "group ${g.correlationId} — ${RecordFormat.count(g.eventIndexes.size, "event")} · " +
                "${g.categories.joinToString(", ") { category(it) }} · span ${nanos(g.spanNanos)}"
            FilterRowUi(text, haystack = g.categories.joinToString(" ") { "${it.name} ${category(it)}" } + " " + g.correlationId)
        }
        return section(
            "trace-correlations", "Related events",
            "${RecordFormat.count(analysis.correlationGroups.size, "group")} the app marked as related. Asserted by the app, not verified.",
            emptyList(),
            list = filterList("Filter by category or group id", rows, shown = 8),
        )
    }

    private fun traceSites(s: DiagnosticSession, analysis: DiagnosticSymbolAnalysis?): EvidenceSectionUi? {
        analysis ?: return null
        if (analysis.sites.isEmpty()) return null
        val rows = analysis.sites.map { site ->
            val symbol = site.suppliedSymbol
            val wanted = when (site.site.category) {
                TraceCategory.JAVA_KOTLIN -> "DEX_METHOD_REFERENCE"
                TraceCategory.NATIVE, TraceCategory.FLUTTER -> "ELF_DEFINED_FUNCTION"
                else -> null
            }
            val inBuild = if (symbol != null && wanted != null) {
                s.staticArtifact?.symbols.orEmpty().count { it.name == symbol && it.kind == wanted }
            } else 0
            val originals = if (symbol != null && site.site.category == TraceCategory.JAVA_KOTLIN) s.staticMapping?.originals(symbol).orEmpty() else emptyList()
            val text = buildString {
                append(category(site.site.category)).append(" · site ").append(site.site.siteId)
                symbol?.let { append(" · ").append(it) }
                append(" — ").append(site.suggestedRole).append(" · ").append(RecordFormat.count(site.occurrences, "event"))
                if (site.failures > 0) append(" · ").append(site.failures).append(" failed")
                site.lowerMedianNanos?.let { append(" · median ").append(nanos(it)).append(" over ").append(site.measuredDurations) }
                if (site.precedingUiEvents > 0) append(" · ").append(site.precedingUiEvents).append(" right after a UI event")
                val stacks = site.entryStackCount + site.exceptionStackCount + site.sampleStackCount
                if (stacks > 0) append(" · ").append(RecordFormat.count(stacks, "stack trace"))
                if (inBuild > 0) append(" · name found in the build ").append(inBuild).append("x")
                if (originals.size == 1) append(" · mapping: ").append(originals[0])
                if (originals.size > 1) append(" · mapping: ").append(originals[0]).append(" and ").append(originals.size - 1).append(" more candidates")
            }
            // What the old filter matched: category, site, supplied symbol and the suggested role.
            FilterRowUi(text, haystack = "${site.site.category} ${site.site.siteId} ${symbol.orEmpty()} ${site.suggestedRole} ${category(site.site.category)}")
        }
        return section(
            "trace-sites", "Trace sites",
            "${RecordFormat.count(analysis.sites.size, "site")}, busiest first. Roles are guesses from reported links, not recovered names.",
            emptyList(),
            list = filterList("Filter sites, symbols or candidate roles", rows, shown = 12),
        )
    }

    /** One stack of one event as lines: its frames innermost first, with native frames resolved against the build as far as it can. */
    private fun stackLines(
        s: DiagnosticSession,
        label: String,
        stack: DiagnosticStack,
        nativeMatches: Map<com.azzahid.jezail.core.data.models.DiagnosticNativeLocation, com.azzahid.jezail.core.data.models.DiagnosticNativeMatch>,
    ): List<String> = buildList {
        add("$label · ${RecordFormat.count(stack.frames.size, "retained frame")} · innermost first")
        stack.frames.forEachIndexed { index, frame ->
            val location = frame.nativeLocation
            if (location == null) {
                add("#$index " + frame.symbol.orEmpty() + (frame.lineNumber?.let { ":$it" } ?: ""))
            } else {
                add("#$index ${frame.kind?.name?.lowercase()?.replace('_', ' ') ?: "native"} · ${location.library} + ELF VA ${hex(location.elfVirtualAddress)}")
                nativeMatches[location]?.let { match ->
                    add("  ${match.status.name.lowercase().replace('_', ' ')} · ${RecordFormat.count(match.candidateCount, "retained candidate")}")
                    match.candidates.take(4).forEach { candidate ->
                        s.staticArtifact?.symbols?.getOrNull(candidate.symbolIndex)?.let { add("  " + it.name + " + " + hex(candidate.offset)) }
                    }
                    if (match.candidateCount > 4) add("  Additional candidates in the export (up to 8 retained)")
                    if (match.inventoryIncomplete == true) add("  Static inventory incomplete")
                }
            }
        }
        if (stack.truncated) add("Stack truncated · remaining frames unknown")
    }

    private fun traceStacks(s: DiagnosticSession, analysis: DiagnosticSymbolAnalysis?): EvidenceSectionUi? {
        val report = s.traceReport ?: return null
        val stacked = report.events.withIndex().filter { it.value.entryStack != null || it.value.exceptionStack != null || it.value.sampleStack != null }
        if (stacked.isEmpty()) return null
        val nativeMatches = analysis?.nativeStackMatches.orEmpty().associateBy { it.location }
        val rows = stacked.map { (index, event) ->
            val stacks = listOf("Method entry" to event.entryStack, "Exception" to event.exceptionStack, "Profiler sample" to event.sampleStack)
                .mapNotNull { (label, stack) -> stack?.let { label to it } }
            val detail = stacks.flatMap { (label, stack) -> stackLines(s, label, stack, nativeMatches) }
            val frameText = stacks.flatMap { it.second.frames }.flatMap { frame ->
                val location = frame.nativeLocation
                listOfNotNull(frame.symbol, location?.library, location?.let { "0x" + it.elfVirtualAddress.toString(16) }) +
                    nativeMatches[location]?.candidates.orEmpty().mapNotNull { s.staticArtifact?.symbols?.getOrNull(it.symbolIndex)?.name }
            }
            FilterRowUi(
                "#$index · ${category(event.category)} · site ${event.siteId} · ${event.elapsedNanos / 1_000_000} ms · ${event.outcome?.name?.lowercase() ?: "outcome unknown"}",
                haystack = "#$index site ${event.siteId} ${event.category} ${event.outcome} ${frameText.joinToString(" ")}",
                detail = detail,
            )
        }
        val lines = mutableListOf<String>()
        if (nativeMatches.isNotEmpty()) {
            lines += "Native and Flutter AOT locations are supplied ELF addresses, not live program counters."
            lines += "APK fingerprint the app reported: ${report.artifactSha256.orEmpty()}"
        }
        return section(
            "trace-stacks", "Trace stack traces",
            "${RecordFormat.count(stacked.size, "event")} ${if (stacked.size == 1) "carries" else "carry"} stack traces. Choose one to see its frames.",
            lines,
            list = filterList("Find stack by event, site or frame", rows, shown = 12),
        )
    }

    private fun traceRecent(s: DiagnosticSession): EvidenceSectionUi? {
        val report = s.traceReport ?: return null
        if (report.events.isEmpty()) return null
        val lines = report.events.takeLast(10).asReversed().map { event ->
            "${event.elapsedNanos / 1_000_000} ms · ${category(event.category)} · site ${event.siteId}" +
                (event.durationNanos?.let { " · took ${nanos(it)}" } ?: "")
        }
        return section("trace-recent", "Latest trace events", "The last ${lines.size} of ${report.events.size}, newest first", lines)
    }

    // ---- Scenario -------------------------------------------------------------------------------------------------------------

    private fun describe(a: ScenarioAssertion): String {
        if (a.type == "coverage") return "${sourceName(EvidenceSource.valueOf(requireNotNull(a.source)))} is ${requireNotNull(a.status).lowercase()}"
        val range = when {
            a.min != null && a.max != null -> "between ${a.min} and ${a.max}"
            a.min != null -> "at least ${a.min}"
            else -> "at most ${a.max}"
        }
        return a.type.replace('_', ' ') + (a.category?.let { " (${it.lowercase().replace('_', ' ')})" } ?: "") + " $range"
    }

    private fun scenario(s: DiagnosticSession): EvidenceSectionUi? {
        val spec = s.scenario ?: return null
        val result = ScenarioEvaluator.evaluate(spec, s)
        val failed = result.results.count { !it.passed }
        val lines = result.results.map { r: AssertionResult -> "${if (r.passed) "Passed" else "Failed"} · ${describe(r.assertion)} · actual ${r.actual}" }
        return section(
            "scenario", "Scenario result",
            "${spec.id}: ${result.results.size - failed} of ${RecordFormat.count(result.results.size, "expectation")} passed",
            lines,
        )
    }
}
